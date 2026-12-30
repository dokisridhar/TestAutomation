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
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Web page for the hybrid agent. The local model only reads the person's words into the value names of a form
 * dictionary (skills/ and workflows/); this program turns the values into steps in the form's order, and HybridAgent.java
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
    static JsonArray choices; // the buttons for the question, when it has them
    static JsonObject pending, page; // what the page showed for the run being started, and for the run going

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--pid" -> fixedPid = args[++i];
                case "--model" -> VisionAgent.model = args[++i];
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        settings(new JsonObject()); // puts "Use AI" in force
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
                        case "/api/messages" -> messages();
                        case "/api/feedback" -> feedback(in);
                        case "/api/pages" -> pages();
                        case "/api/page" -> savedPage(VisionAgent.str(in, "id"));
                        case "/api/shot" -> shot(VisionAgent.str(in, "file"));
                        case "/api/learn-web" -> learnWeb(in);
                        case "/api/probe" -> probe(in);
                        case "/api/function" -> setFunction(in);
                        case "/api/draft-web" -> draftWeb(in);
                        case "/api/learn" -> learn(VisionAgent.str(in, "function"), in.has("current"), VisionAgent.str(in, "session"), in);
                        case "/api/draft" -> draft(in);
                        case "/api/demo-start" -> demoStart();
                        case "/api/demo-stop" -> demoStop(in);
                        case "/api/merge" -> merge(in);
                        case "/api/inventory" -> inventory(in);
                        case "/api/versions" -> versions(VisionAgent.str(in, "form"));
                        case "/api/version" -> version(in);
                        case "/api/restore" -> restore(in);
                        case "/api/skill" -> saveSkill(in);
                        case "/api/remove-field" -> removeField(in);
                        case "/api/picture" -> picture(in);
                        case "/api/pictures" -> pictures(in);
                        case "/api/skill-read" -> readSkill(VisionAgent.str(in, "form"));
                        case "/api/skill-update" -> updateSkill(in);
                        case "/api/skill-review" -> reviewSkill(in);
                        case "/api/approval" -> setApproval(in);
                        case "/api/run" -> start(in);
                        case "/api/last-flow" -> Flow.last(in);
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

    /** One dictionary per skill or workflow; Store says where each is. */
    static Map<String, JsonObject> dictionaries() throws IOException {
        Map<String, JsonObject> all = files();
        link(all);
        inherit(all);
        return all;
    }

    /** Each file as it is written: a workflow still names the workflows it links to. */
    static Map<String, JsonObject> files() throws IOException {
        Map<String, JsonObject> raw = new TreeMap<>();
        Map<String, Boolean> workflows = new HashMap<>();
        for (String folder : Store.FOLDERS) {
            if (!Files.isDirectory(HOME.resolve(folder))) continue;
            try (var files = Files.newDirectoryStream(HOME.resolve(folder), "*.json")) {
                for (Path f : files) {
                    String id = f.getFileName().toString().replaceFirst("\\.json$", "");
                    raw.put(id, JsonParser.parseString(Files.readString(f)).getAsJsonObject());
                    workflows.put(id, folder.equals("workflows"));
                }
            }
        }
        Map<String, JsonObject> all = new TreeMap<>();
        raw.forEach((id, file) -> all.put(id, Ids.read(file, id, workflows.get(id), workflows)));
        return all;
    }

    /** Which ids are workflows, for writing references in their own namespace. */
    static Map<String, Boolean> kinds() throws IOException {
        Map<String, Boolean> all = new HashMap<>();
        files().forEach((id, form) -> all.put(id, form.has("parts")));
        return all;
    }

    /** Writes a definition as JSON-LD, with its namespaced "@id" and references. */
    static void write(Path file, String id, JsonObject form) throws IOException {
        Versions.keep(id, "before a change");
        Files.writeString(file, pretty(Ids.write(form, id, kinds())));
    }

    /** Puts the steps of a linked workflow in place of the step that names it, so that a run sees only skills. */
    static void link(Map<String, JsonObject> all) {
        Map<String, JsonArray> flat = new HashMap<>();
        all.forEach((id, form) -> {
            if (!form.has("parts")) return;
            try {
                flat.put(id, flatten(form.getAsJsonArray("parts"), all, new HashSet<>(Set.of(id))));
            } catch (IllegalArgumentException e) { // one broken link must not hide every skill
                form.addProperty("problem", e.getMessage());
                flat.put(id, new JsonArray());
            }
        });
        flat.forEach((id, parts) -> all.get(id).add("parts", parts));
    }

    /**
     * The steps of a workflow with every linked workflow expanded. In a file, "2.number" is what step 2 gives; when
     * step 2 is a workflow, "2.3.number" is what its step 3 gives, and "to": "1.header.x" fills a field of its step 1.
     * "inside" holds the workflows being expanded, so that one cannot contain itself.
     */
    static JsonArray flatten(JsonArray parts, Map<String, JsonObject> all, Set<String> inside) {
        JsonArray out = new JsonArray();
        List<int[]> spans = new ArrayList<>(); // per step: how many came before it, how many it has, 1 if a workflow
        for (int i = 0; i < parts.size(); i++) {
            JsonObject part = parts.get(i).getAsJsonObject().deepCopy();
            String id = VisionAgent.str(part, "skill"), where = "Step " + (i + 1) + ": ";
            JsonObject skill = all.get(id);
            boolean flow = skill != null && skill.has("parts");
            int offset = out.size();
            JsonArray own = new JsonArray();
            if (flow) {
                if (!inside.add(id)) throw new IllegalArgumentException(where + "the workflow " + id + " would contain itself.");
                for (JsonElement e : flatten(skill.getAsJsonArray("parts"), all, inside)) {
                    JsonObject copy = e.getAsJsonObject().deepCopy();
                    for (JsonObject pass : passes(copy)) {
                        String[] from = VisionAgent.str(pass, "from").split("\\.", 2);
                        pass.addProperty("from", (offset + Integer.parseInt(from[0])) + "." + from[1]);
                    }
                    own.add(copy);
                }
                inside.remove(id);
                if (own.isEmpty()) throw new IllegalArgumentException(where + "the workflow " + id + " has no steps.");
                JsonObject last = own.get(own.size() - 1).getAsJsonObject();
                for (String key : new String[] {"end", "wait"}) if (part.has(key)) last.add(key, part.get(key));
            }
            for (JsonObject pass : passes(part)) {
                String from = source(VisionAgent.str(pass, "from"), spans, where);
                pass.addProperty("from", from);
                if (!flow) continue;
                String[] to = VisionAgent.str(pass, "to").split("\\.", 2);
                int n = to.length == 2 && to[0].matches("\\d{1,3}") ? Integer.parseInt(to[0]) : 0;
                if (n < 1 || n > own.size()) throw new IllegalArgumentException(where + id + " is a workflow, so \"to\" names its step, as 1.header.name.");
                JsonObject target = own.get(n - 1).getAsJsonObject(), mapping = new JsonObject();
                mapping.addProperty("from", from);
                mapping.addProperty("to", to[1]);
                JsonArray kept = new JsonArray(); // what this flow passes wins over what the linked one passes
                passes(target).stream().filter(p -> !VisionAgent.str(p, "to").equals(to[1])).forEach(kept::add);
                kept.add(mapping);
                target.add("pass", kept);
            }
            if (flow) out.addAll(own);
            else out.add(part);
            spans.add(new int[] {offset, out.size() - offset, flow ? 1 : 0});
        }
        return out;
    }

    /** A "from" as a file writes it, numbered by the expanded steps. */
    static String source(String from, List<int[]> spans, String where) {
        String[] at = from.split("\\.", 2);
        int n = at.length == 2 && at[0].matches("\\d{1,3}") ? Integer.parseInt(at[0]) : 0;
        if (n < 1 || n > spans.size()) throw new IllegalArgumentException(where + "no earlier step gives \"" + from + "\".");
        int[] span = spans.get(n - 1);
        if (span[2] == 0) return (span[0] + 1) + "." + at[1];
        String[] inner = at[1].split("\\.", 2);
        int m = inner.length == 2 && inner[0].matches("\\d{1,3}") ? Integer.parseInt(inner[0]) : 0;
        if (m < 1 || m > span[1]) throw new IllegalArgumentException(where + "step " + n + " is a workflow, so name its step, as " + n + ".1.number.");
        return (span[0] + m) + "." + inner[1];
    }

    /** A combined skill runs other skills in order; its fields are theirs. It may approve when each of them may. */
    static void inherit(Map<String, JsonObject> all) {
        for (JsonObject whole : all.values()) if (whole.has("parts")) {
            whole.add("header", new JsonObject());
            whole.add("line", new JsonObject());
            JsonArray parts = whole.getAsJsonArray("parts");
            boolean allowed = !whole.has("problem"), forms = false, lastForms = false;
            for (int i = 0; i < parts.size(); i++) {
                JsonObject part = parts.get(i).getAsJsonObject(), skill = all.get(VisionAgent.str(part, "skill"));
                if (skill == null) { allowed = false; continue; }
                lastForms = !app(skill).equals("web");
                forms |= lastForms;
                if (lastForms && (i == parts.size() - 1 || end(part).equals("approve")) && !VisionAgent.str(skill, "approve").equals("true"))
                    allowed = false;
            }
            whole.addProperty("approve", allowed && lastForms);
            if (!forms) whole.addProperty("app", "web");
        }
    }

    /** How a Forms step of a workflow finishes its record before the next one starts. */
    static String end(JsonObject part) {
        return VisionAgent.str(part, "end").equals("save") ? "save" : "approve";
    }

    /** The mappings of a workflow step: each {"from": "1.number", "to": "header.requisition"}. */
    static List<JsonObject> passes(JsonObject part) {
        List<JsonObject> all = new ArrayList<>();
        if (part.has("pass")) part.getAsJsonArray("pass").forEach(p -> all.add(p.getAsJsonObject()));
        return all;
    }

    static String title(JsonObject skill, String field) {
        String[] at = field.split("\\.", 2);
        if (at.length < 2 || !skill.has(at[0]) || !skill.getAsJsonObject(at[0]).has(at[1])) return field;
        return VisionAgent.str(skill.getAsJsonObject(at[0]).getAsJsonObject(at[1]), "title");
    }

    /** Puts a value into "header.x", or into "line.x" of the first line. */
    static void put(JsonObject values, String field, String value) {
        String[] at = field.split("\\.", 2);
        if (at.length < 2) return;
        (at[0].equals("line") ? values.getAsJsonArray("lines").get(0).getAsJsonObject() : values.getAsJsonObject("header"))
                .addProperty(at[1], value);
    }

    /** A skill as its file has it, for writing back. */
    static JsonObject ownFile(String id) throws IOException {
        dictionary(id); // only an existing skill
        return files().get(id);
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
            if (save.has("useAi")) s.addProperty("useAi", VisionAgent.str(save, "useAi"));
            Files.createDirectories(SETTINGS.getParent());
            Files.writeString(SETTINGS, pretty(s));
        }
        VisionAgent.useAi = !VisionAgent.str(s, "useAi").equals("false");
        ConfigManager config = ConfigManager.getInstance();
        Map<String, String> fallback = Map.of("url", config.get("app.base.url", "https://ebsdemo.cloudteamlab.com"),
                "username", config.get("app.username", ""), "responsibility", "", "menu", "");
        JsonObject out = new JsonObject();
        // A responsibility or menu path that was cleared stays cleared; the address and user name fall back.
        fallback.forEach((key, value) -> out.addProperty(key,
                (key.equals("url") || key.equals("username") ? VisionAgent.str(s, key).isEmpty() : !s.has(key)) ? value : VisionAgent.str(s, key)));
        out.addProperty("useAi", VisionAgent.useAi);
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

    static void writeSamples(Path file, JsonArray all) throws IOException {
        Files.writeString(file, new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(all) + "\n");
    }

    /** Changes a sample's name where it stands. Another sample's name is refused, so that none is lost. */
    static void rename(JsonArray all, JsonObject names, Path file) throws IOException {
        String from = VisionAgent.str(names, "from").trim(), to = VisionAgent.str(names, "to").trim();
        if (to.isEmpty()) throw new IllegalArgumentException("The sample needs a name.");
        JsonObject found = null;
        for (JsonElement e : all) {
            String name = VisionAgent.str(e.getAsJsonObject(), "name");
            if (name.equalsIgnoreCase(from)) found = e.getAsJsonObject();
            else if (name.equalsIgnoreCase(to)) throw new IllegalArgumentException("There is already a sample named " + name + ".");
        }
        if (found == null) throw new IllegalArgumentException("There is no sample named " + from + ".");
        found.addProperty("name", to);
        writeSamples(file, all);
    }

    /** {} lists them; {"save": {name, text, values}} adds or replaces one by name; {"remove": name} deletes one. */
    static synchronized JsonObject samples(JsonObject in) throws Exception {
        Path file = HOME.resolve("samples.json");
        JsonArray all = Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonArray() : new JsonArray();
        JsonObject save = in.has("save") ? in.getAsJsonObject("save") : null;
        if (in.has("rename")) rename(all, in.getAsJsonObject("rename"), file);
        String name = (save != null ? VisionAgent.str(save, "name") : VisionAgent.str(in, "remove")).trim();
        if (save != null && name.isEmpty()) throw new IllegalArgumentException("The sample needs a name.");
        if (!name.isEmpty()) {
            JsonArray next = new JsonArray();
            int at = -1;
            for (JsonElement s : all) {
                if (!VisionAgent.str(s.getAsJsonObject(), "name").equalsIgnoreCase(name)) next.add(s);
                else at = next.size();
            }
            if (save != null) {
                JsonObject sample = new JsonObject();
                sample.addProperty("name", name);
                sample.addProperty("text", VisionAgent.str(save, "text").trim());
                override(save, sample);
                if (save.has("values") && save.get("values").isJsonObject()) {
                    String of = VisionAgent.str(save, "form");
                    sample.addProperty("form", Ids.qualify(of, dictionary(of).has("parts")));
                    sample.add("values", clean(dictionary(VisionAgent.str(save, "form")), save.getAsJsonObject("values")));
                }
                next.add(sample);
                // A replaced sample keeps its place.
                if (at >= 0) {
                    for (int i = next.size() - 1; i > at; i--) next.set(i, next.get(i - 1));
                    next.set(at, sample);
                }
            }
            all = next;
            writeSamples(file, all);
        }
        all.forEach(s -> {
            JsonObject sample = s.getAsJsonObject();
            if (sample.has("form")) sample.addProperty("form", Ids.local(VisionAgent.str(sample, "form")));
        });
        JsonObject out = new JsonObject();
        out.add("samples", all);
        return out;
    }

    // ---- words to values ----

    /** The model picks the skill whose task the request is, or none, and reads the values with that skill's names. */
    static JsonObject understand(String text) throws Exception {
        if (text.isBlank()) throw new IllegalArgumentException("Type what you want to do first.");
        if (!VisionAgent.useAi) throw new IllegalStateException("AI is turned off. Use Fill in by hand, or tick Use AI.");
        Map<String, JsonObject> forms = dictionaries();
        StringBuilder tasks = new StringBuilder();
        forms.forEach((id, form) -> {
            String name = Ids.qualify(id, form.has("parts"));
            tasks.append("\nTask \"").append(name).append("\": ").append(VisionAgent.str(form, "about")).append(". Value names:\n");
            for (String block : new String[] {"header", "line"})
                form.getAsJsonObject(block).asMap().forEach((key, f) -> tasks.append(block).append('.').append(key)
                        .append(" - ").append(VisionAgent.str(f.getAsJsonObject(), "title"))
                        .append(", also called ").append(f.getAsJsonObject().get("aliases"))
                        .append(onPage(f.getAsJsonObject()) ? PAGE_FORMAT : "")
                        .append(onButton(f.getAsJsonObject()) ? BUTTON_FORMAT : "").append('\n'));
        });
        long since = System.currentTimeMillis();
        JsonObject r = VisionAgent.json(VisionAgent.chat(
                "You read a request, decide which one of the known tasks it is, and pick out its values.\nKnown tasks:" + tasks
                        + "A task fits only when it does the same thing to the same kind of record: a purchase order is not a requisition. "
                        + "When none fits, answer \"none\"; never pick the nearest one. "
                        + "A name starting workflow: is a chain of documents and one starting skill: is a single one. "
                        + "When the request asks for a chain of documents, pick the workflow that covers the whole chain.\n"
                        + "Today is " + LocalDate.now() + ". " + DATE_FORMAT + " Write numbers as digits.\n"
                        + "Copy values exactly as the person wrote them. Never invent, guess or complete a value: leave it out instead.",
                "Request:\n" + text + "\nReply with ONLY JSON {\"task\":\"a known task name or none\","
                        + "\"function\":\"the Oracle Forms function that does this request, for example Purchase Orders\","
                        + "\"header\":{},\"lines\":[{}],\"expect\":[{\"field\":\"screen label\",\"value\":\"text\",\"where\":\"header, line or empty\",\"line\":\"line number or empty\"}],"
                        + "\"other\":[\"each detail of the request that no value name covers\"],\"approve\":false,"
                        + "\"unclear\":[{\"name\":\"value name\",\"line\":\"line number or empty\",\"said\":\"the words used\",\"options\":[\"what could be meant\"]}]} "
                        + "using only that task's value names, without the header. and line. prefixes. "
                        + "\"expect\" holds what the request says a field of the record must show afterwards, to be checked and not typed, "
                        + "for example the order is in Entered status: {\"field\":\"Status\",\"value\":\"Entered\",\"where\":\"header\",\"line\":\"\"}. "
                        + "\"where\" is header when the request speaks of the order or document as a whole, line when it speaks of a line, "
                        + "and empty when it does not say: never guess it. \"expect\" is empty when the request asks for no check. "
                        + "\"other\" is empty when all is covered. " + APPROVE_FORMAT
                        + "\"unclear\" holds only a value the request speaks of without saying exactly what it is, such as \"a few\" or "
                        + "\"the usual warehouse\"; leave that value out of header and lines. A value the request does not mention "
                        + "is not unclear. \"unclear\" is empty when everything mentioned is exact.", null, true));
        double seconds = Math.round((System.currentTimeMillis() - since) / 100.0) / 10.0;
        String id = Ids.local(VisionAgent.str(r, "task"));
        JsonObject out;
        if (forms.containsKey(id)) {
            JsonObject form = forms.get(id);
            if (form.has("parts")) {
                r = partValues(text, form);
                seconds = Math.round((System.currentTimeMillis() - since) / 100.0) / 10.0;
            }
            out = clean(form, r);
            if (out.has("expect")) out.add("expect", located(checkFields(id), r));
            out.addProperty("form", id);
            out.addProperty("app", app(forms.get(id)));
            if (!app(form).equals("web") && VisionAgent.str(r, "approve").equals("true")) out.addProperty("approve", true);
            if (!form.has("parts") && r.has("unclear") && r.get("unclear").isJsonArray()) out.add("unclear", r.get("unclear"));
            // Details with no field in the skill would otherwise vanish without a word.
            if (r.has("other") && r.get("other").isJsonArray()) out.add("other", r.get("other"));
            // Checks are read back from one Forms record only; elsewhere they are named as not done.
            if ((form.has("parts") || app(form).equals("web")) && !expected(r).isEmpty()) {
                JsonArray other = out.has("other") ? out.getAsJsonArray("other") : new JsonArray();
                expected(r).forEach(c -> other.add(VisionAgent.str(c.getAsJsonObject(), "field") + " = " + VisionAgent.str(c.getAsJsonObject(), "value")));
                out.add("other", other);
                out.remove("expect");
            }
        } else {
            out = new JsonObject();
            out.addProperty("noSkill", true);
            out.addProperty("function", VisionAgent.str(r, "function").replaceAll("(?i)^none$", ""));
        }
        out.addProperty("seconds", seconds);
        return out;
    }

    /** The values of a combined skill, step by step; a field filled from an earlier step is not asked for. */
    static JsonObject partValues(String text, JsonObject form) throws Exception {
        StringBuilder names = new StringBuilder();
        JsonArray parts = form.getAsJsonArray("parts");
        // The reply is held to each step's own names, one step per property, so that no step's shape is left to the model.
        List<Object> steps = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            Map<String, JsonObject> shape = Map.of("header", new JsonObject(), "line", new JsonObject());
            JsonObject part = parts.get(i).getAsJsonObject(), skill = dictionary(VisionAgent.str(part, "skill"));
            names.append("\nStep ").append(i + 1).append(" (").append(Ids.qualify(VisionAgent.str(part, "skill"), false)).append("): ").append(VisionAgent.str(skill, "about")).append(". Value names:\n");
            for (String block : new String[] {"header", "line"})
                for (var f : skill.getAsJsonObject(block).entrySet())
                    if (passes(part).stream().noneMatch(p -> VisionAgent.str(p, "to").equals(block + "." + f.getKey()))) {
                        names.append(block).append('.').append(f.getKey()).append(" - ").append(VisionAgent.str(f.getValue().getAsJsonObject(), "title"))
                                .append(", also called ").append(f.getValue().getAsJsonObject().get("aliases")).append('\n');
                        shape.get(block).add(f.getKey(), Schema.text());
                    }
            steps.add("step" + (i + 1));
            steps.add(Schema.object("header", Schema.object(shape.get("header"), shape.get("header").keySet()),
                    "lines", Schema.list(Schema.object(shape.get("line"), shape.get("line").keySet()))));
        }
        steps.add("other");
        steps.add(Schema.list(Schema.text()));
        steps.add("approve");
        steps.add(Schema.bool());
        JsonObject reply = VisionAgent.json(VisionAgent.chat(
                "You read a request that is carried out in " + parts.size() + " steps and pick out the values of each step.\n" + names
                        + "Today is " + LocalDate.now() + ". " + DATE_FORMAT + " Write numbers as digits.\n"
                        + "Copy values exactly as the person wrote them. Never invent, guess or complete a value: leave it out instead. "
                        + "A value the request gives once, such as the item or the supplier, belongs to every step that has a name for it. "
                        + "A value the request does not give is an empty string. " + APPROVE_FORMAT,
                "Request:\n" + text + "\nReply with ONLY JSON {\"step1\":{\"header\":{},\"lines\":[{}]},"
                        + "\"other\":[\"each detail of the request that no value name covers\"],\"approve\":false} with step1, step2 and so on for the steps in order, "
                        + "using only that step's value names, without the header. and line. prefixes.", null, Schema.object(steps.toArray())));
        JsonObject out = new JsonObject();
        JsonArray values = new JsonArray();
        for (int i = 0; i < parts.size(); i++) values.add(reply.has("step" + (i + 1)) ? reply.get("step" + (i + 1)) : new JsonObject());
        out.add("parts", values);
        for (String key : new String[] {"other", "approve"}) if (reply.has(key)) out.add(key, reply.get(key));
        return out;
    }

    /** Only names the dictionary has, as trimmed text; always a header and at least one line. */
    static JsonObject clean(JsonObject form, JsonObject in) throws IOException {
        JsonObject out = new JsonObject();
        if (form.has("parts")) {
            JsonArray parts = form.getAsJsonArray("parts"), values = new JsonArray();
            for (int i = 0; i < parts.size(); i++) {
                JsonElement given = in.has("parts") && in.get("parts").isJsonArray() && i < in.getAsJsonArray("parts").size()
                        ? in.getAsJsonArray("parts").get(i) : null;
                values.add(clean(dictionary(VisionAgent.str(parts.get(i).getAsJsonObject(), "skill")),
                        given != null && given.isJsonObject() ? given.getAsJsonObject() : new JsonObject()));
            }
            out.add("parts", values);
            return out;
        }
        // A model can answer with the names side by side, without header and lines; each block takes its own names.
        if (!in.has("header") && !in.has("lines")) {
            JsonObject flat = in;
            in = new JsonObject();
            in.add("header", flat);
            JsonArray one = new JsonArray();
            JsonObject line = flat.deepCopy();
            line.keySet().removeIf(key -> key.startsWith("+")); // an added field is typed once
            one.add(line);
            in.add("lines", one);
            if (flat.has("expect")) in.add("expect", flat.get("expect"));
        }
        out.add("header", keep(form.getAsJsonObject("header"), in.get("header")));
        JsonArray lines = new JsonArray();
        if (in.has("lines") && in.get("lines").isJsonArray())
            for (JsonElement l : in.getAsJsonArray("lines")) lines.add(keep(form.getAsJsonObject("line"), l));
        if (lines.isEmpty()) lines.add(keep(form.getAsJsonObject("line"), null));
        out.add("lines", lines);
        if (!app(form).equals("web") && !expected(in).isEmpty()) out.add("expect", expected(in));
        return out;
    }

    /** The results to check after saving, each {"field", "value", "tab", "line"}; an empty row is left out. */
    static JsonArray expected(JsonObject in) {
        JsonArray out = new JsonArray();
        if (!in.has("expect") || !in.get("expect").isJsonArray()) return out;
        for (JsonElement e : in.getAsJsonArray("expect")) {
            if (!e.isJsonObject()) continue;
            JsonObject given = e.getAsJsonObject(), check = new JsonObject();
            for (String key : new String[] {"field", "value", "tab", "line"})
                if (given.has(key)) check.addProperty(key, VisionAgent.str(given, key).trim());
            if (!VisionAgent.str(check, "field").isEmpty() || !VisionAgent.str(check, "value").isEmpty()) out.add(check);
        }
        return out;
    }

    /**
     * The fields a check can read, from what was read off the open form: each {"field", "tab", "of": header or line}.
     * A label read both with and without its tab is one field.
     */
    static JsonArray checkFields(String id) throws IOException {
        JsonObject form = dictionary(id);
        String function = VisionAgent.str(form, "function").replaceFirst("^.*>", "").trim(), window = VisionAgent.str(form, "window");
        String own = window.isEmpty() ? function : window;
        List<JsonObject> read = new ArrayList<>();
        keepDetails(id, new JsonArray()).forEach(e -> {
            JsonObject i = e.getAsJsonObject();
            if (VisionAgent.str(i, "kind").matches("FIELD|LIST") && !VisionAgent.str(i, "label").isBlank()
                    && !VisionAgent.str(i, "window").startsWith("Navigator")) read.add(i);
        });
        // Another window's field of the same name is not this record's.
        if (read.stream().anyMatch(i -> VisionAgent.str(i, "window").equalsIgnoreCase(own)))
            read.removeIf(i -> !VisionAgent.str(i, "window").equalsIgnoreCase(own));
        Set<String> tabbed = new HashSet<>(), lineTabs = new HashSet<>(), lineLabels = new HashSet<>(), seen = new HashSet<>();
        read.forEach(i -> {
            if (!VisionAgent.str(i, "tab").isEmpty()) tabbed.add(VisionAgent.str(i, "label").toLowerCase());
        });
        form.getAsJsonObject("line").asMap().values().forEach(f -> {
            String tab = VisionAgent.str(f.getAsJsonObject(), "tab");
            if (!tab.isEmpty()) lineTabs.add(tab.split(">")[0].trim().toLowerCase());
            lineLabels.add(VisionAgent.str(f.getAsJsonObject(), "label").toLowerCase());
        });
        JsonArray out = new JsonArray();
        for (JsonObject i : read) {
            String label = VisionAgent.str(i, "label"), tab = VisionAgent.str(i, "tab"), low = label.toLowerCase();
            if (tab.isEmpty() && tabbed.contains(low) || !seen.add(low + "|" + tab)) continue;
            boolean line = lineTabs.contains(tab.split(">")[0].trim().toLowerCase()) || tab.isEmpty() && lineLabels.contains(low);
            out.add(step("field", label, "tab", tab, "of", line ? "line" : "header"));
        }
        return out;
    }

    static List<JsonObject> named(JsonArray fields, String label) {
        return fields.asList().stream().map(JsonElement::getAsJsonObject)
                .filter(f -> VisionAgent.str(f, "field").equalsIgnoreCase(label)).toList();
    }

    /** The model's checks with the tab and line filled in where the words leave one field only. */
    static JsonArray located(JsonArray fields, JsonObject read) {
        JsonArray out = expected(read);
        for (JsonElement e : read.getAsJsonArray("expect")) {
            if (!e.isJsonObject()) continue;
            String label = VisionAgent.str(e.getAsJsonObject(), "field").trim(), where = VisionAgent.str(e.getAsJsonObject(), "where");
            List<JsonObject> found = named(fields, label).stream().filter(f -> where.isEmpty() || VisionAgent.str(f, "of").equals(where)).toList();
            for (JsonElement c : out) {
                JsonObject check = c.getAsJsonObject();
                if (!VisionAgent.str(check, "field").equalsIgnoreCase(label)) continue;
                if (!VisionAgent.str(check, "value").equals(VisionAgent.str(e.getAsJsonObject(), "value").trim())) continue;
                check.remove("tab"); // only the program says which tab
                if (found.size() != 1) continue;
                check.addProperty("field", VisionAgent.str(found.get(0), "field"));
                check.addProperty("tab", VisionAgent.str(found.get(0), "tab"));
                if (!VisionAgent.str(found.get(0), "of").equals("line")) check.remove("line");
                else if (VisionAgent.str(check, "line").isEmpty() && read.has("lines") && read.getAsJsonArray("lines").size() < 2)
                    check.addProperty("line", "1");
            }
        }
        return out;
    }

    /** The step that does one check, or null after naming what is still to be chosen. */
    static JsonObject checkStep(JsonObject check, JsonArray fields, String headerTab, int lines, JsonArray problems) {
        String label = VisionAgent.str(check, "field"), value = VisionAgent.str(check, "value");
        if (label.isEmpty() || value.isEmpty()) {
            problems.add(label.isEmpty() ? "Pick the field to check for " + value : "Say what " + label + " must show");
            return null;
        }
        // No form data: the field is as typed, on the header's tab unless a line is named.
        String tab = headerTab, line = VisionAgent.str(check, "line");
        if (!fields.isEmpty()) {
            List<JsonObject> found = named(fields, label);
            if (found.isEmpty()) {
                problems.add("Pick the field to check: the form data has no " + label);
                return null;
            }
            JsonObject chosen = found.size() == 1 ? found.get(0) : found.stream()
                    .filter(f -> check.has("tab") && VisionAgent.str(f, "tab").equals(VisionAgent.str(check, "tab"))).findFirst().orElse(null);
            if (chosen == null) {
                problems.add("Which " + label + ": " + String.join(" or ", found.stream()
                        .map(f -> VisionAgent.str(f, "of") + " (" + (VisionAgent.str(f, "tab").isEmpty() ? "no tab" : VisionAgent.str(f, "tab")) + ")").toList()) + "?");
                return null;
            }
            label = VisionAgent.str(chosen, "field");
            tab = VisionAgent.str(chosen, "tab");
            if (!VisionAgent.str(chosen, "of").equals("line")) line = "";
            else if (line.isEmpty() && lines == 1) line = "1";
            if (VisionAgent.str(chosen, "of").equals("line") && !(line.matches("[1-9]\\d{0,2}") && Integer.parseInt(line) <= lines)) {
                problems.add("Give the line number (1 to " + lines + ") for the check of " + label);
                return null;
            }
        } else if (!line.isEmpty()) {
            if (!line.matches("[1-9]\\d{0,2}")) {
                problems.add("The line number for the check of " + label + " is not a number");
                return null;
            }
            tab = "";
        }
        JsonObject s = step("op", "expect", "field", label, "value", value, "tab", tab);
        if (!line.isEmpty()) s.addProperty("line", Integer.parseInt(line));
        return s;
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
        // Procedures written in web.md run before the skill's own steps.
        JsonArray all = new JsonArray();
        Procedures.before(shared("web.md"), true, VisionAgent.str(form, "responsibility"), VisionAgent.str(form, "menu"),
                form.getAsJsonArray("needs")).forEach(all::add);
        all.addAll(steps);
        out.add("steps", all);
        if (form.has("outputs")) out.add("outputs", form.get("outputs"));
        return out;
    }

    static String shared(String file) {
        try {
            return Files.readString(HOME.resolve("shared/" + file));
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * The Navigator levels to follow for a Forms skill: its Function when written as "A > B", else its Menu when that
     * ends in the Function's own name. Otherwise empty, and the function is found by name.
     */
    static String navigatorPath(JsonObject form) {
        String function = VisionAgent.str(form, "function"), menu = VisionAgent.str(form, "menu");
        if (function.contains(">")) return function;
        return menu.contains(">") && menu.replaceFirst("^.*>", "").trim().equalsIgnoreCase(function.trim()) ? menu : "";
    }

    /** Approval is chosen when running, so it is not a value and not something the skill lacks. */
    static final String APPROVE_FORMAT = "\"approve\" is true only when the request asks for the record to be approved "
            + "or submitted for approval; that is never listed in \"other\". ";

    static final String DATE_FORMAT = "Write dates as DD-MON-YYYY, for example 05-JAN-2027. A date the person gives "
            + "relative to today is not worked out: write today, today+N or today-N, where N counts days, or with w, m or y "
            + "after it weeks, months or years, for example today+7 or today+1m.";

    static final Pattern RELATIVE_DATE = Pattern.compile("(?i)(today|tomorrow|yesterday)(?:\\s*([+-])\\s*(\\d{1,4})\\s*([dwmy])?)?");

    /** The date meant by today, tomorrow, yesterday or today+7 (also 2w, 1m, 1y) as DD-MON-YYYY; other text as it is. */
    static String date(String value, LocalDate today) {
        Matcher m = RELATIVE_DATE.matcher(value.strip());
        if (!m.matches()) return value;
        LocalDate day = today.plusDays(m.group(1).equalsIgnoreCase("tomorrow") ? 1 : m.group(1).equalsIgnoreCase("yesterday") ? -1 : 0);
        if (m.group(2) != null) {
            long n = Long.parseLong(m.group(3)) * (m.group(2).equals("-") ? -1 : 1);
            day = switch (m.group(4) == null ? "d" : m.group(4).toLowerCase()) {
                case "w" -> day.plusWeeks(n);
                case "m" -> day.plusMonths(n);
                case "y" -> day.plusYears(n);
                default -> day.plusDays(n);
            };
        }
        return day.format(DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH)).toUpperCase(Locale.ENGLISH);
    }

    /**
     * Turns relative dates into real ones, so a saved request works on any day. A lone word such as "today" may be
     * ordinary text, so it counts only in a date field, an added field or a check; "today+7" counts anywhere.
     */
    static void dated(JsonObject form, JsonObject values) {
        LocalDate today = LocalDate.now();
        List<Map.Entry<String, JsonObject>> blocks = new ArrayList<>();
        blocks.add(Map.entry("header", values.getAsJsonObject("header")));
        values.getAsJsonArray("lines").forEach(l -> blocks.add(Map.entry("line", l.getAsJsonObject())));
        for (var block : blocks)
            for (String key : List.copyOf(block.getValue().keySet())) {
                String value = VisionAgent.str(block.getValue(), key);
                JsonObject field = form.getAsJsonObject(block.getKey()).getAsJsonObject(key);
                if (key.startsWith("+") || field != null && VisionAgent.str(field, "type").equals("date") || value.matches(".*[+-].*"))
                    block.getValue().addProperty(key, date(value, today));
            }
        if (values.has("expect")) for (JsonElement e : values.getAsJsonArray("expect")) {
            JsonObject check = e.getAsJsonObject();
            if (check.has("value")) check.addProperty("value", date(VisionAgent.str(check, "value"), today));
        }
    }

    static JsonObject plan(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form");
        JsonObject form = dictionary(id), values = clean(form, in.getAsJsonObject("values"));
        String mode = VisionAgent.str(in, "mode");
        if (form.has("parts")) return chainPlan(id, form, values, mode);
        dated(form, values);
        if (app(form).equals("web")) return webPlan(id, form, values);
        if (form.getAsJsonObject("header").asMap().values().stream().anyMatch(v -> onPage(v.getAsJsonObject())))
            return openRecordPlan(id, form, values, in);
        JsonArray steps = new JsonArray(), problems = new JsonArray();
        List<String> goal = new ArrayList<>();
        String function = VisionAgent.str(form, "function").replaceFirst("^.*>", "").trim(), window = VisionAgent.str(form, "window");
        // The skill's responsibility, else the request's, else the default; the agent switches to it when needed.
        JsonObject where = settings(new JsonObject());
        override(in, where);
        override(form, where);
        String responsibility = VisionAgent.str(where, "responsibility");
        if (!responsibility.isEmpty()) steps.add(step("op", "responsibility", "name", responsibility));
        Procedures.before(shared("forms.md"), false, responsibility, function, form.getAsJsonArray("needs")).forEach(steps::add);
        JsonObject opening = window.isEmpty() ? step("op", "open", "name", function) : step("op", "open", "name", function, "window", window);
        String path = navigatorPath(form);
        if (!path.isEmpty()) opening.addProperty("path", path);
        steps.add(opening);
        goal.add("Open " + function);
        extra(form, id, "before", steps);
        // A field that a step names as {name} is entered by that step, not with the others.
        JsonObject asked = form.getAsJsonObject("header").deepCopy();
        String written = String.valueOf(form.get("before")) + form.get("after");
        for (String key : List.copyOf(asked.keySet())) if (written.contains("{" + key + "}")) {
            if (asked.getAsJsonObject(key).has("required") && VisionAgent.str(values.getAsJsonObject("header"), key).isEmpty())
                problems.add(VisionAgent.str(asked.getAsJsonObject(key), "title") + " is missing");
            asked.remove(key);
        }
        fill(asked, values.getAsJsonObject("header"), 0, steps, problems, goal);
        JsonArray lines = values.getAsJsonArray("lines");
        for (int i = 0; i < lines.size(); i++)
            if (form.getAsJsonObject("line").size() > 0)
                fill(form.getAsJsonObject("line"), lines.get(i).getAsJsonObject(), i + 1, steps, problems, goal);
        pageLines(form, lines, steps, goal);
        extra(form, id, "after", steps);
        String record = VisionAgent.str(form, "record"), number = VisionAgent.str(form, "number");
        // A step marked "commit" creates the record itself (AutoCreate), so there is nothing left to save.
        boolean commits = false;
        for (JsonElement s : steps) commits |= VisionAgent.str(s.getAsJsonObject(), "commit").equals("true");
        // The record's own fields, not a line's: its number and Status are on the header's tab.
        String headerTab = form.getAsJsonObject("header").asMap().values().stream()
                .map(f -> VisionAgent.str(f.getAsJsonObject(), "tab")).filter(t -> !t.isEmpty()).findFirst().orElse("");
        String numberTab = tabOf(checkFields(id), VisionAgent.str(form, "number"), headerTab);
        if (mode.equals("save") || mode.equals("approve")) {
            JsonArray known = checkFields(id);
            if (!commits) steps.add(step("op", "save", "numberTab", numberTab));
            steps.add(step("op", "read", "field", number, "as", "number", "title", capital(record) + " number",
                    "tab", numberTab));
            if (form.has("outputs")) for (JsonElement e : form.getAsJsonArray("outputs")) {
                JsonObject output = e.getAsJsonObject();
                steps.add(step("op", "read", "field", VisionAgent.str(output, "field"), "as", VisionAgent.str(output, "name"),
                        "title", VisionAgent.str(output, "title"), "optional", "true",
                        "tab", tabOf(known, VisionAgent.str(output, "field"), headerTab)));
            }
            goal.add(commits ? "create the " + record : "save");
            buttonSteps(form, values.getAsJsonObject("header"), steps, goal);
        }
        if (mode.equals("approve")) {
            steps.add(step("op", "approve", "numberTab", numberTab));
            goal.add("approve");
        }
        if (!expected(values).isEmpty()) {
            JsonArray fields = checkFields(id);
            for (JsonElement e : expected(values)) {
                JsonObject check = checkStep(e.getAsJsonObject(), fields, headerTab, lines.size(), problems);
                if (check == null || !mode.equals("save") && !mode.equals("approve")) continue;
                steps.add(check);
                goal.add("check " + VisionAgent.str(check, "field") + " is " + VisionAgent.str(check, "value"));
            }
        }
        JsonObject out = new JsonObject();
        override(form, out); // a skill may name the responsibility and menu that open its form
        out.add("steps", steps);
        out.add("vars", values.getAsJsonObject("header")); // later steps may use {supplier} and the like
        out.add("problems", problems);
        out.addProperty("goal", String.join("; ", goal));
        out.addProperty("skill", id);
        if (form.has("pictures")) out.add("pictures", form.get("pictures"));
        out.addProperty("record", record);
        out.addProperty("number", number);
        out.addProperty("numberTab", numberTab);
        return out;
    }

    static final String PAGE_FORMAT = ". It says what to do on a web page: write it as a list separated by commas, "
            + "such as CM54321 (tick that row), CM13139 x2 (with quantity 2), -CM41020 (untick), Label=value (fill a box), "
            + "click Next (press a button), or the word defaults";

    /** A field that is not typed into Forms: its button opens a web page, and its value says what to do there. */
    static boolean onPage(JsonObject field) {
        return VisionAgent.str(field, "type").equals("page");
    }

    /** A field that is not typed: its button is pressed once the record is saved, when the request asks for it. */
    static boolean onButton(JsonObject field) {
        return VisionAgent.str(field, "type").equals("button");
    }

    static final String BUTTON_FORMAT = ". Give yes only when the request asks for this to be done; otherwise leave it empty";

    /** The buttons the request asks for, in the form data's order. "done" is what Forms shows once one has worked. */
    static void buttonSteps(JsonObject form, JsonObject header, JsonArray steps, List<String> goal) {
        for (var entry : form.getAsJsonObject("header").entrySet()) {
            JsonObject field = entry.getValue().getAsJsonObject();
            String asked = VisionAgent.str(header, entry.getKey()).strip();
            if (!onButton(field) || asked.isEmpty() || asked.matches("(?i)no|false|0")) continue;
            steps.add(step("op", "button", "button", VisionAgent.str(field, "label"), "done", VisionAgent.str(field, "done")));
            goal.add(VisionAgent.str(field, "title"));
        }
    }

    /**
     * The step that opens a field's web page. The field names the button ("label") and may name the finishing button
     * ("then", for example click Finish) and a link that unfolds the page ("expand"). The cursor is put in
     * "cursor" first, or else in the item given: a line's first typed field.
     */
    static JsonObject pageStep(JsonObject field, JsonObject item, String value) {
        String cursor = VisionAgent.str(field, "cursor"), tab = VisionAgent.str(field, "cursorTab");
        if (cursor.isEmpty() && item != null) {
            cursor = VisionAgent.str(item, "label");
            tab = VisionAgent.str(item, "tab");
        }
        return step("op", "webpage", "button", VisionAgent.str(field, "label"),
                "then", VisionAgent.str(field, "then"),
                "expand", VisionAgent.str(field, "expand"),
                "field", cursor, "tab", tab, "value", value, "answer", VisionAgent.str(field, "answer"));
    }

    /**
     * One web page step for each line that gives a value for a page field. They follow all the lines, from the bottom
     * line up: rows a page adds go in under their line, so the rows above keep their places.
     */
    static void pageLines(JsonObject form, JsonArray lines, JsonArray steps, List<String> goal) {
        JsonObject fields = form.getAsJsonObject("line"), item = fields.asMap().values().stream()
                .map(JsonElement::getAsJsonObject).filter(f -> !onPage(f)).findFirst().orElse(null);
        for (var entry : fields.entrySet()) {
            JsonObject field = entry.getValue().getAsJsonObject();
            if (!onPage(field)) continue;
            for (int i = lines.size() - 1; i >= 0; i--) {
                String value = VisionAgent.str(lines.get(i).getAsJsonObject(), entry.getKey());
                if (value.isEmpty()) continue;
                JsonObject s = pageStep(field, item, value);
                s.addProperty("line", i + 1);
                steps.add(s);
                goal.add(VisionAgent.str(field, "label") + " on line " + (i + 1) + " with " + value);
            }
        }
    }

    /**
     * A skill whose header has a page field works on the record already open in Forms: nothing is opened, typed or
     * cleared. The field's "rowBy" names the column that finds the line, whose number is the skill's other header value.
     */
    static JsonObject openRecordPlan(String id, JsonObject form, JsonObject values, JsonObject in) throws Exception {
        JsonObject header = values.getAsJsonObject("header"), where = settings(new JsonObject());
        override(in, where);
        override(form, where);
        JsonArray steps = new JsonArray(), problems = new JsonArray();
        String responsibility = VisionAgent.str(where, "responsibility"), at = "", value = "";
        if (!responsibility.isEmpty()) steps.add(step("op", "responsibility", "name", responsibility));
        JsonObject page = null;
        for (var entry : form.getAsJsonObject("header").entrySet()) {
            JsonObject field = entry.getValue().getAsJsonObject();
            String given = VisionAgent.str(header, entry.getKey());
            if (onPage(field)) {
                page = field;
                value = given;
            } else at = given;
            if (given.isEmpty() && field.has("required")) problems.add(VisionAgent.str(field, "title") + " is missing");
        }
        JsonObject s = pageStep(page, null, value);
        s.addProperty("at", at);
        s.addProperty("rowBy", VisionAgent.str(page, "rowBy"));
        steps.add(s);
        JsonObject out = new JsonObject();
        override(form, out);
        out.add("steps", steps);
        out.add("vars", new JsonObject());
        out.add("problems", problems);
        out.addProperty("goal", VisionAgent.str(page, "label") + " for line " + at + " of the open record, with "
                + (value.isEmpty() ? "defaults" : value));
        out.addProperty("skill", id);
        out.addProperty("record", VisionAgent.str(form, "record"));
        out.addProperty("number", VisionAgent.str(form, "number"));
        out.addProperty("numberTab", "");
        return out;
    }

    /** The tab a header field is read on: the form data's, or the header's own when the form data has no such field. */
    static String tabOf(JsonArray fields, String label, String headerTab) {
        return named(fields, label).stream().filter(f -> VisionAgent.str(f, "of").equals("header"))
                .map(f -> VisionAgent.str(f, "tab")).findFirst().orElse(headerTab);
    }

    static String capital(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /**
     * What the page shows for a workflow before it runs, and what is missing: each step planned as it is on its own,
     * with a placeholder where an earlier step's result will go. Flow.java plans and runs the steps one at a time.
     */
    static JsonObject chainPlan(String id, JsonObject form, JsonObject values, String mode) throws Exception {
        JsonArray parts = form.getAsJsonArray("parts"), steps = new JsonArray(), problems = new JsonArray();
        boolean whole = mode.matches("save|approve") || app(form).equals("web");
        List<String> goal = new ArrayList<>();
        if (form.has("problem")) problems.add(VisionAgent.str(form, "problem"));
        // Every step is listed, also those this mode does not reach; only the ones that run can hold up Run.
        for (int i = 0; i < parts.size(); i++) {
            boolean runs = whole || i == 0;
            JsonObject part = parts.get(i).getAsJsonObject();
            String skillId = VisionAgent.str(part, "skill"), where = "Step " + (i + 1) + " (" + skillId + "): ";
            JsonObject skill = dictionary(skillId), own = values.getAsJsonArray("parts").get(i).getAsJsonObject().deepCopy();
            String partMode = !runs || (whole && i < parts.size() - 1) ? end(part) : mode;
            if (runs && !app(skill).equals("web") && partMode.equals("approve") && !VisionAgent.str(skill, "approve").equals("true"))
                problems.add(where + "approval is not allowed for this skill");
            for (JsonObject pass : passes(part)) {
                String from = VisionAgent.str(pass, "from");
                String known = Flow.source(from, values, new JsonObject());
                put(own, VisionAgent.str(pass, "to"), known.isEmpty() ? "{" + from.replaceAll("\\W", "_") + "}" : known);
            }
            JsonObject request = new JsonObject();
            request.addProperty("form", skillId);
            request.addProperty("mode", partMode);
            request.add("values", own);
            JsonObject planned = plan(request);
            if (runs) planned.getAsJsonArray("problems").forEach(p -> problems.add(where + p.getAsString()));
            steps.add(step("op", "part", "name", "Step " + (i + 1) + ": " + VisionAgent.str(skill, "about")
                    + (runs ? "" : " (not run in this mode)"), "skill", skillId));
            steps.addAll(planned.getAsJsonArray("steps"));
            // As the run does it: back to the Navigator before the next step.
            if (!app(skill).equals("web") && i < parts.size() - 1) steps.add(step("op", "key", "key", "F4"));
            if (runs) goal.add(where + VisionAgent.str(planned, "goal"));
        }
        JsonObject out = new JsonObject();
        out.add("steps", steps);
        out.add("problems", problems);
        out.addProperty("goal", String.join("; then ", goal));
        out.addProperty("skill", id);
        return out;
    }

    /** Navigation a skill needs besides filling fields: steps listed under "before" or "after" in its dictionary. */
    static void extra(JsonObject form, String id, String when, JsonArray steps) {
        if (!form.has(when)) return;
        JsonArray written = form.getAsJsonArray(when);
        for (int i = 0; i < written.size(); i++) {
            JsonObject s = written.get(i).getAsJsonObject().deepCopy(), from = step("skill", id, "list", when);
            from.addProperty("index", i);
            s.add("from", from); // where it is written, for the plan's picture button
            steps.add(s);
        }
    }

    /** The plan's checkboxes: which automatic pictures a skill takes. All of them is the default and is not written. */
    static synchronized JsonObject pictures(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form");
        JsonObject form = ownFile(id).deepCopy();
        List<String> chosen = Arrays.asList(VisionAgent.str(in, "kinds").split(","));
        JsonArray kinds = new JsonArray();
        Shots.KINDS.stream().filter(chosen::contains).forEach(kinds::add);
        if (kinds.size() == Shots.KINDS.size()) form.remove("pictures");
        else form.add("pictures", kinds);
        write(Store.definition(id), id, form);
        return new JsonObject();
    }

    /** The plan's picture button: writes "take a picture" into the skill after one of its steps, or takes it out. */
    static synchronized JsonObject picture(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form"), list = VisionAgent.str(in, "list");
        JsonObject form = ownFile(id).deepCopy();
        if (!list.matches("before|after") || !form.has(list)) throw new IllegalArgumentException("That step is not in the skill any more.");
        JsonArray written = form.getAsJsonArray(list), changed = new JsonArray();
        int at = in.get("index").getAsInt();
        boolean remove = VisionAgent.str(in, "remove").equals("true");
        if (at < 0 || at >= written.size() || remove && !VisionAgent.str(written.get(at).getAsJsonObject(), "op").equals("picture"))
            throw new IllegalArgumentException("The skill has changed. Look at the plan again.");
        for (int i = 0; i < written.size(); i++) {
            if (!remove || i != at) changed.add(written.get(i));
            if (!remove && i == at) changed.add(step("op", "picture", "name", ""));
        }
        form.add(list, changed);
        write(Store.definition(id), id, form);
        return new JsonObject();
    }

    /** One set step per value, in the dictionary's order. A field of the current line takes no line number. */
    static void fill(JsonObject fields, JsonObject values, int line, JsonArray steps, JsonArray problems, List<String> goal) {
        for (var entry : fields.entrySet()) {
            JsonObject field = entry.getValue().getAsJsonObject();
            if (onPage(field)) continue; // done on its web page, after every line is entered
            if (onButton(field)) continue; // pressed after the record is saved
            String value = VisionAgent.str(values, entry.getKey()), title = VisionAgent.str(field, "title");
            String where = line > 0 ? title + " on line " + line : title;
            if (value.isEmpty()) {
                if (field.has("required")) problems.add(where + " is missing");
                continue;
            }
            boolean later = value.matches("\\{\\w+\\}"); // what an earlier step of a workflow will give
            if (!later && VisionAgent.str(field, "type").equals("date") && !value.matches("(?i)\\d{2}-[a-z]{3}-\\d{4}"))
                problems.add(where + " must look like 05-JAN-2027 or today+7");
            if (!later && VisionAgent.str(field, "type").equals("number") && !value.matches("\\d+(\\.\\d+)?"))
                problems.add(where + " must be a number");
            JsonObject s = step("op", "set", "field", VisionAgent.str(field, "label"), "value", value);
            s.addProperty("line", field.has("current") ? 0 : line);
            if (field.has("tab")) s.addProperty("tab", VisionAgent.str(field, "tab"));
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
        if (Demo.recording()) throw new IllegalStateException("A demonstration is being recorded. Stop it first.");
        String mode = VisionAgent.str(in, "mode");
        if (!mode.matches("check|fill|save|approve")) throw new IllegalArgumentException("unknown mode " + mode);
        String id = VisionAgent.str(in, "form");
        JsonObject skill = dictionary(id);
        if (mode.equals("approve") && !VisionAgent.str(skill, "approve").equals("true"))
            throw new IllegalArgumentException("Approval is not allowed for this skill.");
        JsonObject planned = plan(in);
        if (!planned.getAsJsonArray("problems").isEmpty()) throw new IllegalArgumentException("Complete the values first.");
        JsonObject asked = new JsonObject();
        asked.addProperty("form", id);
        asked.addProperty("about", VisionAgent.str(skill, "about"));
        asked.addProperty("mode", mode);
        asked.add("values", in.get("values").deepCopy());
        synchronized (AgentGui.class) {
            if (busy) throw new IllegalStateException("A run is already going.");
            pending = asked;
            leaveAfter = leaves(in, mode);
            leaveOwn = in;
            formsPid = null;
        }
        try {
            dispatch(id, skill, mode, planned, in);
        } finally {
            synchronized (AgentGui.class) {
                pending = null;
                leaveAfter = false;
            }
        }
        return new JsonObject();
    }

    static boolean leaveAfter; // the run being started signs out when it succeeds
    static JsonObject leaveOwn = new JsonObject(); // its request: the sign-in settings and whether it is unattended
    static String formsPid; // the Forms client the run works in

    /** Asked for on the page. Not with "fill": that leaves a filled, unsaved form for the person to look at. */
    static boolean leaves(JsonObject in, String mode) {
        return VisionAgent.str(in, "exit").equals("true") && !mode.equals("fill");
    }

    /** The program that exits Forms and logs out; null when it cannot tell which Forms window is meant. */
    static ProcessBuilder signOut(String pid, JsonObject own) throws Exception {
        List<String> open = new ArrayList<>();
        sessions(true).forEach(s -> open.add(VisionAgent.str(s.getAsJsonObject(), "pid")));
        if (pid == null || !open.contains(pid)) {
            if (open.size() > 1) return null;
            pid = open.isEmpty() ? null : open.get(0);
        }
        Files.createDirectories(Path.of("target/vision-agent"));
        List<String> command = new ArrayList<>(List.of(java(), "-cp", System.getProperty("java.class.path"),
                HOME.resolve("HybridAgent.java").toString(), "--model", VisionAgent.model, "--plan", "--leave"));
        if (!VisionAgent.useAi) command.add("--no-ai");
        if (VisionAgent.str(own, "unattended").equals("true")) command.add("--unattended");
        if (VisionAgent.str(own, "discard").equals("true")) command.add("--discard");
        if (pid != null) command.addAll(List.of("--pid", pid));
        return opener(own).command(command); // the same sign-in settings the run used
    }

    static final String SEVERAL_FORMS = "NOT SIGNED OUT: several Forms windows are open and none is known to be this run's.";

    static void dispatch(String id, JsonObject skill, String mode, JsonObject planned, JsonObject in) throws Exception {
        if (skill.has("parts")) {
            Flow.start(id, skill, clean(skill, in.getAsJsonObject("values")), mode, VisionAgent.str(in, "session"), in,
                    in.has("resume") && in.get("resume").isJsonObject() ? in.getAsJsonObject("resume") : null);
            return;
        }
        override(in, planned);
        override(skill, planned);
        if (VisionAgent.str(in, "unattended").equals("true")) planned.addProperty("unattended", "true");
        if (app(skill).equals("web")) {
            web(planned);
            return;
        }
        if (VisionAgent.str(in, "video").equals("true")) planned.addProperty("video", "true");
        if (VisionAgent.str(in, "discard").equals("true")) planned.addProperty("discard", "true");
        launch(planned, mode, VisionAgent.str(in, "session"));
    }

    /** The command that runs HybridAgent on a plan in this mode; the plan file is its last part. */
    static List<String> command(String mode) throws IOException {
        Files.createDirectories(Path.of("target/vision-agent"));
        List<String> command = new ArrayList<>(List.of(java(), "-cp", System.getProperty("java.class.path"),
                HOME.resolve("HybridAgent.java").toString(), "--model", VisionAgent.model, "--plan"));
        if (!VisionAgent.useAi) command.add("--no-ai");
        switch (mode) {
            case "check" -> command.add("--dry-run");
            case "fill" -> command.add("--no-save");
            case "save" -> command.addAll(List.of("--no-approve", "--yes-save")); // the person chose it on the page
            default -> command.add("--yes-save");
        }
        command.add(Path.of("target/vision-agent/gui-plan.json").toString());
        return command;
    }

    /** A web task needs no Forms client: it runs in the signed-in browser. */
    static synchronized void web(JsonObject planned) throws Exception {
        if (busy) throw new IllegalStateException("A run is already going.");
        Files.createDirectories(Path.of("target/vision-agent"));
        Path file = Path.of("target/vision-agent/gui-web-plan.json");
        Files.writeString(file, planned.toString());
        ProcessBuilder b = opener(planned); // for the sign-in settings
        b.command(java(), "-cp", System.getProperty("java.class.path"), HOME.resolve("WebTask.java").toString(), "--model", VisionAgent.model, file.toString());
        if (!VisionAgent.useAi) b.command().add(b.command().size() - 1, "--no-ai");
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
        List<String> command = command(mode);
        if (VisionAgent.str(planned, "unattended").equals("true")) command.add(command.size() - 1, "--unattended");
        if (VisionAgent.str(planned, "video").equals("true")) command.add(command.size() - 1, "--video");
        if (VisionAgent.str(planned, "discard").equals("true")) command.add(command.size() - 1, "--discard");
        Path file = Path.of(command.getLast());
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
        if (opening) {
            JsonObject s = settings(new JsonObject());
            override(own, s);
            if (VisionAgent.str(s, "responsibility").isEmpty() || VisionAgent.str(s, "menu").isEmpty())
                throw new IllegalStateException("A new Forms window needs a responsibility and a menu path. "
                        + "Give them for this request, or set the defaults under Sign-in and menu.");
        }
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
        choices = null;
        runNumber++;
        run = first;
        openPage();
        boolean leave = leaveAfter;
        JsonObject own = leaveOwn;
        leaveAfter = false;
        new Thread(() -> {
            try {
                String opened = read(first);
                Process last = first;
                if (then != null && first.waitFor() == 0 && opened != null) {
                    Process next;
                    synchronized (AgentGui.class) {
                        next = run = agent(then, opened);
                    }
                    read(next);
                    last = next;
                }
                if (last.waitFor() == 0 && leave) {
                    ProcessBuilder out = signOut(formsPid, own);
                    Process leaving = null;
                    synchronized (AgentGui.class) {
                        if (out == null) log.add(SEVERAL_FORMS);
                        else leaving = run = out.start();
                    }
                    if (leaving != null) read(leaving);
                }
            } catch (Exception e) {
                synchronized (AgentGui.class) {
                    log.add("STOPPED: " + e.getMessage());
                }
            } finally {
                synchronized (AgentGui.class) {
                    savePage();
                    busy = false;
                }
                synchronized (titles) {
                    titles.clear(); // the run changed which windows are open
                }
            }
        }).start();
    }

    static Process agent(List<String> command, String pid) throws IOException {
        formsPid = pid;
        List<String> full = new ArrayList<>(command);
        full.addAll(full.size() - 1, List.of("--pid", pid)); // the plan file stays last
        return new ProcessBuilder(full).redirectErrorStream(true).start();
    }

    // ---- a new skill: open the function, read its fields, let the model match the request to them ----

    static JsonObject learn(String function, boolean current, String session, JsonObject own) throws Exception {
        if (!current && function.isBlank()) throw new IllegalArgumentException("Give the function name as the Navigator shows it.");
        JsonObject planned = new JsonObject();
        JsonArray steps = new JsonArray();
        if (!current) {
            boolean path = function.contains(">"); // a menu path is followed, and its last name is the form
            String name = function.replaceFirst("^.*>", "").trim();
            JsonObject opening = step("op", "open", "name", name);
            if (path) opening.addProperty("path", function.trim());
            steps.add(opening);
        }
        planned.add("steps", steps);
        planned.addProperty("goal", "Read the fields of " + (current ? "the open form" : function.trim()));
        planned.addProperty("skill", "new");
        planned.addProperty("record", "record");
        planned.addProperty("number", "Number");
        override(own, planned);
        launch(planned, "check", session);
        return new JsonObject();
    }

    /** Reads the function list of each responsibility the Forms skills use, to check their Function names. */
    static JsonObject probe(JsonObject in) throws Exception {
        String fallback = VisionAgent.str(settings(new JsonObject()), "responsibility");
        Set<String> responsibilities = new TreeSet<>();
        for (JsonObject form : dictionaries().values()) if (!form.has("parts") && !app(form).equals("web")) {
            String own = VisionAgent.str(form, "responsibility");
            responsibilities.add(own.isEmpty() ? fallback : own);
        }
        JsonObject planned = new JsonObject();
        JsonArray steps = new JsonArray();
        steps.add(step("op", "responsibilities"));
        for (String name : responsibilities) {
            if (!name.isEmpty()) steps.add(step("op", "responsibility", "name", name));
            steps.add(step("op", "functions"));
        }
        planned.add("steps", steps);
        planned.addProperty("goal", "Read the functions of " + String.join("; ", responsibilities));
        planned.addProperty("skill", "new");
        planned.addProperty("record", "record");
        planned.addProperty("number", "Number");
        launch(planned, "check", VisionAgent.str(in, "session"));
        return new JsonObject();
    }

    static synchronized JsonObject setFunction(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form"), name = VisionAgent.str(in, "name");
        if (name.isBlank()) throw new IllegalArgumentException("No function name was given.");
        JsonObject form = ownFile(id);
        form.addProperty("function", name);
        write(Store.definition(id), id, form);
        return new JsonObject();
    }

    // ---- a new web skill: open the page, read what is on it, let the model match the request to that ----

    static List<String> links(String first) {
        return Arrays.stream(first.split(Names.LEVELS)).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    static JsonObject learnWeb(JsonObject in) throws Exception {
        String menu = VisionAgent.str(in, "function").trim();
        if (menu.isEmpty()) throw new IllegalArgumentException("Give the menu path of the web page.");
        JsonObject planned = settings(new JsonObject());
        override(in, planned);
        planned.addProperty("menu", menu);
        if (VisionAgent.str(planned, "responsibility").isEmpty())
            throw new IllegalArgumentException("Give the responsibility for this request.");
        planned.add("steps", new JsonArray());
        JsonArray look = new JsonArray();
        links(VisionAgent.str(in, "first")).forEach(look::add);
        planned.add("look", look);
        web(planned);
        return new JsonObject();
    }

    /** The model only chooses among the page's own fields and buttons; the code puts the steps together. */
    static JsonObject draftWeb(JsonObject in) throws Exception {
        JsonObject page = in.getAsJsonObject("page");
        Map<String, Boolean> fields = new LinkedHashMap<>(); // label -> a drop-down list
        page.getAsJsonArray("fields").forEach(f -> fields.putIfAbsent(VisionAgent.str(f.getAsJsonObject(), "label"),
                VisionAgent.str(f.getAsJsonObject(), "list").equals("true")));
        List<String> buttons = new ArrayList<>();
        page.getAsJsonArray("buttons").forEach(b -> buttons.add(b.getAsString()));
        if (fields.isEmpty()) throw new IllegalStateException("No field was found on that page. Name the links to click first, and try again.");
        JsonObject r = VisionAgent.json(VisionAgent.chat(
                "You prepare a task that only looks something up on an Oracle web page. Use only the field labels and button names given.",
                "Request:\n" + VisionAgent.str(in, "text") + "\nField labels: " + fields.keySet() + "\nButtons and links: " + buttons
                        + "\nReply with ONLY JSON {\"about\":\"look up ...\",\"record\":\"what is looked up\",\"search\":\"the button that starts the search\","
                        + "\"fields\":[{\"label\":\"one of the labels\",\"key\":\"camelCase name\",\"value\":\"the value the request gives, else empty\"}]}. "
                        + "List the fields a person would search by for this request. \"about\" and \"record\" describe the task in general: "
                        + "they never contain a value from the request.", null,
                Schema.object("about", Schema.text(), "record", Schema.text(), "search", Schema.oneOf(buttons.stream().distinct().toList()),
                        "fields", Schema.list(Schema.object("label", Schema.oneOf(fields.keySet()), "key", Schema.text(), "value", Schema.text())))));
        String search = VisionAgent.str(r, "search");
        // "Go" belongs to the short search at the top of an OAF page; "Search" runs the form of fields below it.
        boolean quick = r.getAsJsonArray("fields").toString().contains("Quick Find");
        if (search.equals("Go") && !quick && buttons.contains("Search")) search = "Search";
        if (!buttons.contains(search) || search.matches(WebTask.CHANGES))
            throw new IllegalStateException("The model found no button on that page that starts a search.");
        JsonObject form = new JsonObject(), header = new JsonObject(), values = new JsonObject();
        JsonArray steps = new JsonArray(), one = new JsonArray();
        for (String link : links(VisionAgent.str(in, "first"))) steps.add(step("op", "select", "target", link));
        for (JsonElement e : r.getAsJsonArray("fields")) {
            String label = VisionAgent.str(e.getAsJsonObject(), "label");
            String key = VisionAgent.str(e.getAsJsonObject(), "key").replaceAll("[^A-Za-z0-9]", "");
            if (!fields.containsKey(label) || key.isEmpty() || header.has(key)) continue;
            JsonObject entry = new JsonObject();
            entry.addProperty("title", label);
            entry.add("aliases", new JsonArray());
            header.add(key, entry);
            values.addProperty(key, VisionAgent.str(e.getAsJsonObject(), "value"));
            steps.add(step("op", fields.get(label) ? "choose" : "enter", "field", label, "value", "{" + key + "}"));
            one.add(key);
        }
        if (header.size() == 0) throw new IllegalStateException("The model matched no field of that page to the request.");
        steps.add(step("op", "select", "target", search));
        steps.add(step("op", "report"));
        form.addProperty("app", "web");
        for (String key : new String[] {"about", "record"}) form.addProperty(key, VisionAgent.str(r, key));
        form.addProperty("responsibility", VisionAgent.str(in, "responsibility").isBlank()
                ? VisionAgent.str(settings(new JsonObject()), "responsibility") : VisionAgent.str(in, "responsibility").trim());
        form.addProperty("menu", VisionAgent.str(in, "function").trim());
        form.add("requireOne", one);
        form.add("header", header);
        form.add("line", new JsonObject());
        form.add("steps", steps);
        JsonObject filled = new JsonObject(), out = new JsonObject();
        filled.add("header", values);
        filled.add("lines", new JsonArray());
        out.add("dictionary", form);
        out.addProperty("sheet", Sheet.write(form));
        out.add("values", filled);
        out.addProperty("name", VisionAgent.str(r, "record") + " lookup");
        return out;
    }

    // ---- teach by doing ----

    static JsonObject demoStart() throws Exception {
        synchronized (AgentGui.class) {
            if (busy) throw new IllegalStateException("A run is in progress. Record when it has ended.");
        }
        JsonObject out = new JsonObject();
        out.addProperty("listening", Demo.start(OpenForms.BROWSER_PORT));
        return out;
    }

    /** Stops the recording, or drafts it again with other parts joined; skills that exist are named. */
    static JsonObject demoStop(JsonObject in) throws Exception {
        Demo.stop();
        Set<Integer> join = new HashSet<>();
        if (in.has("join")) in.getAsJsonArray("join").forEach(n -> join.add(n.getAsInt()));
        JsonObject out = Demo.result(join);
        for (JsonElement e : out.getAsJsonArray("parts")) {
            JsonObject part = e.getAsJsonObject(), mine = part.getAsJsonObject("dictionary");
            for (var saved : dictionaries().entrySet()) {
                JsonObject other = saved.getValue();
                if (!other.has("parts") && app(other).equals(app(mine))
                        && !VisionAgent.str(mine, "function").isEmpty()
                        && VisionAgent.str(other, "function").equalsIgnoreCase(VisionAgent.str(mine, "function")))
                    part.addProperty("existing", saved.getKey());
            }
        }
        return out;
    }

    /** A draft without the model: every field of the form, for the person to cut down. No values, no other names. */
    static JsonObject everyField(String function, Set<String> labels) {
        JsonObject r = new JsonObject();
        r.addProperty("about", "create a record in " + function);
        r.addProperty("record", "record");
        r.addProperty("number", "Number");
        JsonArray fields = new JsonArray();
        Set<String> used = new HashSet<>();
        for (String label : labels) {
            StringBuilder key = new StringBuilder();
            for (String word : label.toLowerCase().split("[^a-z0-9]+"))
                if (!word.isEmpty()) key.append(key.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
            if (key.isEmpty()) key.append("field");
            String own = key.toString();
            for (int n = 2; !used.add(own); n++) own = key.toString() + n;
            JsonObject f = new JsonObject();
            f.addProperty("label", label);
            f.addProperty("key", own);
            f.addProperty("type", "text");
            f.addProperty("value", "");
            fields.add(f);
        }
        r.add("fields", fields);
        return r;
    }

    /** The model only chooses labels out of the ones the form has; the order is the order on the screen. */
    static JsonObject draft(JsonObject in) throws Exception {
        String function = VisionAgent.str(in, "function").trim();
        Map<String, JsonObject> fields = new LinkedHashMap<>();
        in.getAsJsonArray("fields").forEach(f -> {
            String label = VisionAgent.str(f.getAsJsonObject(), "label");
            if (label.matches("(?s).*\\p{Alnum}.*")) fields.put(label, f.getAsJsonObject()); // "[ ]" is no name
        });
        boolean plain = !VisionAgent.useAi || VisionAgent.str(in, "plain").equals("true");
        JsonObject r = plain ? everyField(function, fields.keySet()) : VisionAgent.json(VisionAgent.chat(
                "You prepare the field list for one task in an Oracle Forms window. Choose from the field labels given, and no others.",
                "Request:\n" + VisionAgent.str(in, "text") + "\nFunction: " + function + "\nField labels of the form: " + fields.keySet()
                        + "\nReply with ONLY JSON {\"about\":\"create a ...\",\"record\":\"what is created\",\"number\":\"label that holds its number\","
                        + "\"fields\":[{\"label\":\"one of the labels\",\"key\":\"camelCase name\",\"type\":\"text, number or date\","
                        + "\"value\":\"the value the request gives, copied exactly, dates as DD-MON-YYYY, else empty\"}]}. "
                        + "List the fields a person fills for this request.", null,
                Schema.object("about", Schema.text(), "record", Schema.text(), "number", Schema.oneOf(fields.keySet()),
                        "fields", Schema.list(Schema.object("label", Schema.oneOf(fields.keySet()), "key", Schema.text(),
                                "type", Schema.oneOf("text", "number", "date"), "value", Schema.text())))));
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
            if (!VisionAgent.str(in, "tab").isBlank()) entry.addProperty("tab", VisionAgent.str(in, "tab").strip().replace("\"", ""));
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
        out.addProperty("sheet", Sheet.write(form));
        out.add("values", values);
        return out;
    }

    /**
     * What another read of the form would add to a skill's sheet. Fields are only added, and given the tab they were
     * read on; nothing a person wrote is removed or replaced. The page shows the difference before it takes it.
     */
    static JsonObject merge(JsonObject in) throws Exception {
        JsonObject skill = Sheet.read(VisionAgent.str(in, "sheet"));
        if (skill.has("parts") || app(skill).equals("web")) throw new IllegalArgumentException("Only a Forms skill can be read from the open form.");
        in.addProperty("function", VisionAgent.str(skill, "function"));
        JsonObject found;
        try {
            found = draft(in);
        } catch (IllegalStateException none) { // the model found nothing wanted among these fields
            JsonObject out = new JsonObject();
            out.addProperty("sheet", Sheet.write(skill));
            return out;
        }
        JsonObject read = found.getAsJsonObject("dictionary"), values = found.getAsJsonObject("values");
        JsonObject added = new JsonObject();
        for (String block : new String[] {"header", "line"}) {
            if (!skill.has(block)) skill.add(block, new JsonObject());
            JsonObject have = skill.getAsJsonObject(block), mine = new JsonObject();
            JsonObject given = block.equals("header") ? values.getAsJsonObject("header") : values.getAsJsonArray("lines").get(0).getAsJsonObject();
            for (var e : read.getAsJsonObject(block).entrySet()) {
                JsonObject field = e.getValue().getAsJsonObject();
                String label = VisionAgent.str(field, "label");
                JsonObject same = have.entrySet().stream().map(h -> h.getValue().getAsJsonObject())
                        .filter(h -> VisionAgent.str(h, h.has("label") ? "label" : "title").equalsIgnoreCase(label)).findFirst().orElse(null);
                if (same != null) {
                    if (field.has("tab") && !same.has("tab")) same.add("tab", field.get("tab"));
                    continue;
                }
                String key = e.getKey();
                for (int n = 2; have.has(key); n++) key = e.getKey() + n;
                have.add(key, field);
                mine.addProperty(key, VisionAgent.str(given, e.getKey()));
            }
            added.add(block, mine);
        }
        // What the skill already has and this read saw gets the tab it was seen on, chosen by the model or not.
        String tab = VisionAgent.str(in, "tab").strip().replace("\"", "");
        Set<String> seen = new HashSet<>();
        in.getAsJsonArray("fields").forEach(f -> seen.add(VisionAgent.str(f.getAsJsonObject(), "label").toLowerCase()));
        if (!tab.isEmpty()) for (String block : new String[] {"header", "line"}) for (var e : skill.getAsJsonObject(block).entrySet()) {
            JsonObject have = e.getValue().getAsJsonObject();
            if (!have.has("tab") && seen.contains(VisionAgent.str(have, have.has("label") ? "label" : "title").toLowerCase()))
                have.addProperty("tab", tab);
        }
        // A number field with no letters in it was never a name.
        if (!VisionAgent.str(skill, "number").matches("(?s).*\\p{Alnum}.*")) skill.addProperty("number", VisionAgent.str(read, "number"));
        JsonObject out = new JsonObject();
        out.addProperty("sheet", Sheet.write(skill));
        out.add("values", added);
        return out;
    }

    // ---- earlier versions of a skill ----

    static JsonObject versions(String id) throws IOException {
        readSkill(id);
        JsonObject current = Versions.now(id), out = new JsonObject();
        JsonArray list = new JsonArray();
        for (int n : Versions.numbers(id).reversed()) {
            JsonObject v = Versions.get(id, n);
            if (Versions.same(v, current)) continue;
            JsonObject item = new JsonObject();
            item.addProperty("n", n);
            item.addProperty("time", VisionAgent.str(v, "time"));
            item.addProperty("why", VisionAgent.str(v, "why"));
            list.add(item);
        }
        out.add("versions", list);
        return out;
    }

    static JsonObject version(JsonObject in) throws IOException {
        String id = VisionAgent.str(in, "form");
        readSkill(id);
        JsonObject v = Versions.get(id, in.get("n").getAsInt()), out = new JsonObject();
        if (!Store.isShared(id)) out.addProperty("details", Sheet.write(withoutTabs(Ids.read(
                JsonParser.parseString(VisionAgent.str(v, "json")).getAsJsonObject(), id, Store.definition(id).startsWith(HOME.resolve("workflows")), kinds()))));
        out.addProperty("notes", VisionAgent.str(v, "notes"));
        return out;
    }

    /** Puts an earlier version back. What it replaces is kept first, so this can be undone the same way. */
    static synchronized JsonObject restore(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form");
        readSkill(id);
        JsonObject v = Versions.get(id, in.get("n").getAsInt());
        Versions.keep(id, "before restoring an earlier version");
        if (!Store.isShared(id)) Files.writeString(Store.definition(id), VisionAgent.str(v, "json"));
        Files.writeString(Store.notes(id), VisionAgent.str(v, "notes"));
        return new JsonObject();
    }

    // ---- what the reads of a skill's form found: windows, tabs, fields and buttons, by name only ----

    static JsonObject inventory(JsonObject in) throws IOException {
        String id = VisionAgent.str(in, "form");
        dictionary(id);
        JsonObject out = new JsonObject();
        out.add("details", keepDetails(id, in.has("add") ? in.getAsJsonArray("add") : new JsonArray()));
        out.add("fields", checkFields(id));
        return out;
    }

    /** Adds reads to inventory/<id>.json: one entry for each window, tab, kind and label. */
    static synchronized JsonArray keepDetails(String id, JsonArray reads) throws IOException {
        Path file = HOME.resolve("inventory/" + id + ".json");
        JsonArray all = Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonArray() : new JsonArray();
        if (reads.isEmpty()) return all;
        Map<String, JsonObject> byName = new LinkedHashMap<>();
        all.forEach(i -> byName.put(detail(i.getAsJsonObject()), i.getAsJsonObject()));
        for (JsonElement read : reads) for (JsonElement e : read.getAsJsonObject().getAsJsonArray("items")) {
            JsonObject item = e.getAsJsonObject().deepCopy();
            item.addProperty("window", VisionAgent.str(read.getAsJsonObject(), "window"));
            byName.put(detail(item), item);
        }
        JsonArray kept = new JsonArray();
        byName.values().forEach(kept::add);
        Files.createDirectories(file.getParent());
        Files.writeString(file, pretty(kept));
        return kept;
    }

    static String detail(JsonObject i) {
        return VisionAgent.str(i, "window") + "|" + VisionAgent.str(i, "tab") + "|" + VisionAgent.str(i, "kind") + "|" + VisionAgent.str(i, "label");
    }

    static JsonObject saveSkill(JsonObject in) throws Exception {
        JsonObject form = in.has("sheet") ? Sheet.read(VisionAgent.str(in, "sheet")) : in.getAsJsonObject("dictionary");
        if (in.has("own")) override(in.getAsJsonObject("own"), form); // a new skill keeps what this request named
        checkSkill(form.toString(), "");
        String name = VisionAgent.str(in, "name").isBlank() ? VisionAgent.str(form, "function") : VisionAgent.str(in, "name");
        String id = name.trim().toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (id.isEmpty() || id.equals("samples") || Store.isShared(id)) throw new IllegalArgumentException("That name cannot be used.");
        Path file = HOME.resolve((form.has("parts") ? "workflows/" : "skills/") + id + ".json"), notes = file.resolveSibling(id + ".md");
        if (Files.exists(Store.definition(id))) throw new IllegalStateException("There is already a skill named " + id + ". Enter another skill name.");
        Files.createDirectories(file.getParent());
        write(file, id, form);
        if (in.has("details")) keepDetails(id, in.getAsJsonArray("details"));
        if (!Files.exists(notes))
            Files.writeString(notes, "# Skill: " + VisionAgent.str(form, "about") + "\n\n## " + (form.has("parts") ? "Combined skill" : VisionAgent.str(form, "function"))
                    + (form.has("parts") ? "\n- Add what a person needs to know about running these together.\n"
                            : app(form).equals("web") ? " page\n- Add what a person needs to know about this page: its names and traps.\n"
                            : " window\n- Add what a person needs to know about this form: field order, traps, what happens on save.\n"));
        if (in.has("messages")) for (JsonElement m : in.getAsJsonArray("messages")) // met while the task was demonstrated
            Files.writeString(notes, "- While this was demonstrated, " + m.getAsString().replaceAll("\\s+", " ") + ".\n",
                    java.nio.file.StandardOpenOption.APPEND);
        JsonObject out = new JsonObject();
        out.addProperty("form", id);
        return out;
    }

    // ---- reviewing and editing a saved skill: its .json and .md ----

    /** "forms" and "web" are the notes shared by every skill of that kind; they have no details file. */
    static JsonObject readSkill(String id) throws IOException {
        if (!Store.isShared(id)) dictionary(id); // only an existing skill
        Path notes = Store.notes(id);
        JsonObject out = new JsonObject();
        if (!Store.isShared(id)) out.addProperty("details", Sheet.write(withoutTabs(ownFile(id))));
        out.addProperty("notes", Files.exists(notes) ? Files.readString(notes) : "");
        return out;
    }

    static synchronized JsonObject updateSkill(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form");
        readSkill(id);
        Versions.keep(id, "before an edit");
        if (!Store.isShared(id)) {
            JsonObject skill = Sheet.read(VisionAgent.str(in, "details"));
            keepTabs(ownFile(id), skill);
            if (in.has("own")) override(in.getAsJsonObject("own"), skill);
            checkSkill(skill.toString(), id); // before anything is written: one broken file would hide every skill
            write(Store.definition(id), id, skill);
        }
        Files.writeString(Store.notes(id), VisionAgent.str(in, "notes").strip() + "\n");
        return new JsonObject();
    }

    /** A saved skill's sheet does not show tabs: the agent needs them, the person does not. */
    static JsonObject withoutTabs(JsonObject skill) {
        JsonObject shown = skill.deepCopy();
        for (String block : new String[] {"header", "line"}) if (shown.has(block))
            shown.getAsJsonObject(block).asMap().values().forEach(f -> f.getAsJsonObject().remove("tab"));
        return shown;
    }

    /** Gives an edited sheet's fields their saved tabs back. A tab written in the sheet, or a new label, wins. */
    static void keepTabs(JsonObject saved, JsonObject edited) {
        for (String block : new String[] {"header", "line"}) if (saved.has(block) && edited.has(block))
            for (var e : edited.getAsJsonObject(block).entrySet()) {
                JsonObject now = e.getValue().getAsJsonObject(), was = saved.getAsJsonObject(block).getAsJsonObject(e.getKey());
                if (was != null && was.has("tab") && !now.has("tab") && VisionAgent.str(was, "label").equals(VisionAgent.str(now, "label")))
                    now.add("tab", was.get("tab"));
            }
    }

    /**
     * What looks wrong with an edit, before it is saved. Code finds what it can be sure of; the model reads the change
     * for what only reading finds. Nothing here blocks saving: the person decides.
     */
    static JsonObject reviewSkill(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form"), details = VisionAgent.str(in, "details"), notes = VisionAgent.str(in, "notes");
        JsonObject saved = readSkill(id);
        String oldDetails = VisionAgent.str(saved, "details"), oldNotes = VisionAgent.str(saved, "notes");
        JsonArray issues = new JsonArray();
        JsonObject out = new JsonObject();
        out.add("issues", issues);
        out.addProperty("aiOff", !VisionAgent.useAi);
        if (details.strip().equals(oldDetails.strip()) && notes.strip().equals(oldNotes.strip())) return out;
        if (Store.isShared(id)) {
            List<String> unclear = new ArrayList<>();
            Procedures.read(notes, id.equals("web"), unclear);
            unclear.forEach(issues::add);
        }
        if (!Store.isShared(id)) {
            JsonObject edited = Sheet.read(details);
            checkSkill(edited.toString(), id);
            surely(Sheet.read(oldDetails), edited).forEach(issues::add);
        }
        if (!VisionAgent.useAi) return out;
        try {
            JsonObject r = VisionAgent.json(VisionAgent.chat(
                    "You review an edit to a skill: the instructions a program follows to fill one Oracle EBS task. "
                            + "Details is a sheet of settings, Fields (filled in the order listed; \"line\" marks a column of each line), Steps and Results. "
                            + "A quoted label is the field's exact name on the Oracle screen. Notes are free text.\n"
                            + "Report only real problems that the edit brings in: a misspelled label or word that would stop a field being found, "
                            + "an alias that now means two fields, a required or type setting that is wrong for that field, an order Oracle "
                            + "would not accept, notes that contradict the details, or anything asking to save or approve without being asked. "
                            + "Do not suggest improvements or comment on style. When the edit is fine, the list is empty.",
                    "Details before:\n" + oldDetails + "\nDetails after:\n" + details + "\nNotes before:\n" + oldNotes + "\nNotes after:\n" + notes
                            + "\nReply with ONLY JSON {\"issues\":[\"one plain sentence each, naming the field\"]}", null,
                    Schema.object("issues", Schema.list(Schema.text()))));
            if (r.has("issues") && r.get("issues").isJsonArray())
                r.getAsJsonArray("issues").forEach(i -> issues.add("AI: " + (i.isJsonPrimitive() ? i.getAsString() : i.toString())));
            out.addProperty("ai", true);
        } catch (Exception e) {
            issues.add("The AI check could not run: " + (e instanceof ConnectException ? "the model server (Ollama) is not running." : e.getMessage()));
        }
        return out;
    }

    /** Mistakes that need no model: settings and steps nothing reads, and fields that have gone. */
    static List<String> surely(JsonObject before, JsonObject after) {
        List<String> found = new ArrayList<>();
        for (String key : after.keySet())
            if (!key.matches("app|function|window|about|record|number|header|line|approve|pictures|responsibility|menu|requireOne|steps|before|after|outputs|needs|parts"))
                found.add("\"" + key + "\" is not a setting a skill has, so it is ignored.");
        for (String block : new String[] {"header", "line"}) {
            JsonObject now = after.has(block) ? after.getAsJsonObject(block) : new JsonObject();
            for (var field : now.entrySet())
                for (String key : field.getValue().getAsJsonObject().keySet())
                    if (!key.matches("title|label|aliases|required|type|current|tab"))
                        found.add("Field \"" + field.getKey() + "\": \"" + key + "\" is not a setting a field has, so it is ignored.");
            if (before.has(block)) for (String key : before.getAsJsonObject(block).keySet())
                if (!now.has(key)) found.add("Field \"" + key + "\" was removed or renamed. Saved samples that give it will no longer enter it.");
        }
        boolean web = app(after).equals("web");
        String ops = web ? "select|enter|choose|expect|open-result|report" : "open|set|clear|click|key|menu|read|wait|selectall|ask|save|approve|function|pick|responsibility|picture";
        for (String list : new String[] {"steps", "before", "after"})
            if (after.has(list)) for (JsonElement s : after.getAsJsonArray(list))
                if (!s.isJsonObject() || !VisionAgent.str(s.getAsJsonObject(), "op").matches(ops))
                    found.add("\"" + list + "\" has a step the program does not know: " + s);
        return found;
    }

    static void checkSkill(String details, String id) throws IOException {
        JsonObject form;
        try {
            form = JsonParser.parseString(details).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Not saved. The details are not valid JSON: " + e.getMessage());
        }
        if (form.has("parts")) {
            checkParts(form, id);
            return;
        }
        boolean web = app(form).equals("web");
        for (String key : web ? new String[] {"about", "record"} : new String[] {"function", "about", "record", "number"})
            if (VisionAgent.str(form, key).isBlank()) throw new IllegalArgumentException("Not saved. The skill needs \"" + key + "\".");
        for (String block : new String[] {"header", "line"}) {
            if (!form.has(block) || !form.get(block).isJsonObject())
                throw new IllegalArgumentException("Not saved. The skill needs \"" + block + "\".");
            for (var field : form.getAsJsonObject(block).entrySet())
                if (!field.getValue().isJsonObject() || VisionAgent.str(field.getValue().getAsJsonObject(), "title").isBlank())
                    throw new IllegalArgumentException("Not saved. The field \"" + field.getKey() + "\" needs a \"title\".");
        }
        for (String list : new String[] {"steps", "before", "after", "needs", "outputs"})
            if (form.has(list) && !form.get(list).isJsonArray()) throw new IllegalArgumentException("Not saved. \"" + list + "\" must be a list.");
        if (web && !form.has("steps")) throw new IllegalArgumentException("Not saved. A web skill needs \"steps\".");
    }

    static void checkParts(JsonObject form, String id) throws IOException {
        if (VisionAgent.str(form, "about").isBlank()) throw new IllegalArgumentException("Not saved. The skill needs \"about\".");
        if (!form.get("parts").isJsonArray() || form.getAsJsonArray("parts").size() < 2)
            throw new IllegalArgumentException("Not saved. A combined skill needs at least two steps under \"parts\".");
        for (int i = 0; i < form.getAsJsonArray("parts").size(); i++)
            if (!form.getAsJsonArray("parts").get(i).isJsonObject()) throw new IllegalArgumentException("Not saved. Step " + (i + 1) + " is not a step.");
        JsonArray parts;
        try {
            parts = flatten(form.getAsJsonArray("parts"), files(), new HashSet<>(Set.of(id)));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Not saved. " + e.getMessage());
        }
        Set<String> passable = new HashSet<>(); // what the steps so far hand on
        for (int i = 0; i < parts.size(); i++) {
            JsonObject part = parts.get(i).getAsJsonObject(), skill = dictionary(VisionAgent.str(part, "skill"));
            String where = "Not saved. Step " + (i + 1) + ": ";
            for (JsonObject pass : passes(part)) {
                String from = VisionAgent.str(pass, "from");
                String[] at = VisionAgent.str(pass, "to").split("\\.", 2);
                if (at.length < 2 || !at[0].matches("header|line") || !skill.getAsJsonObject(at[0]).has(at[1]))
                    throw new IllegalArgumentException(where + "the skill has no field \"" + VisionAgent.str(pass, "to") + "\".");
                if (!passable.contains(from)) throw new IllegalArgumentException(where + "no earlier step gives \"" + from + "\".");
            }
            String n = (i + 1) + ".";
            if (!app(skill).equals("web")) passable.add(n + "number");
            if (skill.has("outputs")) for (JsonElement o : skill.getAsJsonArray("outputs")) passable.add(n + VisionAgent.str(o.getAsJsonObject(), "name"));
            for (String block : new String[] {"header", "line"})
                for (String key : skill.getAsJsonObject(block).keySet()) passable.add(n + block + "." + key);
        }
    }

    /** Takes one field out of a skill, in its file. */
    static synchronized JsonObject removeField(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form"), block = VisionAgent.str(in, "block");
        JsonObject form = ownFile(id);
        if (!block.matches("header|line")) throw new IllegalArgumentException("unknown block " + block);
        form.getAsJsonObject(block).remove(VisionAgent.str(in, "key"));
        write(Store.definition(id), id, form);
        return new JsonObject();
    }

    /** Says in the skill's file whether its record may be submitted for approval. Without it, it may not. */
    static synchronized JsonObject setApproval(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form");
        JsonObject form = ownFile(id);
        form.addProperty("approve", VisionAgent.str(in, "allowed").equals("true"));
        write(Store.definition(id), id, form);
        return new JsonObject();
    }

    static String pretty(JsonElement json) {
        return new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(json) + "\n";
    }

    // ---- the Run page of each run, saved so that it can be shown again ----

    static final Path PAGES = Path.of(".ta-profile/vision-pages");

    /** Called under AgentGui.class as a run starts. Runs that only open or read a form have no page to keep. */
    static void openPage() {
        page = pending;
        pending = null;
        if (page == null) return;
        page.addProperty("id", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
        savePage(); // so that a reload while it runs finds it too
    }

    /** Called under AgentGui.class. */
    static void savePage() {
        if (page == null) return;
        JsonArray lines = new JsonArray();
        log.forEach(lines::add);
        page.add("lines", lines);
        try {
            Files.createDirectories(PAGES);
            Files.writeString(PAGES.resolve(page.get("id").getAsString() + ".json"), page.toString());
        } catch (IOException e) {
            log.add("The run's page could not be saved: " + e.getMessage());
        }
    }

    /** The saved pages, newest first, without their contents. */
    static JsonObject pages() throws IOException {
        List<Path> files = new ArrayList<>();
        if (Files.isDirectory(PAGES))
            try (var all = Files.newDirectoryStream(PAGES, "*.json")) {
                all.forEach(files::add);
            }
        files.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
        JsonArray list = new JsonArray();
        for (Path f : files.subList(0, Math.min(30, files.size()))) {
            JsonObject saved = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
            String result = "did not finish";
            for (JsonElement e : saved.getAsJsonArray("lines")) {
                String line = e.getAsString();
                if (line.equals("All steps done.") || line.equals("WORKFLOW complete.")) result = "completed";
                else if (line.matches("(RUN FAILED|STOPPED|Stopped|Stopping|WORKFLOW stopped).*")) result = "stopped";
            }
            saved.addProperty("result", result);
            saved.remove("lines");
            saved.remove("values");
            list.add(saved);
        }
        JsonObject out = new JsonObject();
        out.add("pages", list);
        return out;
    }

    static JsonObject savedPage(String id) throws IOException {
        if (!id.matches("[0-9-]+")) throw new IllegalArgumentException("no such run");
        return JsonParser.parseString(Files.readString(PAGES.resolve(id + ".json"))).getAsJsonObject();
    }

    // ---- past runs, read from their run.log ----

    static final Pattern STEP = Pattern.compile(
            "^\\[(AGENT \\+ VISION|AGENT)\\](?: \\(on vision's correction\\))? \\d+\\. (.*?)\\s{3}(ok|FAILED)(.*?)(?:\\s\\s<(.*)>)?$");

    static JsonObject messages() throws IOException {
        JsonObject out = new JsonObject();
        out.add("messages", Messages.seen(Path.of(".ta-profile/vision-runs")));
        return out;
    }

    static JsonObject history() throws IOException {
        List<Path> logs = new ArrayList<>();
        for (String root : new String[] {".ta-profile/vision-runs", "target/vision-agent"}) {
            if (!Files.isDirectory(Path.of(root))) continue;
            try (var dirs = Files.newDirectoryStream(Path.of(root), "hybrid-*")) {
                for (Path d : dirs) if (Files.exists(d.resolve("run.log"))) logs.add(d.resolve("run.log"));
            }
        }
        logs.sort(Comparator.comparing((Path p) -> p.getParent().getFileName().toString()).reversed());
        // One entry for each run the person started: a workflow's steps each have their own log, and go together.
        List<JsonObject> pages = savedPages();
        Map<String, JsonObject> pageOf = new HashMap<>(); // by the id of a run it started
        pages.forEach(page -> runIds(page).forEach(id -> pageOf.put(id, page)));
        Set<JsonObject> listed = Collections.newSetFromMap(new IdentityHashMap<>());
        List<JsonObject> entries = new ArrayList<>();
        for (Path p : logs) {
            if (entries.size() == 30) break;
            JsonObject page = pageOf.get(runId(p));
            boolean workflow = page != null && (runIds(page).size() > 1
                    || page.getAsJsonArray("lines").asList().stream().anyMatch(l -> l.getAsString().startsWith("FLOW ")));
            if (workflow) {
                if (!listed.add(page)) continue;
                List<JsonObject> parts = new ArrayList<>();
                for (Path step : logs.reversed()) if (pageOf.get(runId(step)) == page) parts.add(summary(step));
                entries.add(together(page, parts));
            } else {
                JsonObject run = summary(p);
                if (page != null) run.addProperty("page", VisionAgent.str(page, "id"));
                entries.add(run);
            }
        }
        // Saved pages with no step log to go with them: web runs, and runs stopped before a step began.
        for (JsonObject page : pages)
            if (runIds(page).isEmpty()) entries.add(pageOnly(page));
        entries.sort(Comparator.comparing((JsonObject e) -> VisionAgent.str(e, "id")).reversed());
        JsonArray runs = new JsonArray();
        entries.stream().limit(30).forEach(runs::add);
        JsonObject out = new JsonObject();
        out.add("runs", runs);
        return out;
    }

    /**
     * The model's view of one history entry, asked for on the History page. It reads what the run's log says, not the
     * pictures, and is kept in the run folder so that asking once is enough.
     */
    static JsonObject feedback(JsonObject in) throws Exception {
        List<Path> logs = new ArrayList<>();
        for (JsonElement e : in.getAsJsonArray("ids")) {
            String id = e.getAsString();
            if (!id.matches("[0-9-]+")) throw new IllegalArgumentException("no such run");
            for (String root : new String[] {".ta-profile/vision-runs", "target/vision-agent"}) {
                Path log = Path.of(root, "hybrid-" + id, "run.log");
                if (Files.exists(log)) {
                    logs.add(log);
                    break;
                }
            }
        }
        // The end of what the Run page showed: all there is for a web run, or one that failed before its step log.
        List<String> seen = !in.has("seen") ? List.of() : in.getAsJsonArray("seen").asList().stream().map(JsonElement::getAsString)
                .filter(l -> !l.isBlank() && !l.matches("(SLF4J|WARNING:|[A-Z_]*FIELDS |WINDOW |FLOW |OUTCOME |FUNCTIONS |FAILURE |FORMS_PID |CHOICES ).*")).toList();
        if (logs.isEmpty() && seen.isEmpty()) throw new IllegalArgumentException("This run has nothing to give feedback on.");
        Path kept = logs.isEmpty() ? null : logs.getFirst().resolveSibling("feedback.json");
        if (kept != null && !VisionAgent.str(in, "again").equals("true") && Files.exists(kept))
            return JsonParser.parseString(Files.readString(kept)).getAsJsonObject();
        synchronized (AgentGui.class) {
            if (busy) throw new IllegalStateException("A run is going. Ask when it has ended, so that the model is not shared.");
        }
        StringBuilder said = new StringBuilder();
        for (int i = 0; i < logs.size(); i++) {
            JsonObject run = summary(logs.get(i));
            for (String unused : new String[] {"shots", "video", "videoBytes", "file", "id"}) run.remove(unused);
            said.append("\nRun ").append(i + 1).append(" of ").append(logs.size()).append(": ").append(run).append('\n');
            Files.readAllLines(logs.get(i)).stream()
                    .filter(l -> l.matches("\\s*(QUESTION|ANSWER|RUN FAILED|STOPPED|NOT ASKED|differs|not checked|\\[VISION).*"))
                    .limit(30).forEach(l -> said.append(l).append('\n'));
        }
        if (!seen.isEmpty()) {
            said.append("\nThe end of the activity log, which says how it ended:\n");
            seen.subList(Math.max(0, seen.size() - 60), seen.size()).forEach(l -> said.append(l).append('\n'));
        }
        JsonObject s = Schema.text();
        JsonObject out = VisionAgent.json(VisionAgent.chat(
                "You review the record of an automated test run in Oracle Forms for the person who ran it. Times are in seconds; "
                        + "\"waiting\" is the part spent waiting for Forms. Use only what the record says and never invent a cause. "
                        + "A \"differs\" line means a picture of the field was read as other text: it can be the picture reading that is wrong, "
                        + "so say the value needs checking, not that it was entered wrongly. Be brief and plain. Leave problems empty when there were none.",
                said + "\nReply with ONLY JSON {\"verdict\":\"two sentences on how the run went\","
                        + "\"problems\":[\"what failed, was not confirmed or was unusually slow\"],\"suggestions\":[\"at most three\"]}",
                null, Schema.object("verdict", s, "problems", Schema.list(s), "suggestions", Schema.list(s))));
        out.addProperty("model", VisionAgent.model);
        if (kept != null) Files.writeString(kept, out.toString());
        return out;
    }

    static String runId(Path log) {
        return log.getParent().getFileName().toString().substring(7);
    }

    static List<JsonObject> savedPages() throws IOException {
        List<JsonObject> pages = new ArrayList<>();
        if (!Files.isDirectory(PAGES)) return pages;
        try (var files = Files.newDirectoryStream(PAGES, "*.json")) {
            for (Path f : files) {
                JsonObject page = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
                if (page.has("lines")) pages.add(page);
            }
        }
        return pages;
    }

    /** The step runs a saved page started. */
    static List<String> runIds(JsonObject page) {
        return page.getAsJsonArray("lines").asList().stream().map(JsonElement::getAsString)
                .filter(l -> l.startsWith("RUN_ID ")).map(l -> l.substring(7)).toList();
    }

    /** A saved page as a history entry of its own: it has no step times, pictures or log file. */
    static JsonObject pageOnly(JsonObject page) {
        JsonObject out = new JsonObject();
        String id = VisionAgent.str(page, "id");
        out.addProperty("id", id);
        out.addProperty("page", id);
        out.addProperty("task", VisionAgent.str(page, "form"));
        String result = "did not finish";
        for (JsonElement e : page.getAsJsonArray("lines")) {
            String line = e.getAsString();
            if (line.equals("All steps done.") || line.equals("WORKFLOW complete.")) result = "completed";
            else if (line.matches("(RUN FAILED|STOPPED|Stopped|Stopping|WORKFLOW stopped).*")) result = line;
        }
        out.addProperty("result", result);
        out.addProperty("file", "");
        for (String empty : new String[] {"steps", "numbers", "shots", "video"}) out.add(empty, new JsonArray());
        return out;
    }

    /** A workflow as one run: its totals, what it created, and each step's run under it. */
    static JsonObject together(JsonObject page, List<JsonObject> parts) {
        JsonObject out = new JsonObject();
        out.addProperty("id", VisionAgent.str(parts.getFirst(), "id"));
        out.addProperty("page", VisionAgent.str(page, "id"));
        out.addProperty("task", "Workflow " + VisionAgent.str(page, "form") + " | " + VisionAgent.str(page, "mode"));
        // How the workflow ended, which may be after its last step's run did.
        String result = "did not finish";
        for (JsonElement e : page.getAsJsonArray("lines")) {
            String line = e.getAsString();
            if (line.equals("WORKFLOW complete.")) result = "completed";
            else if (line.matches("(RUN FAILED|STOPPED|Stopped|Stopping|WORKFLOW stopped).*")) result = line;
        }
        out.addProperty("result", result);
        for (String sum : new String[] {"total", "waiting", "reviews"})
            out.addProperty(sum, parts.stream().filter(p -> p.has(sum)).mapToDouble(p -> p.get(sum).getAsDouble()).sum());
        List<String> all = parts.stream().flatMap(p -> p.getAsJsonArray("numbers").asList().stream()).map(JsonElement::getAsString).distinct().toList();
        JsonArray numbers = new JsonArray();
        // "from requisition number 5" adds nothing when the step that made it says so too.
        all.stream().filter(n -> !n.startsWith("from ")
                || all.stream().noneMatch(o -> !o.startsWith("from ") && o.contains(" " + n.substring(n.lastIndexOf(' ') + 1)))).forEach(numbers::add);
        out.add("numbers", numbers);
        JsonArray steps = new JsonArray();
        parts.forEach(steps::add);
        out.add("parts", steps);
        return out;
    }

    // What a run created: the number after saving, a number a step read, and how its approval ended.
    static final Pattern SAVED = Pattern.compile("^   saved, Number (.+)$"), READ = Pattern.compile("^   (.+?) = \"(.+)\"$"),
            APPROVAL = Pattern.compile("^(.+?) (\\S*): (APPROVED|approval NOT confirmed)\\b.*$"),
            GIVEN = Pattern.compile("(?:^Request: |; )([^;=]+ number) = ([^;]+)"); // a number the run started from

    /** One screenshot of a run, named as in its log's SHOT line. No other file can be asked for. */
    static JsonObject shot(String file) throws IOException {
        if (!file.matches("hybrid-[0-9-]+/(s[0-9]+\\.png|video/[0-9]+\\.jpg)")) throw new IllegalArgumentException("no such screenshot");
        Path path = Path.of(".ta-profile/vision-runs").resolve(file);
        JsonObject out = new JsonObject();
        out.addProperty("image", (file.endsWith(".jpg") ? "data:image/jpeg;base64," : "data:image/png;base64,") + Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
        return out;
    }

    static JsonObject summary(Path log) throws IOException {
        JsonObject out = new JsonObject();
        out.addProperty("id", log.getParent().getFileName().toString().substring(7));
        out.addProperty("file", log.toString());
        out.addProperty("result", "did not finish");
        JsonArray steps = new JsonArray();
        boolean repeated = false; // the steps are listed again at the end of the log
        JsonArray shots = new JsonArray();
        JsonArray reviewList = new JsonArray(); // the lines as written: the page reads and colors them
        Map<String, String> numbers = new LinkedHashMap<>(); // by number: a later line says more about the same one
        for (String line : Files.readAllLines(log)) {
            Matcher m = STEP.matcher(line);
            if (line.startsWith("Who did each step")) repeated = true;
            else if (line.startsWith("SHOT ")) shots.add(line.substring(5));
            else if (line.startsWith("[MODEL REVIEW ")) reviewList.add(line);
            else if (m.matches() && !repeated) {
                JsonObject s = new JsonObject();
                s.addProperty("what", m.group(2));
                s.addProperty("ok", m.group(3).equals("ok"));
                s.addProperty("vision", !m.group(1).equals("AGENT"));
                number(s, "seconds", m.group(4), "ok, ([\\d.]+) s|, ([\\d.]+) s");
                number(s, "waiting", m.group(4), "([\\d.]+) s waiting for Forms");
                if (m.group(5) != null) s.addProperty("how", m.group(5));
                steps.add(s);
            } else if (line.startsWith("Request: ")) {
                for (m = GIVEN.matcher(line); m.find(); ) numbers.put(m.group(2), "from " + m.group(1) + " " + m.group(2));
            } else if ((m = SAVED.matcher(line)).matches()) numbers.put(m.group(1), "Number " + m.group(1) + ", saved");
            else if ((m = READ.matcher(line)).matches()) numbers.put(m.group(2), m.group(1) + " " + m.group(2));
            else if ((m = APPROVAL.matcher(line)).matches()) numbers.put(m.group(2), m.group(1) + " " + m.group(2)
                    + (m.group(3).equals("APPROVED") ? ", approved" : ", approval NOT confirmed"));
            else if (line.startsWith("Task: ")) out.addProperty("task", line.substring(6));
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
        JsonArray video = new JsonArray();
        for (var frame : Video.frames(log.resolveSibling("video"))) video.add(frame.getName());
        out.add("video", video);
        out.addProperty("videoBytes", Video.size(log.resolveSibling("video")));
        out.add("shots", shots);
        out.add("reviewList", reviewList);
        JsonArray created = new JsonArray();
        numbers.values().forEach(created::add);
        out.add("numbers", created);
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
        try (var lines = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            return read(lines);
        } catch (IOException e) {
            synchronized (AgentGui.class) {
                log.add("lost the agent's output: " + e.getMessage());
            }
            return null;
        }
    }

    /** Copies a program's output to the log until it ends, or until it says a workflow step has ended. */
    static String read(BufferedReader lines) {
        String opened = null;
        try {
            for (String line; (line = lines.readLine()) != null && !line.equals("STEP END"); ) {
                if (line.startsWith("FORMS_PID ")) opened = line.substring(10).trim();
                synchronized (AgentGui.class) {
                    // A question can run over several lines; it lasts until its answer is logged.
                    if (line.startsWith("CHOICES ")) choices = JsonParser.parseString(line.substring(8)).getAsJsonArray();
                    else if (line.startsWith("QUESTION: ")) question = line.substring(10);
                    else if (line.startsWith("ANSWER: ")) {
                        question = null;
                        choices = null;
                    }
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
            if (line.equals("stop")) Flow.stopped = true; // also between the steps of a workflow
            if (busy && run != null && !run.isAlive() && line.equals("stop")) return new JsonObject();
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
        // The window names are cached; the refresh button has them read again, never beside a run.
        if (in.has("rescan") && !working) {
            synchronized (titles) {
                titles.clear();
            }
        }
        out.add("sessions", sessions(working));
        out.addProperty("model", VisionAgent.model);
        JsonObject forms = new JsonObject();
        dictionaries().forEach(forms::add);
        out.add("forms", forms);
        out.add("navigation", Names.saved());
        synchronized (AgentGui.class) {
            boolean running = busy;
            out.addProperty("running", running);
            out.addProperty("run", runNumber);
            out.addProperty("question", running ? question : null);
            out.add("choices", running && question != null ? choices : null);
            int from = in.has("run") && in.get("run").getAsInt() == runNumber ? in.get("from").getAsInt() : 0;
            JsonArray lines = new JsonArray();
            log.subList(Math.min(from, log.size()), log.size()).forEach(lines::add);
            out.add("lines", lines);
            out.addProperty("from", from);
        }
        return out;
    }
}
