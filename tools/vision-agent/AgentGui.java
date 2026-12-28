import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.google.gson.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.*;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Web page for the hybrid agent. The local model only reads the person's words into the value names of a form
 * dictionary (forms/*.json); this program turns the values into steps in the form's order, and HybridAgent.java
 * runs them. Listens on this computer only.
 *
 * <p>Run from the project root after "mvn compile", then open the printed address:
 * java -cp "target/classes:src/test/resources:target/lib/*" tools/vision-agent/AgentGui.java [--port 8765] [--pid N] [--model name]
 */
public class AgentGui {
    static final Path HOME = Path.of("tools/vision-agent");
    static final String TOKEN = new BigInteger(130, new SecureRandom()).toString(32);
    static final List<String> NUMBERS = List.of("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
            "eleven", "twelve");
    static String fixedPid;
    static int port = 8765;

    // The one run: its output, and whether it waits for an answer. Guarded by AgentGui.class.
    static final List<String> log = new ArrayList<>();
    static Process run;
    static boolean busy; // opening Forms or running the agent
    static int runNumber;
    static String question;

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--pid" -> fixedPid = args[++i];
                case "--model" -> VisionAgent.model = args[++i];
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        server.createContext("/", AgentGui::handle);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
        System.out.println("Open http://127.0.0.1:" + port + "/?t=" + TOKEN);
    }

    static void handle(HttpExchange x) throws IOException {
        try (x) {
            // The page starts EBS transactions: refuse other host names, and calls without this run's token.
            String host = x.getRequestHeaders().getFirst("Host"), path = x.getRequestURI().getPath();
            if (host == null || !host.matches("(127\\.0\\.0\\.1|localhost):" + port)) {
                send(x, 403, "text/plain", "forbidden");
            } else if (path.equals("/")) {
                if (("t=" + TOKEN).equals(x.getRequestURI().getQuery()))
                    send(x, 200, "text/html; charset=utf-8", Files.readString(HOME.resolve("gui.html")));
                else send(x, 403, "text/plain", "Open the address printed by AgentGui, with its ?t= part.");
            } else if (!TOKEN.equals(x.getRequestHeaders().getFirst("X-Token"))) {
                send(x, 403, "text/plain", "forbidden");
            } else {
                String text = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                JsonObject in = text.isBlank() ? new JsonObject() : JsonParser.parseString(text).getAsJsonObject();
                JsonObject out;
                try {
                    out = switch (path) {
                        case "/api/state" -> state(in);
                        case "/api/understand" -> understand(VisionAgent.str(in, "text"));
                        case "/api/plan" -> plan(in);
                        case "/api/samples" -> samples(in);
                        case "/api/history" -> history();
                        case "/api/learn" -> learn(VisionAgent.str(in, "function"), in.has("current"), VisionAgent.str(in, "session"), in);
                        case "/api/draft" -> draft(in);
                        case "/api/skill" -> saveSkill(in);
                        case "/api/remove-field" -> removeField(in);
                        case "/api/approval" -> setApproval(in);
                        case "/api/run" -> start(in);
                        case "/api/open" -> openOnly(in);
                        case "/api/settings" -> settings(in);
                        case "/api/input" -> input(VisionAgent.str(in, "line"));
                        default -> throw new IllegalArgumentException("no such call");
                    };
                } catch (Exception e) {
                    out = new JsonObject();
                    out.addProperty("error", e instanceof ConnectException ? "The model server (Ollama) is not running." : String.valueOf(e.getMessage()));
                }
                send(x, 200, "application/json", out.toString());
            }
        }
    }

    static void send(HttpExchange x, int code, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", type);
        x.getResponseHeaders().set("Cache-Control", "no-store");
        x.sendResponseHeaders(code, bytes.length);
        x.getResponseBody().write(bytes);
    }

    /** One dictionary per transaction: forms/<id>.json, with its notes in skills/<id>.md. */
    static Map<String, JsonObject> dictionaries() throws IOException {
        Map<String, JsonObject> all = new TreeMap<>();
        try (var files = Files.newDirectoryStream(HOME.resolve("forms"), "*.json")) {
            for (Path f : files) {
                String id = f.getFileName().toString().replaceFirst("\\.json$", "");
                if (!id.equals("samples")) all.put(id, JsonParser.parseString(Files.readString(f)).getAsJsonObject());
            }
        }
        inherit(all);
        return all;
    }

    /** A flow is a skill that "uses" another one for its fields and adds, under "then", what follows approval. */
    static void inherit(Map<String, JsonObject> all) {
        for (JsonObject flow : all.values()) {
            JsonObject base = all.get(VisionAgent.str(flow, "uses"));
            if (base != null) base.entrySet().forEach(e -> {
                if (!flow.has(e.getKey())) flow.add(e.getKey(), e.getValue().deepCopy());
            });
        }
    }

    /** A skill as its file has it, for writing back. */
    static JsonObject ownFile(String id) throws IOException {
        dictionary(id); // only an existing skill
        return JsonParser.parseString(Files.readString(HOME.resolve("forms/" + id + ".json"))).getAsJsonObject();
    }

    static JsonObject dictionary(String id) throws IOException {
        JsonObject form = dictionaries().get(id);
        if (form == null) throw new IllegalArgumentException("There is no skill called " + id + ".");
        return form;
    }

    // ---- open Forms clients, and how to open a new one ----

    static final Map<String, String> titles = new HashMap<>(); // pid -> its windows, read once per run
    static final Path SETTINGS = Path.of(".ta-profile/vision-settings.json");
    static String password = ""; // kept in memory only

    /** Every open client. The pid given with --pid limits the list to that one. */
    static JsonArray sessions(boolean working) {
        synchronized (titles) {
        return list(working);
        }
    }

    private static JsonArray list(boolean working) {
        List<String> patterns = ConfigManager.getInstance().getList("forms.agent.vm.patterns");
        JsonArray all = new JsonArray();
        for (var vm : com.sun.tools.attach.VirtualMachine.list()) {
            if (fixedPid != null ? !vm.id().equals(fixedPid) : patterns.stream().noneMatch(vm.displayName()::contains)) continue;
            // Reading the windows attaches to the client, which must not happen beside a run.
            if (!working && !titles.containsKey(vm.id())) {
                System.setProperty("forms.agent.pid", vm.id());
                FormsAgentClient.getInstance().snapshot().ifPresent(s -> {
                    String open = String.join(", ", s.windows().stream().filter(w -> !w.equals("Forms main frame")).toList());
                    if (!open.isEmpty()) titles.put(vm.id(), open);
                });
            }
            // The host only: the rest of the launch address carries a sign-in ticket.
            Matcher host = Pattern.compile("https?://([^/:? ]+)").matcher(vm.displayName());
            JsonObject one = new JsonObject();
            one.addProperty("pid", vm.id());
            one.addProperty("label", (host.find() ? host.group(1) + " · " : "") + titles.getOrDefault(vm.id(), "windows not read") + " (" + vm.id() + ")");
            all.add(one);
        }
        return all;
    }

    /** Saves what is given; returns what is in force. The password is never written to disk or sent back. */
    static synchronized JsonObject settings(JsonObject in) throws Exception {
        JsonObject s = Files.exists(SETTINGS) ? JsonParser.parseString(Files.readString(SETTINGS)).getAsJsonObject() : new JsonObject();
        if (in.has("save")) {
            JsonObject save = in.getAsJsonObject("save");
            for (String key : new String[] {"url", "username", "responsibility", "menu"}) s.addProperty(key, VisionAgent.str(save, key).trim());
            String given = VisionAgent.str(save, "password");
            if (!given.isEmpty()) password = given;
            Files.createDirectories(SETTINGS.getParent());
            Files.writeString(SETTINGS, pretty(s));
        }
        ConfigManager config = ConfigManager.getInstance();
        Map<String, String> fallback = Map.of("url", config.get("app.base.url", "https://ebsdemo.cloudteamlab.com"),
                "username", config.get("app.username", ""), "responsibility", "Purchasing, Vision Operations (USA)",
                "menu", "Requisitions > Requisitions");
        JsonObject out = new JsonObject();
        fallback.forEach((key, value) -> out.addProperty(key, VisionAgent.str(s, key).isEmpty() ? value : VisionAgent.str(s, key)));
        out.addProperty("hasPassword", !password.isEmpty() || config.find("app.password").isPresent());
        return out;
    }

    static ProcessBuilder opener(JsonObject own) throws Exception {
        JsonObject s = settings(new JsonObject());
        override(own, s);
        ProcessBuilder b = new ProcessBuilder(java(), "-cp", System.getProperty("java.class.path"), HOME.resolve("OpenForms.java").toString(),
                "--responsibility", VisionAgent.str(s, "responsibility"), "--menu", VisionAgent.str(s, "menu"),
                "--model", VisionAgent.model);
        // Through the environment, so that the password is not on the command line.
        b.environment().put("APP_EBS_BASE_URL", VisionAgent.str(s, "url"));
        b.environment().put("APP_EBS_USERNAME", VisionAgent.str(s, "username"));
        if (!password.isEmpty()) b.environment().put("APP_EBS_PASSWORD", password);
        return b.redirectErrorStream(true);
    }

    /** A responsibility or menu path given for one request, sample or skill replaces the default. */
    static void override(JsonObject from, JsonObject to) {
        for (String key : new String[] {"responsibility", "menu"}) {
            String value = VisionAgent.str(from, key).trim();
            if (!value.isEmpty()) to.addProperty(key, value);
        }
    }

    static String java() {
        return ProcessHandle.current().info().command().orElse("java");
    }

    static JsonObject openOnly(JsonObject own) throws Exception {
        begin(null, "new", own);
        return new JsonObject();
    }

    // ---- sample requests, kept in a file so they outlast restarts and browsers ----

    /** {} lists them; {"save": {name, text, values}} adds or replaces one by name; {"remove": name} deletes one. */
    static synchronized JsonObject samples(JsonObject in) throws Exception {
        Path file = HOME.resolve("forms/samples.json");
        JsonArray all = Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonArray() : new JsonArray();
        JsonObject save = in.has("save") ? in.getAsJsonObject("save") : null;
        String name = (save != null ? VisionAgent.str(save, "name") : VisionAgent.str(in, "remove")).trim();
        if (save != null && name.isEmpty()) throw new IllegalArgumentException("The sample needs a name.");
        if (!name.isEmpty()) {
            JsonArray next = new JsonArray();
            all.forEach(s -> {
                if (!VisionAgent.str(s.getAsJsonObject(), "name").equalsIgnoreCase(name)) next.add(s);
            });
            if (save != null) {
                JsonObject sample = new JsonObject();
                sample.addProperty("name", name);
                sample.addProperty("text", VisionAgent.str(save, "text").trim());
                override(save, sample);
                if (save.has("values") && save.get("values").isJsonObject()) {
                    sample.addProperty("form", VisionAgent.str(save, "form"));
                    sample.add("values", clean(dictionary(VisionAgent.str(save, "form")), save.getAsJsonObject("values")));
                }
                next.add(sample);
            }
            all = next;
            Files.writeString(file, new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(all) + "\n");
        }
        JsonObject out = new JsonObject();
        out.add("samples", all);
        return out;
    }

    // ---- words to values ----

    /** The model picks the skill whose task the request is, or none, and reads the values with that skill's names. */
    static JsonObject understand(String text) throws Exception {
        if (text.isBlank()) throw new IllegalArgumentException("Type what you want to do first.");
        Map<String, JsonObject> forms = dictionaries();
        StringBuilder tasks = new StringBuilder();
        forms.forEach((id, form) -> {
            tasks.append("\nTask \"").append(id).append("\": ").append(VisionAgent.str(form, "about")).append(". Value names:\n");
            for (String block : new String[] {"header", "line"})
                form.getAsJsonObject(block).asMap().forEach((key, f) -> tasks.append(block).append('.').append(key)
                        .append(" - ").append(VisionAgent.str(f.getAsJsonObject(), "title"))
                        .append(", also called ").append(f.getAsJsonObject().get("aliases")).append('\n'));
        });
        long since = System.currentTimeMillis();
        JsonObject r = VisionAgent.json(VisionAgent.chat(
                "You read a request, decide which one of the known tasks it is, and pick out its values.\nKnown tasks:" + tasks
                        + "A task fits only when it does the same thing to the same kind of record: a purchase order is not a requisition. "
                        + "When none fits, answer \"none\"; never pick the nearest one. "
                        + "When the request asks for a chain of documents, pick the task that covers the whole chain.\n"
                        + "Today is " + LocalDate.now() + ". Write dates as DD-MON-YYYY, for example 05-JAN-2027. Write numbers as digits.\n"
                        + "Copy values exactly as the person wrote them. Never invent, guess or complete a value: leave it out instead.",
                "Request:\n" + text + "\nReply with ONLY JSON {\"task\":\"a known task name or none\","
                        + "\"function\":\"the Oracle Forms function that does this request, for example Purchase Orders\","
                        + "\"header\":{},\"lines\":[{}],\"other\":[\"each detail of the request that no value name covers\"]} "
                        + "using only that task's value names, without the header. and line. prefixes. \"other\" is empty when all is covered.", null, true));
        double seconds = Math.round((System.currentTimeMillis() - since) / 100.0) / 10.0;
        String id = VisionAgent.str(r, "task");
        JsonObject out;
        if (forms.containsKey(id)) {
            out = clean(forms.get(id), r);
            out.addProperty("form", id);
            out.addProperty("app", app(forms.get(id)));
            // Details with no field in the skill would otherwise vanish without a word.
            if (r.has("other") && r.get("other").isJsonArray()) out.add("other", r.get("other"));
        } else {
            out = new JsonObject();
            out.addProperty("noSkill", true);
            out.addProperty("function", VisionAgent.str(r, "function").replaceAll("(?i)^none$", ""));
        }
        out.addProperty("seconds", seconds);
        return out;
    }

    /** Only names the dictionary has, as trimmed text; always a header and at least one line. */
    static JsonObject clean(JsonObject form, JsonObject in) {
        JsonObject out = new JsonObject();
        out.add("header", keep(form.getAsJsonObject("header"), in.get("header")));
        JsonArray lines = new JsonArray();
        if (in.has("lines") && in.get("lines").isJsonArray())
            for (JsonElement l : in.getAsJsonArray("lines")) lines.add(keep(form.getAsJsonObject("line"), l));
        if (lines.isEmpty()) lines.add(keep(form.getAsJsonObject("line"), null));
        out.add("lines", lines);
        return out;
    }

    static JsonObject keep(JsonObject known, JsonElement given) {
        JsonObject out = new JsonObject();
        for (String key : known.keySet()) {
            String value = given != null && given.isJsonObject() ? VisionAgent.str(given.getAsJsonObject(), key).trim() : "";
            int word = NUMBERS.indexOf(value.toLowerCase()); // the model can copy "two" despite being asked for digits
            out.addProperty(key, word >= 0 && VisionAgent.str(known.getAsJsonObject(key), "type").equals("number") ? String.valueOf(word + 1) : value);
        }
        if (given != null && given.isJsonObject()) for (String key : given.getAsJsonObject().keySet())
            if (key.startsWith("+")) out.addProperty(key, VisionAgent.str(given.getAsJsonObject(), key).trim());
        return out;
    }

    // ---- values to steps: the dictionary and the form's order, no model ----

    /** Which of the two applications a skill works in: the OAF web pages, or Oracle Forms (the default). */
    static String app(JsonObject form) {
        return VisionAgent.str(form, "app").equals("web") ? "web" : "forms";
    }

    /** The steps of a web skill, with the values put in; a step whose value was not given is left out. */
    static JsonObject webPlan(String id, JsonObject form, JsonObject values) {
        JsonObject header = values.getAsJsonObject("header");
        JsonArray steps = new JsonArray(), problems = new JsonArray();
        steps: for (JsonElement e : form.getAsJsonArray("steps")) {
            JsonObject s = e.getAsJsonObject().deepCopy();
            for (String part : new String[] {"target", "field", "value"}) {
                if (!s.has(part)) continue;
                String text = s.get(part).getAsString();
                for (String key : header.keySet()) {
                    if (!text.contains("{" + key + "}")) continue;
                    if (header.get(key).getAsString().isEmpty()) continue steps;
                    text = text.replace("{" + key + "}", header.get(key).getAsString());
                }
                s.addProperty(part, text);
            }
            steps.add(s);
        }
        List<String> goal = new ArrayList<>(), needed = new ArrayList<>();
        header.keySet().forEach(key -> {
            String value = header.get(key).getAsString();
            if (!value.isEmpty()) goal.add(VisionAgent.str(form.getAsJsonObject("header").getAsJsonObject(key), "title") + " = " + value);
        });
        if (form.has("requireOne")) {
            form.getAsJsonArray("requireOne").forEach(k -> needed.add(k.getAsString()));
            if (needed.stream().allMatch(k -> VisionAgent.str(header, k).isEmpty()))
                problems.add("Give " + String.join(" or ", needed.stream()
                        .map(k -> VisionAgent.str(form.getAsJsonObject("header").getAsJsonObject(k), "title")).toList()));
        }
        JsonObject out = new JsonObject();
        out.add("steps", steps);
        out.add("problems", problems);
        out.addProperty("goal", VisionAgent.str(form, "about") + ": " + String.join("; ", goal));
        for (String key : new String[] {"responsibility", "menu"}) out.addProperty(key, VisionAgent.str(form, key));
        out.addProperty("skill", id);
        return out;
    }

    static JsonObject plan(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form");
        JsonObject form = dictionary(id), values = clean(form, in.getAsJsonObject("values"));
        if (app(form).equals("web")) return webPlan(id, form, values);
        String mode = VisionAgent.str(in, "mode");
        JsonArray steps = new JsonArray(), problems = new JsonArray();
        List<String> goal = new ArrayList<>();
        steps.add(step("op", "open", "name", VisionAgent.str(form, "function")));
        goal.add("Open " + VisionAgent.str(form, "function"));
        extra(form, "before", steps);
        fill(form.getAsJsonObject("header"), values.getAsJsonObject("header"), 0, steps, problems, goal);
        JsonArray lines = values.getAsJsonArray("lines");
        for (int i = 0; i < lines.size(); i++)
            fill(form.getAsJsonObject("line"), lines.get(i).getAsJsonObject(), i + 1, steps, problems, goal);
        extra(form, "after", steps);
        if (mode.equals("save") || mode.equals("approve")) {
            steps.add(step("op", "save"));
            steps.add(step("op", "read", "field", VisionAgent.str(form, "number")));
            goal.add("save");
        }
        if (mode.equals("approve")) {
            steps.add(step("op", "approve"));
            goal.add("approve");
        }
        // A flow carries on once its first record is saved or approved, whichever it says it needs.
        if (form.has("then") && mode.equals(finish(form))) {
            for (JsonElement s : steps) if (VisionAgent.str(s.getAsJsonObject(), "op").equals("read"))
                s.getAsJsonObject().addProperty("as", VisionAgent.str(form, "capture"));
            for (JsonElement next : form.getAsJsonArray("then")) {
                JsonObject s = next.getAsJsonObject().deepCopy();
                // found now, not after records have been created
                if (!VisionAgent.str(s, "op").matches("open|set|click|key|menu|read|wait|selectall|ask|save|approve"))
                    problems.add("The flow has an unknown step: " + VisionAgent.str(s, "op"));
                if (VisionAgent.str(s, "op").equals("approve")) s.addProperty("again", "true");
                steps.add(s);
            }
            goal.add("then " + VisionAgent.str(form, "about"));
        }
        JsonObject out = new JsonObject();
        override(form, out); // a skill may name the responsibility and menu that open its form
        out.add("steps", steps);
        out.add("vars", values.getAsJsonObject("header")); // later steps may use {supplier} and the like
        out.add("problems", problems);
        out.addProperty("goal", String.join("; ", goal));
        out.addProperty("skill", id);
        out.addProperty("record", VisionAgent.str(form, "record"));
        out.addProperty("number", VisionAgent.str(form, "number"));
        return out;
    }

    static String finish(JsonObject form) {
        return VisionAgent.str(form, "finish").equals("save") ? "save" : "approve";
    }

    /** Navigation a skill needs besides filling fields: steps listed under "before" or "after" in its dictionary. */
    static void extra(JsonObject form, String when, JsonArray steps) {
        if (form.has(when)) form.getAsJsonArray(when).forEach(steps::add);
    }

    /** One set step per value, in the dictionary's order. A field of the current line takes no line number. */
    static void fill(JsonObject fields, JsonObject values, int line, JsonArray steps, JsonArray problems, List<String> goal) {
        for (var entry : fields.entrySet()) {
            JsonObject field = entry.getValue().getAsJsonObject();
            String value = VisionAgent.str(values, entry.getKey()), title = VisionAgent.str(field, "title");
            String where = line > 0 ? title + " on line " + line : title;
            if (value.isEmpty()) {
                if (field.has("required")) problems.add(where + " is missing");
                continue;
            }
            if (VisionAgent.str(field, "type").equals("date") && !value.matches("(?i)\\d{2}-[a-z]{3}-\\d{4}"))
                problems.add(where + " must look like 05-JAN-2027");
            if (VisionAgent.str(field, "type").equals("number") && !value.matches("\\d+(\\.\\d+)?"))
                problems.add(where + " must be a number");
            JsonObject s = step("op", "set", "field", VisionAgent.str(field, "label"), "value", value);
            s.addProperty("line", field.has("current") ? 0 : line);
            steps.add(s);
            goal.add(where + " = " + value);
        }
        for (String key : values.keySet()) {
            String value = VisionAgent.str(values, key);
            if (!key.startsWith("+") || value.isEmpty()) continue;
            JsonObject s = step("op", "set", "field", key.substring(1), "value", value);
            s.addProperty("line", line);
            steps.add(s);
            goal.add(key.substring(1) + (line > 0 ? " on line " + line : "") + " = " + value);
        }
    }

    static JsonObject step(String... pairs) {
        JsonObject s = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) s.addProperty(pairs[i], pairs[i + 1]);
        return s;
    }

    // ---- the run ----

    static JsonObject start(JsonObject in) throws Exception {
        String mode = VisionAgent.str(in, "mode");
        if (!mode.matches("check|fill|save|approve")) throw new IllegalArgumentException("unknown mode " + mode);
        JsonObject skill = dictionary(VisionAgent.str(in, "form"));
        if (mode.equals("approve") && !VisionAgent.str(skill, "approve").equals("true"))
            throw new IllegalArgumentException("Approval is not allowed for this skill.");
        JsonObject planned = plan(in);
        if (!planned.getAsJsonArray("problems").isEmpty()) throw new IllegalArgumentException("Complete the values first.");
        override(in, planned);
        if (app(skill).equals("web")) {
            web(planned);
            return new JsonObject();
        }
        // A flow that starts from a saved record may approve a later one, which "save" alone would stop short of.
        launch(planned, skill.has("then") && mode.equals(finish(skill)) ? "approve" : mode, VisionAgent.str(in, "session"));
        return new JsonObject();
    }

    /** A web task needs no Forms client: it runs in the signed-in browser. */
    static synchronized void web(JsonObject planned) throws Exception {
        if (busy) throw new IllegalStateException("A run is already going.");
        Files.createDirectories(Path.of("target/vision-agent"));
        Path file = Path.of("target/vision-agent/gui-web-plan.json");
        Files.writeString(file, planned.toString());
        ProcessBuilder b = opener(planned); // for the sign-in settings
        b.command(java(), "-cp", System.getProperty("java.class.path"), HOME.resolve("WebTask.java").toString(), "--model", VisionAgent.model, file.toString());
        start(b.start());
    }

    /** session is the pid of an open client, "new" to open one, or empty when there is at most one. */
    static void launch(JsonObject planned, String mode, String session) throws Exception {
        List<String> open = new ArrayList<>();
        sessions(true).forEach(s -> open.add(VisionAgent.str(s.getAsJsonObject(), "pid")));
        String pid = session;
        if (session.isEmpty()) {
            if (open.size() > 1) throw new IllegalStateException("Several Forms windows are open. Choose the one to use.");
            pid = open.isEmpty() ? "new" : open.get(0);
        } else if (!session.equals("new") && !open.contains(session))
            throw new IllegalStateException("That Forms window has been closed. Choose another.");
        Files.createDirectories(Path.of("target/vision-agent"));
        Path file = Path.of("target/vision-agent/gui-plan.json");
        List<String> command = new ArrayList<>(List.of(java(), "-cp", System.getProperty("java.class.path"),
                HOME.resolve("HybridAgent.java").toString(), "--model", VisionAgent.model, "--plan"));
        switch (mode) {
            case "check" -> command.add("--dry-run");
            case "fill" -> command.add("--no-save");
            case "save" -> command.addAll(List.of("--no-approve", "--yes-save")); // the person chose it on the page
            default -> command.add("--yes-save");
        }
        command.add(file.toString());
        synchronized (AgentGui.class) {
            if (busy) throw new IllegalStateException("A run is already going.");
            Files.writeString(file, planned.toString());
            begin(command, pid, planned);
        }
    }

    /** Opens Forms first when pid is "new", then runs the agent command on it; a null command only opens Forms. */
    static synchronized void begin(List<String> command, String pid, JsonObject own) throws Exception {
        if (busy) throw new IllegalStateException("A run is already going.");
        boolean opening = pid.equals("new");
        Process first = opening ? opener(own).start() : agent(command, pid);
        follow(first, opening ? command : null);
    }

    static synchronized void start(Process p) {
        follow(p, null);
    }

    /** Takes a started process as the run; then, when given, the agent command once that process has opened Forms. */
    static synchronized void follow(Process first, List<String> then) {
        busy = true;
        log.clear();
        question = null;
        runNumber++;
        run = first;
        new Thread(() -> {
            try {
                String opened = read(first);
                if (then != null && first.waitFor() == 0 && opened != null) {
                    Process next;
                    synchronized (AgentGui.class) {
                        next = run = agent(then, opened);
                    }
                    read(next);
                } else first.waitFor();
            } catch (Exception e) {
                synchronized (AgentGui.class) {
                    log.add("STOPPED: " + e.getMessage());
                }
            } finally {
                synchronized (AgentGui.class) {
                    busy = false;
                }
                synchronized (titles) {
                    titles.clear(); // the run changed which windows are open
                }
            }
        }).start();
    }

    static Process agent(List<String> command, String pid) throws IOException {
        List<String> full = new ArrayList<>(command);
        full.addAll(full.size() - 1, List.of("--pid", pid)); // the plan file stays last
        return new ProcessBuilder(full).redirectErrorStream(true).start();
    }

    // ---- a new skill: open the function, read its fields, let the model match the request to them ----

    static JsonObject learn(String function, boolean current, String session, JsonObject own) throws Exception {
        if (!current && function.isBlank()) throw new IllegalArgumentException("Give the function name as the Navigator shows it.");
        JsonObject planned = new JsonObject();
        JsonArray steps = new JsonArray();
        if (!current) steps.add(step("op", "open", "name", function.trim()));
        planned.add("steps", steps);
        planned.addProperty("goal", "Read the fields of " + (current ? "the open form" : function.trim()));
        planned.addProperty("skill", "new");
        planned.addProperty("record", "record");
        planned.addProperty("number", "Number");
        override(own, planned);
        launch(planned, "check", session);
        return new JsonObject();
    }

    /** The model only chooses labels out of the ones the form has; the order is the order on the screen. */
    static JsonObject draft(JsonObject in) throws Exception {
        String function = VisionAgent.str(in, "function").trim();
        Map<String, JsonObject> fields = new LinkedHashMap<>();
        in.getAsJsonArray("fields").forEach(f -> fields.put(VisionAgent.str(f.getAsJsonObject(), "label"), f.getAsJsonObject()));
        JsonObject r = VisionAgent.json(VisionAgent.chat(
                "You prepare the field list for one task in an Oracle Forms window. Choose from the field labels given, and no others.",
                "Request:\n" + VisionAgent.str(in, "text") + "\nFunction: " + function + "\nField labels of the form: " + fields.keySet()
                        + "\nReply with ONLY JSON {\"about\":\"create a ...\",\"record\":\"what is created\",\"number\":\"label that holds its number\","
                        + "\"fields\":[{\"label\":\"one of the labels\",\"key\":\"camelCase name\",\"type\":\"text, number or date\","
                        + "\"value\":\"the value the request gives, copied exactly, dates as DD-MON-YYYY, else empty\"}]}. "
                        + "List the fields a person fills for this request.", null, true));
        List<JsonObject> chosen = new ArrayList<>();
        r.getAsJsonArray("fields").forEach(f -> {
            if (fields.containsKey(VisionAgent.str(f.getAsJsonObject(), "label"))) chosen.add(f.getAsJsonObject());
        });
        if (chosen.isEmpty()) throw new IllegalStateException("The model matched no field of " + function + " to the request.");
        java.util.function.Function<JsonObject, JsonObject> at = f -> fields.get(VisionAgent.str(f, "label"));
        chosen.sort(Comparator.<JsonObject>comparingInt(f -> at.apply(f).get("y").getAsInt()).thenComparingInt(f -> at.apply(f).get("x").getAsInt()));
        JsonObject form = new JsonObject(), header = new JsonObject(), line = new JsonObject(), headerValues = new JsonObject(), lineValues = new JsonObject();
        form.addProperty("function", function);
        for (String key : new String[] {"about", "record", "number"}) form.addProperty(key, VisionAgent.str(r, key));
        for (JsonObject f : chosen) {
            String label = VisionAgent.str(f, "label"), key = VisionAgent.str(f, "key");
            boolean repeats = at.apply(f).get("rows").getAsInt() > 1;
            JsonObject entry = new JsonObject();
            entry.addProperty("title", label);
            entry.addProperty("label", label);
            if (!VisionAgent.str(f, "type").equals("text")) entry.addProperty("type", VisionAgent.str(f, "type"));
            entry.add("aliases", new JsonArray());
            (repeats ? line : header).add(key, entry);
            (repeats ? lineValues : headerValues).addProperty(key, VisionAgent.str(f, "value"));
        }
        form.add("header", header);
        form.add("line", line);
        JsonObject values = new JsonObject();
        values.add("header", headerValues);
        JsonArray lines = new JsonArray();
        lines.add(lineValues);
        values.add("lines", lines);
        JsonObject out = new JsonObject();
        out.add("dictionary", form);
        out.add("values", values);
        return out;
    }

    static JsonObject saveSkill(JsonObject in) throws Exception {
        JsonObject form = in.getAsJsonObject("dictionary");
        for (String key : new String[] {"function", "about", "record", "number"})
            if (VisionAgent.str(form, key).isBlank()) throw new IllegalArgumentException("The skill needs \"" + key + "\".");
        if (!form.has("header") || !form.has("line")) throw new IllegalArgumentException("The skill needs \"header\" and \"line\".");
        String name = VisionAgent.str(in, "name").isBlank() ? VisionAgent.str(form, "function") : VisionAgent.str(in, "name");
        String id = name.trim().toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (id.isEmpty() || id.equals("samples") || id.equals("forms")) throw new IllegalArgumentException("That name cannot be used.");
        Path file = HOME.resolve("forms/" + id + ".json"), notes = HOME.resolve("skills/" + id + ".md");
        if (Files.exists(file)) throw new IllegalStateException("There is already a skill named " + id + ". Enter another skill name.");
        Files.writeString(file, pretty(form));
        if (!Files.exists(notes))
            Files.writeString(notes, "# Skill: " + VisionAgent.str(form, "about") + "\n\n## " + VisionAgent.str(form, "function")
                    + " window\n- Add what a person needs to know about this form: field order, traps, what happens on save.\n");
        JsonObject out = new JsonObject();
        out.addProperty("form", id);
        return out;
    }

    /** Takes one field out of a skill, in its file. */
    static synchronized JsonObject removeField(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form"), block = VisionAgent.str(in, "block");
        JsonObject form = ownFile(id);
        if (!form.has(block) && !VisionAgent.str(form, "uses").isEmpty()) form = ownFile(id = VisionAgent.str(form, "uses"));
        if (!block.matches("header|line")) throw new IllegalArgumentException("unknown block " + block);
        form.getAsJsonObject(block).remove(VisionAgent.str(in, "key"));
        Files.writeString(HOME.resolve("forms/" + id + ".json"), pretty(form));
        return new JsonObject();
    }

    /** Says in the skill's file whether its record may be submitted for approval. Without it, it may not. */
    static synchronized JsonObject setApproval(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form");
        JsonObject form = ownFile(id);
        form.addProperty("approve", VisionAgent.str(in, "allowed").equals("true"));
        Files.writeString(HOME.resolve("forms/" + id + ".json"), pretty(form));
        return new JsonObject();
    }

    static String pretty(JsonElement json) {
        return new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(json) + "\n";
    }

    // ---- past runs, read from their run.log ----

    static final Pattern STEP = Pattern.compile(
            "^\\[(AGENT \\+ VISION|AGENT)\\](?: \\(on vision's correction\\))? \\d+\\. (.*?)\\s{3}(ok|FAILED)(.*?)(?:\\s\\s<(.*)>)?$");

    static JsonObject history() throws IOException {
        List<Path> logs = new ArrayList<>();
        for (String root : new String[] {".ta-profile/vision-runs", "target/vision-agent"}) {
            if (!Files.isDirectory(Path.of(root))) continue;
            try (var dirs = Files.newDirectoryStream(Path.of(root), "hybrid-*")) {
                for (Path d : dirs) if (Files.exists(d.resolve("run.log"))) logs.add(d.resolve("run.log"));
            }
        }
        logs.sort(Comparator.comparing((Path p) -> p.getParent().getFileName().toString()).reversed());
        JsonArray runs = new JsonArray();
        for (Path p : logs.subList(0, Math.min(30, logs.size()))) runs.add(summary(p));
        JsonObject out = new JsonObject();
        out.add("runs", runs);
        return out;
    }

    static JsonObject summary(Path log) throws IOException {
        JsonObject out = new JsonObject();
        out.addProperty("id", log.getParent().getFileName().toString().substring(7));
        out.addProperty("file", log.toString());
        out.addProperty("result", "did not finish");
        JsonArray steps = new JsonArray();
        boolean repeated = false; // the steps are listed again at the end of the log
        for (String line : Files.readAllLines(log)) {
            Matcher m = STEP.matcher(line);
            if (line.startsWith("Who did each step")) repeated = true;
            else if (m.matches() && !repeated) {
                JsonObject s = new JsonObject();
                s.addProperty("what", m.group(2));
                s.addProperty("ok", m.group(3).equals("ok"));
                s.addProperty("vision", !m.group(1).equals("AGENT"));
                number(s, "seconds", m.group(4), "ok, ([\\d.]+) s|, ([\\d.]+) s");
                number(s, "waiting", m.group(4), "([\\d.]+) s waiting for Forms");
                if (m.group(5) != null) s.addProperty("how", m.group(5));
                steps.add(s);
            } else if (line.startsWith("Task: ")) out.addProperty("task", line.substring(6));
            else if (line.startsWith("All steps done")) out.addProperty("result", "completed");
            else if (line.startsWith("RUN FAILED: ") && !repeated) out.addProperty("result", line);
            else if (line.startsWith("STOPPED: ") || line.startsWith("Stopped by") || line.startsWith("Stopping before"))
                out.addProperty("result", line);
            else if (line.startsWith("Time: ")) {
                number(out, "total", line, "Time: ([\\d.]+) s");
                number(out, "reviews", line, "([\\d]+) model reviews");
            } else if (line.startsWith("   waiting for Forms: ")) number(out, "waiting", line, "([\\d.]+) s");
        }
        out.add("steps", steps);
        // A check-only run has no steps to finish: it is done when its time line was written without a stop.
        if (VisionAgent.str(out, "task").endsWith("check only") && out.has("total") && VisionAgent.str(out, "result").equals("did not finish"))
            out.addProperty("result", "checked, nothing entered");
        return out;
    }

    static void number(JsonObject to, String name, String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        if (!m.find()) return;
        for (int i = 1; i <= m.groupCount(); i++)
            if (m.group(i) != null) {
                to.addProperty(name, Double.parseDouble(m.group(i)));
                return;
            }
    }

    /** Collects the output; returns the pid of the Forms client it says it opened, if any. */
    static String read(Process p) {
        String opened = null;
        try (var lines = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = lines.readLine()) != null; ) {
                if (line.startsWith("FORMS_PID ")) opened = line.substring(10).trim();
                synchronized (AgentGui.class) {
                    // A question can run over several lines; it lasts until its answer is logged.
                    if (line.startsWith("QUESTION: ")) question = line.substring(10);
                    else if (line.startsWith("ANSWER: ")) question = null;
                    else if (question != null) question += "\n" + line;
                    log.add(line);
                }
            }
        } catch (IOException e) {
            synchronized (AgentGui.class) {
                log.add("lost the agent's output: " + e.getMessage());
            }
        }
        return opened;
    }

    static JsonObject input(String line) throws IOException {
        synchronized (AgentGui.class) {
            if (!busy || run == null) throw new IllegalStateException("No run is going.");
            var to = run.getOutputStream();
            to.write((line.replaceAll("[\r\n]+", " ") + "\n").getBytes(StandardCharsets.UTF_8));
            to.flush();
        }
        return new JsonObject();
    }

    static JsonObject state(JsonObject in) throws Exception {
        JsonObject out = new JsonObject();
        boolean working;
        synchronized (AgentGui.class) {
            working = busy;
        }
        out.add("sessions", sessions(working));
        out.addProperty("model", VisionAgent.model);
        JsonObject forms = new JsonObject();
        dictionaries().forEach(forms::add);
        out.add("forms", forms);
        synchronized (AgentGui.class) {
            boolean running = busy;
            out.addProperty("running", running);
            out.addProperty("run", runNumber);
            out.addProperty("question", running ? question : null);
            int from = in.has("run") && in.get("run").getAsInt() == runNumber ? in.get("from").getAsInt() : 0;
            JsonArray lines = new JsonArray();
            log.subList(Math.min(from, log.size()), log.size()).forEach(lines::add);
            out.add("lines", lines);
            out.addProperty("from", from);
        }
        return out;
    }
}
