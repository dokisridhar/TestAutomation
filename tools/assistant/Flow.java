import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/**
 * A workflow: a combined skill run one step at a time, each step as its own Forms or web run, so that the steps can be
 * in either application and in different responsibilities. What a step creates or reads is kept under
 * "step.name" and put into the fields of later steps. Every change of state is written to the log as a "FLOW {json}"
 * line, which the page draws.
 */
final class Flow {
    static volatile boolean stopped;
    /** The last workflow that creates records, kept until it completes, so that Resume outlasts a reload or a restart. */
    static final Path KEPT = Path.of("target/assistant/last-flow.json");
    private static JsonObject keeping; // what is written there, less the state; null for a run that creates nothing

    /** Starts the run and returns at once. resume is {done: steps complete, have: {"1.number": ...}} or null. */
    static void start(String id, JsonObject form, JsonObject values, String mode, String session, JsonObject own, JsonObject resume) throws Exception {
        JsonArray parts = form.getAsJsonArray("parts");
        List<String> open = new ArrayList<>();
        AgentGui.sessions(true).forEach(s -> open.add(Assistant.str(s.getAsJsonObject(), "pid")));
        boolean forms = false;
        for (JsonElement p : parts) forms |= !AgentGui.app(AgentGui.dictionary(Assistant.str(p.getAsJsonObject(), "skill"))).equals("web");
        if (forms && session.isEmpty() && open.size() > 1) throw new IllegalStateException("Several Forms windows are open. Choose the one to use.");
        if (!session.isEmpty() && !session.equals("new") && !open.contains(session))
            throw new IllegalStateException("That Forms window has been closed. Choose another.");
        String pid = !session.isEmpty() ? session : open.isEmpty() ? "new" : open.get(0);

        int done = resume == null ? 0 : Math.max(0, Math.min(parts.size() - 1, Integer.parseInt(Assistant.str(resume, "done"))));
        JsonObject have = resume != null && resume.has("have") ? resume.getAsJsonObject("have").deepCopy() : new JsonObject();
        JsonObject state = new JsonObject();
        JsonArray nodes = new JsonArray();
        for (int i = 0; i < parts.size(); i++) {
            JsonObject part = parts.get(i).getAsJsonObject(), skill = AgentGui.dictionary(Assistant.str(part, "skill"));
            JsonObject node = new JsonObject();
            node.addProperty("skill", Assistant.str(part, "skill"));
            node.addProperty("title", Assistant.str(skill, "about"));
            node.addProperty("app", AgentGui.app(skill));
            node.addProperty("status", i < done ? "earlier" : "pending");
            JsonArray gets = new JsonArray();
            for (JsonObject pass : AgentGui.passes(part)) {
                JsonObject get = new JsonObject();
                get.addProperty("from", Assistant.str(pass, "from"));
                get.addProperty("to", AgentGui.title(skill, Assistant.str(pass, "to")));
                gets.add(get);
            }
            node.add("gets", gets);
            node.add("outcomes", new JsonArray());
            if (i < done) for (var h : have.entrySet()) {
                String[] key = h.getKey().split("\\.", 2);
                if (key[0].equals(String.valueOf(i + 1)) && !key[1].startsWith("title."))
                    outcome(node, Assistant.str(have, key[0] + ".title." + key[1]), h.getValue().getAsString());
            }
            nodes.add(node);
        }
        state.add("steps", nodes);
        state.add("have", have);

        synchronized (AgentGui.class) {
            if (AgentGui.busy) throw new IllegalStateException("A run is already going.");
            AgentGui.busy = true;
            AgentGui.log.clear();
            AgentGui.question = null;
            AgentGui.choices = null;
            AgentGui.runNumber++;
            AgentGui.run = null;
            AgentGui.openPage();
            stopped = false;
        }
        keeping = null;
        if (mode.equals("save") || mode.equals("approve")) {
            keeping = new JsonObject();
            keeping.addProperty("form", id);
            keeping.addProperty("mode", mode);
            keeping.add("values", values);
        }
        new Thread(() -> {
            try {
                run(form, values, mode, pid, own, done, have, state);
            } catch (Exception e) {
                line("STOPPED: " + e.getMessage());
            } finally {
                synchronized (AgentGui.class) {
                    AgentGui.savePage();
                    AgentGui.busy = false;
                }
                synchronized (AgentGui.titles) {
                    AgentGui.titles.clear();
                }
            }
        }).start();
    }

    static void run(JsonObject form, JsonObject values, String mode, String pid, JsonObject own, int done, JsonObject have, JsonObject state) throws Exception {
        JsonArray parts = form.getAsJsonArray("parts"), nodes = state.getAsJsonArray("steps");
        // One program, and so one progress window, serves consecutive Forms steps.
        Process agent = null;
        java.io.BufferedReader output = null;
        boolean fresh = Assistant.str(own, "fresh").equals("true"); // the first Forms step closes what is open
        try {
            for (int i = done; i < parts.size() && !stopped; i++) {
                JsonObject part = parts.get(i).getAsJsonObject(), node = nodes.get(i).getAsJsonObject();
                JsonObject skill = AgentGui.dictionary(Assistant.str(part, "skill"));
                JsonObject mine = values.getAsJsonArray("parts").get(i).getAsJsonObject().deepCopy();
                boolean web = AgentGui.app(skill).equals("web"), last = i == parts.size() - 1;
                node.addProperty("status", "running");
                emit(state);
                line("WORKFLOW step " + (i + 1) + " of " + parts.size() + ": " + Assistant.str(skill, "about"));

                // What earlier steps hand to this one.
                String missing = "";
                int at = 0;
                for (JsonObject pass : AgentGui.passes(part)) {
                    String from = Assistant.str(pass, "from"), value = source(from, values, have);
                    if (value.isEmpty()) missing = from;
                    AgentGui.put(mine, Assistant.str(pass, "to"), value);
                    node.getAsJsonArray("gets").get(at++).getAsJsonObject().addProperty("value", value);
                }
                if (!missing.isEmpty()) {
                    fail(state, node, "Step " + (i + 1) + " needs " + missing + ", which no earlier step gave.", false);
                    return;
                }
                JsonObject request = new JsonObject();
                request.addProperty("form", Assistant.str(part, "skill"));
                request.addProperty("mode", !(mode.equals("save") || mode.equals("approve")) ? mode : last ? mode : AgentGui.end(part));
                request.add("values", mine);
                request.add("chosen", AgentGui.chosen(own, i));
                JsonObject planned = AgentGui.plan(request);
                if (!planned.getAsJsonArray("problems").isEmpty()) {
                    fail(state, node, planned.getAsJsonArray("problems").get(0).getAsString(), false);
                    return;
                }
                // The next step starts from the Navigator, not from this step's form. Where no next step runs, the filled form
                // is left open for the person to look at.
                if (!web && !last && (mode.equals("save") || mode.equals("approve"))) planned.getAsJsonArray("steps").add(Procedures.step("op", "key", "key", "F4"));
                node.addProperty("responsibility", Assistant.str(planned, "responsibility"));
                emit(state);

                int from;
                synchronized (AgentGui.class) {
                    from = AgentGui.log.size();
                }
                if (web) {
                    end(agent);
                    agent = null;
                    Path file = Path.of("target/assistant/gui-web-plan.json");
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, planned.toString());
                    ProcessBuilder b = AgentGui.opener(planned); // for the sign-in settings
                    b.command(AgentGui.java(), "-cp", System.getProperty("java.class.path"), AgentGui.HOME.resolve("WebTask.java").toString(),
                            "--model", Assistant.model, file.toString());
                    if (!Assistant.useAi) b.command().add(b.command().size() - 1, "--no-ai");
                    follow(b.start());
                } else {
                    if (pid.equals("new")) {
                        JsonObject window = planned.deepCopy();
                        AgentGui.override(own, window);
                        AgentGui.override(AgentGui.chosen(own, i), window);
                        String opened = follow(AgentGui.opener(window).start());
                        if (opened == null) {
                            fail(state, node, "Forms did not open. See the activity log.", false);
                            return;
                        }
                        pid = opened;
                    }
                    if (stopped) break;
                    String run = request.get("mode").getAsString();
                    if (fresh) planned.addProperty("fresh", "true");
                    fresh = false;
                    planned.addProperty("heading", "step " + (i + 1) + " of " + parts.size() + ": " + Assistant.str(skill, "about"));
                    List<String> command = AgentGui.command(run);
                    command.addAll(command.size() - 1, List.of("--quick", "--stay"));
                    if (Assistant.str(own, "unattended").equals("true")) command.add(command.size() - 1, "--unattended");
                    if (Assistant.str(own, "video").equals("true")) command.add(command.size() - 1, "--video");
                    if (Assistant.str(own, "discard").equals("true")) command.add(command.size() - 1, "--discard");
                    Files.writeString(Path.of(command.getLast()), planned.toString());
                    if (agent != null && agent.isAlive()) {
                        JsonObject then = new JsonObject();
                        then.addProperty("mode", run);
                        then.addProperty("file", command.getLast());
                        agent.getOutputStream().write(("NEXT " + then + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        agent.getOutputStream().flush();
                    } else {
                        agent = AgentGui.agent(command, pid);
                        output = new java.io.BufferedReader(new java.io.InputStreamReader(agent.getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
                        synchronized (AgentGui.class) {
                            AgentGui.run = agent;
                        }
                    }
                    AgentGui.read(output);
                }

                // What the run said it did.
                List<String> said;
                synchronized (AgentGui.class) {
                    said = List.copyOf(AgentGui.log.subList(from, AgentGui.log.size()));
                }
                boolean saved = false;
                for (String l : said) {
                    if (l.startsWith("COMMIT ")) saved = true;
                    if (!l.startsWith("OUTCOME ")) continue;
                    JsonObject o = JsonParser.parseString(l.substring(8)).getAsJsonObject();
                    String name = Assistant.str(o, "name"), title = Assistant.str(o, "title"), value = Assistant.str(o, "value");
                    have.addProperty((i + 1) + "." + name, value);
                    have.addProperty((i + 1) + ".title." + name, title);
                    outcome(node, title, value);
                }
                state.add("have", have);
                if (!said.contains("All steps done.")) {
                    String why = said.stream().filter(l -> l.startsWith("RUN FAILED: ") || l.startsWith("STOPPED: "))
                            .reduce((a, b) -> b).orElse(stopped ? "Stopped by the user." : "The step ended early. See the activity log.");
                    fail(state, node, why, saved);
                    return;
                }
                node.addProperty("status", "done");
                emit(state);
                if (!(mode.equals("save") || mode.equals("approve")) && !web) {
                    line("Stopping after step " + (i + 1) + ": only Fill and save, or approve, runs the next steps.");
                    end(agent);
                    agent = null;
                    leave(own, mode, pid);
                    return;
                }
                String wait = Assistant.str(part, "wait");
                if (!last && !web && wait.matches("\\d{1,3}") && !wait.equals("0")) {
                    int seconds = Integer.parseInt(wait);
                    line("Waiting " + seconds + " s before the next step");
                    for (int s = 0; s < seconds * 4 && !stopped; s++) Thread.sleep(250);
                }
            }
            if (stopped) line("Stopped by the user.");
            else {
                line("WORKFLOW complete.");
                forget();
                end(agent);
                agent = null;
                leave(own, mode, pid);
            }
        } finally {
            end(agent);
        }
    }

    /** Signs out once the workflow has succeeded, when that was asked for. */
    static void leave(JsonObject own, String mode, String pid) throws Exception {
        if (!AgentGui.leaves(own, mode)) return;
        ProcessBuilder out = AgentGui.signOut(pid, own);
        if (out == null) line(AgentGui.SEVERAL_FORMS);
        else follow(out.start());
    }

    /** Closing its input tells a waiting agent there are no more steps. */
    static void end(Process agent) throws Exception {
        if (agent == null) return;
        agent.getOutputStream().close();
        if (!agent.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) agent.destroy();
    }

    /** "1.header.item" and "1.line.item" are values the person gave; anything else is what a run handed on. */
    static String source(String from, JsonObject values, JsonObject have) {
        String[] at = from.split("\\.", 3);
        if (at.length == 3 && at[0].matches("\\d+") && at[1].matches("header|line")) {
            int step = Integer.parseInt(at[0]) - 1;
            JsonArray parts = values.getAsJsonArray("parts");
            if (step < 0 || step >= parts.size()) return "";
            JsonObject mine = parts.get(step).getAsJsonObject();
            JsonObject block = at[1].equals("header") ? mine.getAsJsonObject("header") : mine.getAsJsonArray("lines").get(0).getAsJsonObject();
            return Assistant.str(block, at[2]);
        }
        return Assistant.str(have, from);
    }

    static void outcome(JsonObject node, String title, String value) {
        JsonObject o = new JsonObject();
        o.addProperty("title", title);
        o.addProperty("value", value);
        JsonArray all = node.getAsJsonArray("outcomes");
        for (int i = all.size() - 1; i >= 0; i--)
            if (Assistant.str(all.get(i).getAsJsonObject(), "title").equals(title)) all.remove(i);
        all.add(o);
    }

    static void fail(JsonObject state, JsonObject node, String why, boolean saved) {
        node.addProperty("status", "failed");
        node.addProperty("error", why);
        node.addProperty("saved", saved);
        emit(state);
        line("WORKFLOW stopped: " + why);
    }

    /** Makes the process the one that answers and "stop" go to, and waits for it. Returns a Forms pid it reported. */
    static String follow(Process p) throws InterruptedException {
        synchronized (AgentGui.class) {
            AgentGui.run = p;
        }
        String opened = AgentGui.read(p);
        p.waitFor();
        return opened;
    }

    static void emit(JsonObject state) {
        line("FLOW " + state);
        if (keeping == null) return;
        keeping.add("state", state);
        try {
            Files.createDirectories(KEPT.getParent());
            Files.writeString(KEPT, keeping.toString());
        } catch (java.io.IOException e) {
            line("The workflow could not be kept for Resume: " + e.getMessage());
        }
    }

    /** {"flow": {form, mode, values, state}} for a workflow that did not complete, else {}. {"clear":"true"} drops it. */
    static JsonObject last(JsonObject in) throws java.io.IOException {
        if (Assistant.str(in, "clear").equals("true")) forget();
        JsonObject out = new JsonObject();
        if (Files.exists(KEPT)) out.add("flow", JsonParser.parseString(Files.readString(KEPT)));
        return out;
    }

    static void forget() {
        try {
            Files.deleteIfExists(KEPT);
        } catch (java.io.IOException e) {
            line("The kept workflow could not be removed: " + e.getMessage());
        }
    }

    static void line(String text) {
        synchronized (AgentGui.class) {
            AgentGui.log.add(text);
        }
    }
}
