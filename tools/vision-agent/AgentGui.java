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
                "username", config.get("app.username", ""), "responsibility", "Purchasing, Vision Operations (USA)",
                "menu", "Requisitions > Requisitions");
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

    /** {} lists them; {"save": {name, text, values}} adds or replaces one by name; {"remove": name} deletes one. */
    static synchronized JsonObject samples(JsonObject in) throws Exception {
        Path file = HOME.resolve("samples.json");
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
                    String of = VisionAgent.str(save, "form");
                    sample.addProperty("form", Ids.qualify(of, dictionary(of).has("parts")));
                    sample.add("values", clean(dictionary(VisionAgent.str(save, "form")), save.getAsJsonObject("values")));
                }
                next.add(sample);
            }
            all = next;
            Files.writeString(file, new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(all) + "\n");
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
                        .append(", also called ").append(f.getAsJsonObject().get("aliases")).append('\n'));
        });
        long since = System.currentTimeMillis();
        JsonObject r = VisionAgent.json(VisionAgent.chat(
                "You read a request, decide which one of the known tasks it is, and pick out its values.\nKnown tasks:" + tasks
                        + "A task fits only when it does the same thing to the same kind of record: a purchase order is not a requisition. "
                        + "When none fits, answer \"none\"; never pick the nearest one. "
                        + "A name starting workflow: is a chain of documents and one starting skill: is a single one. "
                        + "When the request asks for a chain of documents, pick the workflow that covers the whole chain.\n"
                        + "Today is " + LocalDate.now() + ". Write dates as DD-MON-YYYY, for example 05-JAN-2027. Write numbers as digits.\n"
                        + "Copy values exactly as the person wrote them. Never invent, guess or complete a value: leave it out instead.",
                "Request:\n" + text + "\nReply with ONLY JSON {\"task\":\"a known task name or none\","
                        + "\"function\":\"the Oracle Forms function that does this request, for example Purchase Orders\","
                        + "\"header\":{},\"lines\":[{}],\"other\":[\"each detail of the request that no value name covers\"]} "
                        + "using only that task's value names, without the header. and line. prefixes. \"other\" is empty when all is covered.", null, true));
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

    /** The values of a combined skill, step by step; a field filled from an earlier step is not asked for. */
    static JsonObject partValues(String text, JsonObject form) throws Exception {
        StringBuilder names = new StringBuilder();
        JsonArray parts = form.getAsJsonArray("parts");
        for (int i = 0; i < parts.size(); i++) {
            JsonObject part = parts.get(i).getAsJsonObject(), skill = dictionary(VisionAgent.str(part, "skill"));
            names.append("\nStep ").append(i + 1).append(" (").append(Ids.qualify(VisionAgent.str(part, "skill"), false)).append("): ").append(VisionAgent.str(skill, "about")).append(". Value names:\n");
            for (String block : new String[] {"header", "line"})
                for (var f : skill.getAsJsonObject(block).entrySet())
                    if (passes(part).stream().noneMatch(p -> VisionAgent.str(p, "to").equals(block + "." + f.getKey())))
                        names.append(block).append('.').append(f.getKey()).append(" - ").append(VisionAgent.str(f.getValue().getAsJsonObject(), "title"))
                                .append(", also called ").append(f.getValue().getAsJsonObject().get("aliases")).append('\n');
        }
        return VisionAgent.json(VisionAgent.chat(
                "You read a request that is carried out in " + parts.size() + " steps and pick out the values of each step.\n" + names
                        + "Today is " + LocalDate.now() + ". Write dates as DD-MON-YYYY, for example 05-JAN-2027. Write numbers as digits.\n"
                        + "Copy values exactly as the person wrote them. Never invent, guess or complete a value: leave it out instead. "
                        + "A value the request gives once, such as the item or the supplier, belongs to every step that has a name for it.",
                "Request:\n" + text + "\nReply with ONLY JSON {\"parts\":[{\"header\":{},\"lines\":[{}]}],"
                        + "\"other\":[\"each detail of the request that no value name covers\"]} with one entry in parts per step, in order, "
                        + "using only that step's value names, without the header. and line. prefixes.", null, true));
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

    static JsonObject plan(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form");
        JsonObject form = dictionary(id), values = clean(form, in.getAsJsonObject("values"));
        String mode = VisionAgent.str(in, "mode");
        if (form.has("parts")) return chainPlan(id, form, values, mode);
        if (app(form).equals("web")) return webPlan(id, form, values);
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
        extra(form, id, "after", steps);
        String record = VisionAgent.str(form, "record"), number = VisionAgent.str(form, "number");
        // A step marked "commit" creates the record itself (AutoCreate), so there is nothing left to save.
        boolean commits = false;
        for (JsonElement s : steps) commits |= VisionAgent.str(s.getAsJsonObject(), "commit").equals("true");
        if (mode.equals("save") || mode.equals("approve")) {
            if (!commits) steps.add(step("op", "save"));
            steps.add(step("op", "read", "field", number, "as", "number", "title", capital(record) + " number"));
            if (form.has("outputs")) for (JsonElement e : form.getAsJsonArray("outputs")) {
                JsonObject output = e.getAsJsonObject();
                steps.add(step("op", "read", "field", VisionAgent.str(output, "field"), "as", VisionAgent.str(output, "name"),
                        "title", VisionAgent.str(output, "title"), "optional", "true"));
            }
            goal.add(commits ? "create the " + record : "save");
        }
        if (mode.equals("approve")) {
            steps.add(step("op", "approve"));
            goal.add("approve");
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
        return out;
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
            String value = VisionAgent.str(values, entry.getKey()), title = VisionAgent.str(field, "title");
            String where = line > 0 ? title + " on line " + line : title;
            if (value.isEmpty()) {
                if (field.has("required")) problems.add(where + " is missing");
                continue;
            }
            boolean later = value.matches("\\{\\w+\\}"); // what an earlier step of a workflow will give
            if (!later && VisionAgent.str(field, "type").equals("date") && !value.matches("(?i)\\d{2}-[a-z]{3}-\\d{4}"))
                problems.add(where + " must look like 05-JAN-2027");
            if (!later && VisionAgent.str(field, "type").equals("number") && !value.matches("\\d+(\\.\\d+)?"))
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
        }
        try {
            dispatch(id, skill, mode, planned, in);
        } finally {
            synchronized (AgentGui.class) {
                pending = null;
            }
        }
        return new JsonObject();
    }

    static void dispatch(String id, JsonObject skill, String mode, JsonObject planned, JsonObject in) throws Exception {
        if (skill.has("parts")) {
            Flow.start(id, skill, clean(skill, in.getAsJsonObject("values")), mode, VisionAgent.str(in, "session"), in,
                    in.has("resume") && in.get("resume").isJsonObject() ? in.getAsJsonObject("resume") : null);
            return;
        }
        override(in, planned);
        override(skill, planned);
        if (app(skill).equals("web")) {
            web(planned);
            return;
        }
        if (VisionAgent.str(in, "unattended").equals("true")) planned.addProperty("unattended", "true");
        if (VisionAgent.str(in, "video").equals("true")) planned.addProperty("video", "true");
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
        return Arrays.stream(first.split(">")).map(String::trim).filter(s -> !s.isEmpty()).toList();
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
        in.getAsJsonArray("fields").forEach(f -> fields.put(VisionAgent.str(f.getAsJsonObject(), "label"), f.getAsJsonObject()));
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
        if (!Files.exists(notes))
            Files.writeString(notes, "# Skill: " + VisionAgent.str(form, "about") + "\n\n## " + (form.has("parts") ? "Combined skill" : VisionAgent.str(form, "function"))
                    + (form.has("parts") ? "\n- Add what a person needs to know about running these together.\n"
                            : app(form).equals("web") ? " page\n- Add what a person needs to know about this page: its names and traps.\n"
                            : " window\n- Add what a person needs to know about this form: field order, traps, what happens on save.\n"));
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
        if (!Store.isShared(id)) out.addProperty("details", Sheet.write(ownFile(id)));
        out.addProperty("notes", Files.exists(notes) ? Files.readString(notes) : "");
        return out;
    }

    static synchronized JsonObject updateSkill(JsonObject in) throws Exception {
        String id = VisionAgent.str(in, "form");
        readSkill(id);
        if (!Store.isShared(id)) {
            JsonObject skill = Sheet.read(VisionAgent.str(in, "details"));
            checkSkill(skill.toString(), id); // before anything is written: one broken file would hide every skill
            write(Store.definition(id), id, skill);
        }
        Files.writeString(Store.notes(id), VisionAgent.str(in, "notes").strip() + "\n");
        return new JsonObject();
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
                    if (!key.matches("title|label|aliases|required|type|current"))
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
        Map<String, String> numbers = new LinkedHashMap<>(); // by number: a later line says more about the same one
        for (String line : Files.readAllLines(log)) {
            Matcher m = STEP.matcher(line);
            if (line.startsWith("Who did each step")) repeated = true;
            else if (line.startsWith("SHOT ")) shots.add(line.substring(5));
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
