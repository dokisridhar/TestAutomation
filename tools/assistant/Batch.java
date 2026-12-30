import com.centroid.testautomation.core.data.DataSheet;
import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * A saved plan run with a data file. A column fills a field of the plan; the fields no column fills keep the plan's
 * values. Rows are grouped into documents, one line per row, and the documents run one after another, each as an
 * ordinary run with its own log and History entry. A column may also give a document's responsibility or menu path, in
 * place of the skill's; an empty cell keeps the skill's. Nothing here is specific to a form: the fields are the skill's.
 */
final class Batch {
    /** The grouping choices besides a column's name: the whole file is one document, or each row is its own. */
    static final String WHOLE = "", EACH = "*";

    /** A field a column can fill. part is -1 outside a workflow; block is "header", "line" or, for where it opens, "nav". */
    record Target(String id, int part, String block, String key, String label, List<String> names) { }

    /** One document: its rows' numbers in the file, and the values its run gets. */
    record Document(String name, List<Integer> rows, JsonObject values) { }

    private static volatile boolean active, stop;
    private static JsonObject shown; // what the page shows of the last file run; guarded by Batch.class
    private static DataSheet sheet; // the file of that run, for its results

    static boolean active() {
        return active;
    }

    static void stop() {
        if (active) stop = true;
    }

    static synchronized JsonObject status() {
        if (shown == null) return null;
        JsonObject out = shown.deepCopy();
        out.addProperty("active", active);
        return out;
    }

    // ------------------------------------------------------------------ fields and columns

    static List<Target> targets(String id, JsonObject base) throws IOException {
        JsonObject form = AgentGui.dictionary(id);
        List<Target> all = new ArrayList<>();
        if (!form.has("parts")) {
            add(all, -1, form, base, Set.of());
            return all;
        }
        JsonArray parts = form.getAsJsonArray("parts");
        for (int i = 0; i < parts.size(); i++) {
            JsonObject part = parts.get(i).getAsJsonObject();
            Set<String> handed = new HashSet<>(); // an earlier step gives these
            for (JsonObject pass : AgentGui.passes(part)) handed.add(Assistant.str(pass, "to"));
            add(all, i, AgentGui.dictionary(Assistant.str(part, "skill")), base.getAsJsonArray("parts").get(i).getAsJsonObject(), handed);
        }
        return all;
    }

    private static void add(List<Target> all, int part, JsonObject skill, JsonObject values, Set<String> handed) {
        String prefix = part < 0 ? "" : part + 1 + ".", step = part < 0 ? "" : "Step " + (part + 1) + ": ";
        for (String block : new String[] {"header", "line"}) {
            Map<String, JsonObject> fields = new LinkedHashMap<>();
            if (skill.has(block)) skill.getAsJsonObject(block).entrySet().forEach(e -> fields.put(e.getKey(), e.getValue().getAsJsonObject()));
            // Fields added to the saved request besides the skill's own, written "+Label".
            JsonObject given = block.equals("header") ? values.getAsJsonObject("header")
                    : values.has("lines") && !values.getAsJsonArray("lines").isEmpty() ? values.getAsJsonArray("lines").get(0).getAsJsonObject() : null;
            if (given != null) given.keySet().stream().filter(k -> k.startsWith("+")).forEach(k -> fields.put(k, new JsonObject()));
            fields.forEach((key, field) -> {
                if (handed.contains(block + "." + key)) return;
                String title = key.startsWith("+") ? key.substring(1) : Assistant.str(field, "title");
                List<String> names = new ArrayList<>(List.of(key.replace("+", ""), title, Assistant.str(field, "label")));
                if (field.has("aliases")) field.getAsJsonArray("aliases").forEach(a -> names.add(a.getAsString()));
                all.add(new Target(prefix + block + "." + key, part, block, key, step + (title.isEmpty() ? key : title)
                        + (block.equals("line") ? " (line)" : ""), names));
            });
        }
        all.add(new Target(prefix + "nav.responsibility", part, "nav", "responsibility", step + "Responsibility",
                List.of("responsibility", "responsibility name")));
        all.add(new Target(prefix + "nav.menu", part, "nav", "menu", step + "Menu path",
                List.of("menu", "menu path", "menu function", "function")));
    }

    private static String plain(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    /** Column name to field, where the names agree: the key, title or label first, then the other words for it. */
    static Map<String, String> suggest(List<String> columns, List<Target> targets) {
        Map<String, String> out = new LinkedHashMap<>();
        Set<String> used = new HashSet<>();
        for (boolean aliases : new boolean[] {false, true})
            for (String column : columns) {
                if (out.containsKey(column)) continue;
                String wanted = plain(column);
                if (wanted.isEmpty()) continue;
                for (Target t : targets) {
                    if (used.contains(t.id()) || t.names().stream().limit(aliases ? t.names().size() : 3).noneMatch(n -> plain(n).equals(wanted))) continue;
                    out.put(column, t.id());
                    used.add(t.id());
                    break;
                }
            }
        return out;
    }

    static String suggestGroup(List<String> columns) {
        return columns.stream().filter(c -> plain(c).contains("group")).findFirst().orElse(WHOLE);
    }

    // ------------------------------------------------------------------ rows to documents

    /** The row numbers (from 0) of each document, in the order the documents first appear. */
    static Map<String, List<Integer>> group(DataSheet data, String by) {
        Map<String, List<Integer>> all = new LinkedHashMap<>();
        int column = by.equals(WHOLE) || by.equals(EACH) ? -1 : data.columns().indexOf(by);
        if (column < 0 && !by.equals(WHOLE) && !by.equals(EACH)) throw new IllegalArgumentException("The file has no column " + by);
        for (int r = 0; r < data.rows().size(); r++) {
            String name = column >= 0 ? data.rows().get(r).get(column).trim() : by.equals(EACH) ? "Row " + (r + 1) : "All rows";
            if (name.isEmpty()) throw new IllegalArgumentException("Data row " + (r + 1) + ": the group column " + by + " is empty");
            all.computeIfAbsent(name, n -> new ArrayList<>()).add(r);
        }
        return all;
    }

    /**
     * One document's values: the saved ones, with the mapped cells put in. A field outside the lines must be the same
     * on every row of the document. Where a column fills a line field, each row is one line, built on the plan's first
     * line; otherwise the plan's lines are kept. An empty cell leaves its field empty.
     */
    static JsonObject values(JsonObject base, List<Target> targets, Map<String, String> mapping, DataSheet data, List<Integer> rows) {
        JsonObject out = base.deepCopy();
        Map<Integer, Map<String, Integer>> lineColumns = new TreeMap<>(); // part -> field -> column
        for (var m : mapping.entrySet()) {
            Target t = targets.stream().filter(x -> x.id().equals(m.getValue())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("The plan has no field " + m.getValue() + ": map it again"));
            int column = data.columns().indexOf(m.getKey());
            if (column < 0) throw new IllegalArgumentException("The file has no column " + m.getKey());
            if (t.block().equals("line")) {
                lineColumns.computeIfAbsent(t.part(), p -> new LinkedHashMap<>()).put(t.key(), column);
                continue;
            }
            String value = data.rows().get(rows.getFirst()).get(column).trim();
            for (int r : rows)
                if (!data.rows().get(r).get(column).trim().equals(value))
                    throw new IllegalArgumentException("Data row " + (r + 1) + ", column " + m.getKey()
                            + " differs within its document, but " + t.label() + " is entered once");
            JsonObject owner = owner(out, t.part());
            if (!t.block().equals("nav")) owner.getAsJsonObject("header").addProperty(t.key(), value);
            else if (!value.isEmpty()) { // an empty cell keeps the skill's
                if (!owner.has("chosen")) owner.add("chosen", new JsonObject());
                owner.getAsJsonObject("chosen").addProperty(t.key(), value);
            }
        }
        lineColumns.forEach((part, fields) -> {
            JsonObject owner = owner(out, part);
            JsonObject first = owner.has("lines") && !owner.getAsJsonArray("lines").isEmpty()
                    ? owner.getAsJsonArray("lines").get(0).getAsJsonObject() : new JsonObject();
            JsonArray lines = new JsonArray();
            for (int r : rows) {
                JsonObject line = first.deepCopy();
                fields.forEach((key, column) -> line.addProperty(key, data.rows().get(r).get(column).trim()));
                lines.add(line);
            }
            owner.add("lines", lines);
        });
        // The saved checks belong to the saved values; the plan puts them back where the values are the same.
        out.remove("expect");
        if (out.has("parts")) out.getAsJsonArray("parts").forEach(p -> p.getAsJsonObject().remove("expect"));
        return out;
    }

    private static JsonObject owner(JsonObject values, int part) {
        return part < 0 ? values : values.getAsJsonArray("parts").get(part).getAsJsonObject();
    }

    // ------------------------------------------------------------------ the request from the page

    private static DataSheet read(JsonObject in) throws IOException {
        String name = Assistant.str(in, "file"), content = Assistant.str(in, "content");
        if (name.isEmpty() || content.isEmpty()) throw new IllegalArgumentException("Choose a data file.");
        return DataSheet.read(name, Base64.getDecoder().decode(content));
    }

    /** The saved plan by name, with its values made ready to run again. */
    private static JsonObject saved(String name) throws Exception {
        JsonObject asked = new JsonObject();
        asked.addProperty("name", name);
        JsonObject found = AgentGui.verified(asked);
        if (!found.has("form")) throw new IllegalStateException("The skill has changed since \"" + name + "\" was verified. Check it again first.");
        for (JsonElement e : AgentGui.savedSamples()) {
            JsonObject s = e.getAsJsonObject();
            if (!Assistant.str(s, "name").equalsIgnoreCase(name)) continue;
            for (String key : new String[] {"responsibility", "menu"}) if (s.has(key)) found.add(key, s.get(key));
        }
        return found;
    }

    private static Map<String, String> mapping(JsonObject in) {
        Map<String, String> out = new LinkedHashMap<>();
        if (in.has("mapping") && in.get("mapping").isJsonObject())
            in.getAsJsonObject("mapping").entrySet().forEach(e -> {
                if (!e.getValue().getAsString().isEmpty()) out.put(e.getKey(), e.getValue().getAsString());
            });
        if (new HashSet<>(out.values()).size() < out.size()) throw new IllegalArgumentException("Two columns fill the same field.");
        return out;
    }

    private static List<Document> documents(JsonObject plan, DataSheet data, Map<String, String> mapping, String by) throws Exception {
        String id = Assistant.str(plan, "form"), name = Assistant.str(plan, "name");
        List<Document> out = new ArrayList<>();
        for (var g : group(data, by).entrySet()) {
            // Asked for each document, so that what is made new for a run is new for each one.
            JsonObject base = AgentGui.clean(AgentGui.dictionary(id), saved(name).getAsJsonObject("values"));
            out.add(new Document(g.getKey(), g.getValue(), values(base, targets(id, base), mapping, data, g.getValue())));
        }
        return out;
    }

    /** A web page is only looked up; it has no run modes. */
    private static String mode(String id, String wanted) throws IOException {
        JsonObject form = AgentGui.dictionary(id);
        if (!form.has("parts") && AgentGui.app(form).equals("web")) return "check";
        if (!wanted.matches("check|fill|save|approve")) throw new IllegalArgumentException("unknown mode " + wanted);
        return wanted;
    }

    private static JsonObject request(JsonObject plan, Document d, String mode) {
        JsonObject out = new JsonObject();
        out.add("form", plan.get("form"));
        out.addProperty("mode", mode);
        JsonObject values = d.values().deepCopy(), chosen = new JsonObject();
        if (values.has("parts")) {
            JsonArray parts = new JsonArray();
            values.getAsJsonArray("parts").forEach(p -> {
                JsonElement own = p.getAsJsonObject().remove("chosen");
                parts.add(own == null ? new JsonObject() : own);
            });
            chosen.add("parts", parts);
        } else if (values.has("chosen")) chosen = values.remove("chosen").getAsJsonObject();
        out.add("values", values);
        out.add("chosen", chosen);
        for (String key : new String[] {"responsibility", "menu"}) if (plan.has(key)) out.add(key, plan.get(key));
        return out;
    }

    private static List<String> problems(JsonObject plan, Document d, String mode) throws Exception {
        List<String> out = new ArrayList<>();
        JsonObject form = AgentGui.dictionary(Assistant.str(plan, "form"));
        if (mode.equals("approve") && !Assistant.str(form, "approve").equals("true")) out.add("Approval is not allowed for this skill.");
        AgentGui.plan(request(plan, d, mode)).getAsJsonArray("problems").forEach(p -> out.add(p.getAsString()));
        return out;
    }

    /** The file as read, the fields it can fill, and each document with what is missing. Nothing is run. */
    static JsonObject preview(JsonObject in) throws Exception {
        JsonObject plan = saved(Assistant.str(in, "name"));
        String id = Assistant.str(plan, "form"), mode = mode(id, Assistant.str(in, "mode"));
        DataSheet data = read(in);
        List<Target> targets = targets(id, AgentGui.clean(AgentGui.dictionary(id), plan.getAsJsonObject("values")));
        // A first look matches by name; after that the person's own choices are used.
        Map<String, String> mapping = in.has("mapping") ? mapping(in) : suggest(data.columns(), targets);
        String by = in.has("group") ? Assistant.str(in, "group") : suggestGroup(data.columns());

        JsonObject out = new JsonObject();
        JsonArray columns = new JsonArray();
        for (int i = 0; i < data.columns().size(); i++) {
            JsonObject c = new JsonObject();
            c.addProperty("name", data.columns().get(i));
            c.addProperty("first", data.rows().getFirst().get(i));
            c.addProperty("field", mapping.getOrDefault(data.columns().get(i), ""));
            columns.add(c);
        }
        out.add("columns", columns);
        JsonArray fields = new JsonArray();
        for (Target t : targets) {
            JsonObject f = new JsonObject();
            f.addProperty("id", t.id());
            f.addProperty("label", t.label());
            fields.add(f);
        }
        out.add("fields", fields);
        out.addProperty("group", by);
        JsonArray documents = new JsonArray();
        try {
            if (mapping.isEmpty()) throw new IllegalArgumentException("Choose the field each column fills.");
            for (Document d : documents(plan, data, mapping, by)) {
                JsonObject o = new JsonObject();
                o.addProperty("name", d.name());
                o.addProperty("rows", numbers(d.rows()));
                JsonArray problems = new JsonArray();
                problems(plan, d, mode).forEach(problems::add);
                o.add("problems", problems);
                String where = String.join("; ", mapping.entrySet().stream().filter(m -> m.getValue().contains("nav.")
                                && !data.rows().get(d.rows().getFirst()).get(data.columns().indexOf(m.getKey())).isBlank())
                        .map(m -> m.getKey() + " = " + data.rows().get(d.rows().getFirst()).get(data.columns().indexOf(m.getKey())))
                        .toList());
                o.addProperty("entered", (where.isEmpty() ? "" : where + "; ") + AgentGui.plan(request(plan, d, mode)).get("goal").getAsString());
                documents.add(o);
            }
        } catch (IllegalArgumentException e) {
            out.addProperty("problem", e.getMessage());
        }
        out.add("documents", documents);
        return out;
    }

    private static String numbers(List<Integer> rows) {
        return String.join(", ", rows.stream().map(r -> String.valueOf(r + 1)).toList());
    }

    // ------------------------------------------------------------------ the run

    static synchronized JsonObject start(JsonObject in) throws Exception {
        synchronized (AgentGui.class) {
            if (AgentGui.busy || active) throw new IllegalStateException("A run is already going.");
        }
        JsonObject plan = saved(Assistant.str(in, "name"));
        String id = Assistant.str(plan, "form"), mode = mode(id, Assistant.str(in, "mode"));
        DataSheet data = read(in);
        List<Document> documents = documents(plan, data, mapping(in), Assistant.str(in, "group"));
        for (Document d : documents) {
            List<String> problems = problems(plan, d, mode);
            if (!problems.isEmpty()) throw new IllegalArgumentException(d.name() + ": " + String.join("; ", problems));
        }
        // The next document closes what the last one left open, and a filled, unsaved form asks to be saved.
        if (mode.equals("fill") && documents.size() > 1 && !Assistant.str(in, "discard").equals("true"))
            throw new IllegalArgumentException("With \"Fill, do not save\" each document is thrown away before the next: "
                    + "tick Discard unsaved changes, or choose a mode that saves.");

        shown = new JsonObject();
        shown.addProperty("id", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        shown.addProperty("plan", Assistant.str(plan, "name"));
        shown.addProperty("file", Assistant.str(in, "file"));
        shown.addProperty("mode", mode);
        JsonArray list = new JsonArray();
        for (Document d : documents) {
            JsonObject o = new JsonObject();
            o.addProperty("name", d.name());
            o.addProperty("rows", numbers(d.rows()));
            o.addProperty("status", "waiting");
            o.addProperty("detail", "");
            list.add(o);
        }
        shown.add("documents", list);
        sheet = data;
        stop = false;
        active = true;
        JsonObject own = in.deepCopy();
        new Thread(() -> {
            try {
                runAll(plan, documents, mode, own);
            } finally {
                synchronized (Batch.class) {
                    for (JsonElement e : shown.getAsJsonArray("documents"))
                        if (e.getAsJsonObject().get("status").getAsString().matches("waiting|running"))
                            e.getAsJsonObject().addProperty("status", "not run");
                    keep();
                }
                active = false;
            }
        }).start();
        return new JsonObject();
    }

    private static void runAll(JsonObject plan, List<Document> documents, String mode, JsonObject own) {
        String session = Assistant.str(own, "session");
        boolean window = false; // a document has run in a Forms window, which the next one has to clear
        int failures = 0;
        for (int i = 0; i < documents.size() && !stop; i++) {
            set(i, "running", "");
            boolean ok = false, saved = false;
            String why = "";
            List<String> outcomes = new ArrayList<>();
            try {
                JsonObject request = request(plan, documents.get(i), mode);
                request.addProperty("session", session);
                for (String key : new String[] {"unattended", "discard", "video"}) if (own.has(key)) request.add(key, own.get(key));
                if (own.has("exit") && i == documents.size() - 1) request.add("exit", own.get("exit")); // once, at the end
                if (window) request.addProperty("fresh", "true");
                AgentGui.start(request);
                while (busy()) Thread.sleep(300);
                List<String> said;
                synchronized (AgentGui.class) {
                    said = List.copyOf(AgentGui.log);
                    if (AgentGui.formsPid != null) {
                        session = AgentGui.formsPid;
                        window = true;
                    }
                }
                ok = AgentGui.finished(said);
                for (String line : said) {
                    if (line.startsWith("COMMIT ")) saved = true;
                    if (line.startsWith("RUN FAILED") || line.startsWith("STOPPED") || line.startsWith("WORKFLOW stopped")) why = line;
                    if (!line.startsWith("OUTCOME ")) continue;
                    JsonObject o = JsonParser.parseString(line.substring(8)).getAsJsonObject();
                    outcomes.add(Assistant.str(o, "title") + " " + Assistant.str(o, "value"));
                }
                if (!ok && why.isEmpty()) why = "The run ended early. See History.";
            } catch (Exception e) {
                why = String.valueOf(e.getMessage());
            }
            String detail = String.join("; ", outcomes);
            if (!ok) detail = (detail.isEmpty() ? "" : detail + ". ") + why + (saved ? " A record was saved: check Forms before running it again." : "");
            set(i, ok ? "done" : "failed", detail);
            failures = ok ? 0 : failures + 1;
            if (failures == 2 && i < documents.size() - 1) {
                synchronized (Batch.class) {
                    shown.addProperty("stopped", "Stopped after two documents failed in a row.");
                }
                return;
            }
        }
    }

    private static boolean busy() {
        synchronized (AgentGui.class) {
            return AgentGui.busy;
        }
    }

    private static synchronized void set(int i, String status, String detail) {
        JsonObject d = shown.getAsJsonArray("documents").get(i).getAsJsonObject();
        d.addProperty("status", status);
        d.addProperty("detail", detail);
        keep();
    }

    // ------------------------------------------------------------------ results

    private static String cell(String value) {
        String safe = value.matches("(?s)[=+\\-@].*") && !value.matches("-?\\d+(\\.\\d+)?") ? "'" + value : value; // not a formula
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    /** One line per row of the file: its document, how that ended, and the row itself. */
    private static String csv() {
        StringBuilder out = new StringBuilder("\uFEFF"); // so that Excel reads it as UTF-8
        List<String> head = new ArrayList<>(List.of("Row", "Document", "Result", "Detail"));
        head.addAll(sheet.columns());
        out.append(String.join(",", head.stream().map(Batch::cell).toList())).append("\r\n");
        for (JsonElement e : shown.getAsJsonArray("documents")) {
            JsonObject d = e.getAsJsonObject();
            for (String number : d.get("rows").getAsString().split(", ")) {
                List<String> row = new ArrayList<>(List.of(number, d.get("name").getAsString(), d.get("status").getAsString(),
                        d.get("detail").getAsString()));
                row.addAll(sheet.rows().get(Integer.parseInt(number) - 1));
                out.append(String.join(",", row.stream().map(Batch::cell).toList())).append("\r\n");
            }
        }
        return out.toString();
    }

    /** Kept as it goes, so that the results outlast a restart. Called under Batch.class. */
    private static void keep() {
        try {
            Path folder = Path.of(".ta-profile/assistant-batches");
            Files.createDirectories(folder);
            Files.writeString(folder.resolve(shown.get("id").getAsString() + ".csv"), csv());
        } catch (IOException e) {
            shown.addProperty("stopped", "The results file could not be written: " + e.getMessage());
        }
    }

    static synchronized JsonObject results() {
        if (shown == null) throw new IllegalStateException("No data file has been run since the assistant was started.");
        JsonObject out = new JsonObject();
        out.addProperty("name", "results-" + shown.get("id").getAsString() + ".csv");
        out.addProperty("csv", csv());
        return out;
    }
}
