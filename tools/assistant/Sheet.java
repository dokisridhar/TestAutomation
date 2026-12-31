import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one format every skill is read and edited in, whether it works in Forms, on the web pages or is a workflow:
 * a few "Name: value" lines, then Fields, Steps and Results. Skills are stored as JSON (see Store); this turns that
 * into the sheet and back. Step lines use the same wording as the procedures in the shared notes (Procedures.java).
 *
 * <pre>
 * Skill: create a purchase requisition
 * Application: Forms
 * Responsibility: Purchasing, Vision Operations (USA)
 * Menu: Requisitions > Requisitions
 * Function: Requisitions
 *
 * Fields
 * - description: "Description"
 * - line item: "Item", required, on tab "Line Items", also "part", "product"
 *
 * Steps
 * 1. fill the fields
 * 2. click "Find"
 *
 * Results
 * - revision: "Rev" shown as "Revision"
 * </pre>
 */
final class Sheet {
    static final String FILL = "fill the fields";
    /** What a page field may also say, and the words a sheet says it with. */
    static final Map<String, String> PAGE = new LinkedHashMap<>(Map.of("then", "then", "expand", "expand",
            "cursor", "cursor in", "cursorTab", "cursor tab", "rowBy", "row by",
            "answer", "answer", "done", "done when"));

    static final String QUOTED = "\"([^\"]*)\"";

    /** The "Name: value" lines, in the order they are written: the sheet's name and the setting it is. */
    static final String[][] SETTINGS = {
            {"Skill", "about"}, {"Application", "app"}, {"Responsibility", "responsibility"}, {"Menu", "menu"},
            {"Function", "function"}, {"Window", "window"}, {"Creates", "record"}, {"Number field", "number"},
            {"Can be approved", "approve"}, {"As recorded", "asRecorded"}, {"Pictures", "pictures"}, {"Procedures", "needs"}, {"Give at least one of", "requireOne"}};

    // ---- to text ----

    static String write(JsonObject skill) {
        boolean web = text(skill, "app").equals("web"), flow = skill.has("parts");
        StringBuilder out = new StringBuilder();
        for (String[] setting : SETTINGS) {
            String name = setting[0], key = setting[1], value;
            if (key.equals("app")) value = flow ? "Workflow" : web ? "Web" : "Forms";
            else if (!skill.has(key)) continue;
            else if (key.equals("approve")) value = text(skill, key).equals("true") ? "yes" : "no";
            else if (skill.get(key).isJsonArray()) {
                List<String> all = new ArrayList<>();
                skill.getAsJsonArray(key).forEach(e -> all.add(e.getAsString()));
                value = all.isEmpty() && key.equals("pictures") ? "none" : String.join(", ", all);
            } else value = text(skill, key);
            out.append(name).append(": ").append(value).append('\n');
        }
        if (flow) {
            out.append("\nSteps\n");
            JsonArray parts = skill.getAsJsonArray("parts");
            for (int i = 0; i < parts.size(); i++) {
                JsonObject part = parts.get(i).getAsJsonObject();
                String runs = text(part, "skill");
                out.append(i + 1).append(". run ").append(Ids.qualify(runs, Files.exists(Store.HOME.resolve("workflows/" + runs + ".json"))));
                if (part.has("end")) out.append(text(part, "end").equals("save") ? ", save only" : ", save and approve");
                if (part.has("wait")) out.append(", then wait ").append(text(part, "wait")).append(" seconds");
                out.append('\n');
                if (part.has("pass")) for (JsonElement p : part.getAsJsonArray("pass"))
                    out.append("   - take ").append(text(p.getAsJsonObject(), "from")).append(" into ").append(text(p.getAsJsonObject(), "to")).append('\n');
            }
            return out.toString();
        }
        out.append("\nFields\n");
        for (String block : new String[] {"header", "line"}) if (skill.has(block))
            for (var field : skill.getAsJsonObject(block).entrySet()) {
                JsonObject f = field.getValue().getAsJsonObject();
                out.append("- ").append(block.equals("line") ? "line " : "").append(field.getKey()).append(": \"")
                        .append(f.has("label") ? text(f, "label") : text(f, "title")).append('"');
                if (f.has("label") && !text(f, "title").equals(text(f, "label"))) out.append(", shown as \"").append(text(f, "title")).append('"');
                if (text(f, "required").equals("true")) out.append(", required");
                if (f.has("type")) out.append(", ").append(text(f, "type"));
                if (f.has("window")) out.append(", in window \"").append(text(f, "window")).append('"');
                if (f.has("tab")) out.append(", on tab \"").append(text(f, "tab")).append('"');
                for (var p : PAGE.entrySet()) if (f.has(p.getKey())) out.append(", ").append(p.getValue()).append(" \"").append(text(f, p.getKey())).append('"');
                if (text(f, "current").equals("true")) out.append(", on the current line");
                if (f.has("aliases") && !f.getAsJsonArray("aliases").isEmpty()) {
                    List<String> also = new ArrayList<>();
                    f.getAsJsonArray("aliases").forEach(a -> also.add("\"" + a.getAsString() + "\""));
                    out.append(", also ").append(String.join(", ", also));
                }
                out.append('\n');
            }
        out.append("\nSteps\n");
        List<String> steps = new ArrayList<>();
        if (web) list(skill, "steps").forEach(s -> steps.add(line(s, true)));
        else {
            list(skill, "before").forEach(s -> steps.add(line(s, false)));
            steps.add(FILL);
            list(skill, "after").forEach(s -> steps.add(line(s, false)));
        }
        for (int i = 0; i < steps.size(); i++) out.append(i + 1).append(". ").append(steps.get(i)).append('\n');
        if (skill.has("outputs")) {
            out.append("\nResults\n");
            for (JsonElement e : skill.getAsJsonArray("outputs")) {
                JsonObject o = e.getAsJsonObject();
                out.append("- ").append(text(o, "name")).append(": \"").append(text(o, "field")).append("\" shown as \"").append(text(o, "title")).append("\"\n");
            }
        }
        return out.toString();
    }

    static List<JsonObject> list(JsonObject skill, String key) {
        List<JsonObject> all = new ArrayList<>();
        if (skill.has(key)) skill.getAsJsonArray(key).forEach(e -> all.add(e.getAsJsonObject()));
        return all;
    }

    /** A step as a sentence; the reverse of Procedures.action. */
    static String line(JsonObject s, boolean web) {
        String target = text(s, "target"), field = text(s, "field"), name = text(s, "name"), value = text(s, "value");
        String v = value.matches("\\{\\w+\\}") ? value : "\"" + value + "\"";
        String line = switch (text(s, "op")) {
            case "click", "select" -> "click \"" + target + "\"";
            case "set", "enter" -> "set \"" + field + "\"" + (text(s, "line").matches("[1-9]\\d*") ? " on line " + text(s, "line") : "") + " to " + v;
            case "pointer" -> text(s, "gesture").equals("drag")
                    ? "drag from " + text(s, "x") + "," + text(s, "y") + " to " + text(s, "toX") + "," + text(s, "toY")
                    : (text(s, "gesture").equals("click") ? "" : text(s, "gesture") + " ") + "click at " + text(s, "x") + "," + text(s, "y");
            case "scroll" -> "scroll " + text(s, "direction") + " " + text(s, "notches") + " at " + text(s, "x") + "," + text(s, "y");
            case "clear" -> "clear \"" + field + "\"";
            case "choose" -> "choose " + v + " in \"" + field + "\"";
            case "expect" -> "wait for \"" + target + "\"";
            case "report" -> "read the page";
            case "open-result" -> "open the result for " + v;
            case "wait" -> "wait " + text(s, "seconds") + " seconds";
            case "key" -> "press " + text(s, "key");
            case "menu" -> "menu \"" + text(s, "path") + "\"";
            case "open" -> "open \"" + name + "\"" + (s.has("window") ? " showing \"" + text(s, "window") + "\"" : "");
            case "function" -> "open \"" + name + "\"";
            case "pick" -> "pick " + v + " if a list opens";
            case "picture" -> name.isEmpty() ? "take a picture" : "take a picture \"" + name + "\"";
            case "upload" -> "upload " + v + (text(s, "from").isEmpty() ? "" : " from \"" + text(s, "from") + "\"")
                    + (text(s, "button").isEmpty() ? "" : " and click \"" + text(s, "button") + "\"")
                    + (text(s, "answer").isEmpty() ? "" : " and answer \"" + text(s, "answer") + "\"");
            case "selectall" -> "select all lines of \"" + text(s, "window") + "\"";
            case "read" -> "read \"" + field + "\"";
            case "ask" -> "ask \"" + text(s, "question") + "\"";
            case "responsibility" -> "switch responsibility to \"" + name + "\"";
            default -> text(s, "op");
        };
        if (text(s, "opens").startsWith("page")) line += " and view its page" + (text(s, "opens").equals("page") ? "" : ", then close it");
        return text(s, "commit").equals("true") ? line + " and create the record" : line;
    }

    // ---- from text ----

    static JsonObject read(String sheet) {
        JsonObject skill = new JsonObject(), header = new JsonObject(), lines = new JsonObject();
        JsonArray steps = new JsonArray(), before = new JsonArray(), after = new JsonArray(), outputs = new JsonArray(), parts = new JsonArray();
        String section = "";
        boolean web = false, flow = false, filled = false;
        int n = 0;
        for (String raw : sheet.split("\n")) {
            n++;
            String line = raw.strip();
            if (line.isEmpty()) continue;
            if (line.matches("(?i)(Fields|Steps|Results)")) {
                section = line.toLowerCase();
                continue;
            }
            Matcher m;
            if (section.isEmpty()) {
                int at = line.indexOf(':');
                String name = at < 0 ? line : line.substring(0, at).strip(), value = at < 0 ? "" : line.substring(at + 1).strip();
                String key = Arrays.stream(SETTINGS).filter(s -> s[0].equalsIgnoreCase(name)).map(s -> s[1]).findFirst()
                        .orElseThrow(() -> wrong(sheet, line, "there is no setting called \"" + name + "\""));
                if (key.equals("app")) {
                    web = value.equalsIgnoreCase("web");
                    flow = value.equalsIgnoreCase("workflow");
                    if (!web && !flow && !value.equalsIgnoreCase("forms")) throw wrong(sheet, line, "Application is Forms, Web or Workflow");
                    if (web) skill.addProperty("app", "web");
                } else if (value.isEmpty()) continue;
                else if (key.equals("approve")) skill.addProperty(key, value.equalsIgnoreCase("yes"));
                else if (key.equals("pictures")) {
                    JsonArray kinds = new JsonArray();
                    if (!value.equalsIgnoreCase("none")) for (String one : value.split(",")) {
                        String kind = one.strip().toLowerCase();
                        if (!Shots.KINDS.contains(kind))
                            throw wrong(sheet, line, "Pictures is none, or any of " + String.join(", ", Shots.KINDS));
                        kinds.add(kind);
                    }
                    skill.add(key, kinds);
                } else if (key.equals("needs") || key.equals("requireOne")) {
                    JsonArray all = new JsonArray();
                    for (String one : value.split(",")) all.add(one.strip());
                    skill.add(key, all);
                } else skill.addProperty(key, value);
            } else if (section.equals("fields")) {
                if ((m = Pattern.compile("-\\s*(line )?([A-Za-z0-9_]+):\\s*" + QUOTED + "(.*)").matcher(line)).matches()) {
                    JsonObject f = new JsonObject();
                    String label = m.group(3), rest = m.group(4);
                    f.addProperty("title", label);
                    if (!web) f.addProperty("label", label);
                    int also = rest.indexOf(", also ");
                    JsonArray aliases = new JsonArray();
                    if (also >= 0) {
                        Matcher q = Pattern.compile(QUOTED).matcher(rest.substring(also));
                        while (q.find()) aliases.add(q.group(1));
                        rest = rest.substring(0, also);
                    }
                    Matcher shown = Pattern.compile(",\\s*shown as " + QUOTED).matcher(rest);
                    if (shown.find()) {
                        f.addProperty("title", shown.group(1));
                        rest = shown.replaceFirst("");
                    }
                    Matcher in = Pattern.compile(",\\s*in window " + QUOTED).matcher(rest);
                    if (in.find()) {
                        f.addProperty("window", in.group(1));
                        rest = in.replaceFirst("");
                    }
                    Matcher tab = Pattern.compile(",\\s*on tab " + QUOTED).matcher(rest);
                    if (tab.find()) {
                        f.addProperty("tab", tab.group(1));
                        rest = tab.replaceFirst("");
                    }
                    for (var p : PAGE.entrySet()) {
                        Matcher of = Pattern.compile(",\\s*" + p.getValue() + "\\s+" + QUOTED).matcher(rest);
                        if (of.find()) {
                            f.addProperty(p.getKey(), of.group(1));
                            rest = of.replaceFirst("");
                        }
                    }
                    for (String word : rest.split(",")) switch (word.strip().toLowerCase()) {
                        case "" -> {}
                        case "required" -> f.addProperty("required", true);
                        case "number", "date", "text", "page", "button" -> f.addProperty("type", word.strip().toLowerCase());
                        case "on the current line" -> f.addProperty("current", true);
                        default -> throw wrong(sheet, line, "\"" + word.strip() + "\" is not something a field can say");
                    }
                    f.add("aliases", aliases);
                    (m.group(1) == null ? header : lines).add(m.group(2), f);
                } else throw wrong(sheet, line, "a field is written - name: \"Label on screen\", required, number, also \"other words\"");
            } else if (section.equals("results")) {
                if (!(m = Pattern.compile("-\\s*([A-Za-z0-9_]+):\\s*" + QUOTED + "(?:\\s+shown as " + QUOTED + ")?").matcher(line)).matches())
                    throw wrong(sheet, line, "a result is written - name: \"Field on screen\" shown as \"Title\"");
                outputs.add(Procedures.step("name", m.group(1), "title", m.group(3) == null ? m.group(2) : m.group(3), "field", m.group(2)));
            } else if (flow) {
                if ((m = Pattern.compile("(?i)\\d+\\.\\s*run ((?:skill:|workflow:)?[a-z0-9-]+)(.*)").matcher(line)).matches()) {
                    JsonObject part = Procedures.step("skill", Ids.local(m.group(1)));
                    for (String word : m.group(2).split(",")) {
                        String w = word.strip().toLowerCase().replaceFirst("\\.$", "");
                        Matcher wait = Pattern.compile("(?:then )?wait (\\d{1,3}) seconds?").matcher(w);
                        if (wait.matches()) part.addProperty("wait", Integer.parseInt(wait.group(1)));
                        else if (w.equals("save only")) part.addProperty("end", "save");
                        else if (w.equals("save and approve")) part.addProperty("end", "approve");
                        else if (!w.isEmpty()) throw wrong(sheet, line, "after the skill's name write save only, save and approve, or then wait 20 seconds");
                    }
                    parts.add(part);
                } else if (!parts.isEmpty() && (m = Pattern.compile("(?i)-\\s*take (\\S+) into (\\S+)").matcher(line)).matches()) {
                    JsonObject part = parts.get(parts.size() - 1).getAsJsonObject();
                    if (!part.has("pass")) part.add("pass", new JsonArray());
                    part.getAsJsonArray("pass").add(Procedures.step("from", m.group(1), "to", m.group(2)));
                } else throw wrong(sheet, line, "a workflow step is written 1. run skill-name, then below it - take 1.number into header.name");
            } else {
                String sentence = line.replaceFirst("^(\\d+\\.|-)\\s*", "");
                if (!web && sentence.replaceFirst("\\.$", "").equalsIgnoreCase(FILL)) {
                    filled = true;
                    continue;
                }
                JsonObject s = Procedures.action(sentence, web);
                if (s == null) throw wrong(sheet, line, "the program does not understand this step");
                (web ? steps : filled ? after : before).add(s);
            }
        }
        if (flow) {
            skill.add("parts", parts);
            return skill;
        }
        skill.add("header", header);
        skill.add("line", lines);
        // Without "fill the fields" the steps are what follows the filling.
        if (!web && !filled) {
            after = before;
            before = new JsonArray();
        }
        if (web) skill.add("steps", steps);
        else {
            if (!before.isEmpty()) skill.add("before", before);
            if (!after.isEmpty()) skill.add("after", after);
        }
        if (!outputs.isEmpty()) skill.add("outputs", outputs);
        return skill;
    }

    static IllegalArgumentException wrong(String sheet, String line, String why) {
        int n = Arrays.asList(sheet.split("\n")).stream().map(String::strip).toList().indexOf(line) + 1;
        return new IllegalArgumentException("Line " + n + " (" + line + "): " + why + ".");
    }

    static String text(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }
}
