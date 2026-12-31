import com.google.gson.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Procedures written in the shared notes (shared/forms.md, shared/web.md) that the program runs by itself before a
 * skill's own steps. The wording is fixed, so that a run never depends on a model's reading of a sentence:
 *
 * <pre>
 * ## Procedures
 * ### Change organization
 * When: the responsibility contains "Inventory"
 * - open "Change Organization"
 * - pick {organization} if a list opens
 * </pre>
 */
final class Procedures {
    record Procedure(String name, String about, String contains, List<JsonObject> steps) {}

    static final Pattern WHEN = Pattern.compile("(?i)When:\\s*(?:the (responsibility|function) contains \"([^\"]+)\"|a skill asks for it)\\.?");
    static final String VALUE = "(\"[^\"]*\"|\\{\\w+\\})";

    /**
     * The wordings a step line can take, each with the step it stands for; null when the line is none of them. The same
     * wording is used in a skill's Steps and in the procedures of the shared notes.
     */
    static JsonObject action(String text, boolean web) {
        String line = text.strip().replaceFirst("\\.$", "");
        Matcher m = match("(?i)(.*?) and create the record", line);
        if (m != null && !web) {
            JsonObject s = action(m.group(1), false);
            if (s != null) s.addProperty("commit", "true");
            return s;
        }
        if (!web && (m = match("(?i)(.*?) and view its page(, then close it)?", line)) != null) {
            JsonObject s = action(m.group(1), false);
            if (s != null) s.addProperty("opens", m.group(2) == null ? "page" : "page-closed");
            return s;
        }
        if (!web && (m = match("(?i)switch responsibility to \"([^\"]+)\"", line)) != null)
            return step("op", "responsibility", "name", m.group(1));
        if ((m = match("(?i)click \"([^\"]+)\"", line)) != null)
            return web ? step("op", "select", "target", m.group(1)) : step("op", "click", "target", m.group(1));
        if ((m = match("(?i)set \"([^\"]+)\"(?: on line (\\d{1,3}))? to " + VALUE, line)) != null) {
            JsonObject s = step("op", web ? "enter" : "set", "field", m.group(1), "value", bare(m.group(3)));
            if (m.group(2) != null && !web) s.addProperty("line", Integer.parseInt(m.group(2)));
            return s;
        }
        if (web) {
            if ((m = match("(?i)choose " + VALUE + " in \"([^\"]+)\"", line)) != null)
                return step("op", "choose", "field", m.group(2), "value", bare(m.group(1)));
            if ((m = match("(?i)wait for \"([^\"]+)\"", line)) != null) return step("op", "expect", "target", m.group(1));
            if ((m = match("(?i)open the result for " + VALUE, line)) != null) return step("op", "open-result", "value", bare(m.group(1)));
            return line.equalsIgnoreCase("read the page") ? step("op", "report") : null;
        }
        if ((m = match("(?i)take a picture(?: \"([^\"]*)\")?", line)) != null)
            return step("op", "picture", "name", m.group(1) == null ? "" : m.group(1));
        if ((m = match("(?i)upload " + VALUE + "(?: from \"([^\"]+)\")?(?: and click \"([^\"]+)\")?(?: and answer \"([^\"]+)\")?", line)) != null)
            return step("op", "upload", "value", bare(m.group(1)), "from", m.group(2) == null ? "" : m.group(2),
                    "button", m.group(3) == null ? "" : m.group(3), "answer", m.group(4) == null ? "" : m.group(4));
        if ((m = match("(?i)clear \"([^\"]+)\"", line)) != null) return step("op", "clear", "field", m.group(1));
        if ((m = match("(?i)wait (\\d{1,3}) seconds?", line)) != null) return step("op", "wait", "seconds", m.group(1));
        if ((m = match("(?i)open \"([^\"]+)\" showing \"([^\"]+)\"", line)) != null)
            return step("op", "open", "name", m.group(1), "window", m.group(2));
        if ((m = match("(?i)open \"([^\"]+)\"", line)) != null) return step("op", "function", "name", m.group(1));
        if ((m = match("(?i)press ([A-Za-z0-9_+]+)", line)) != null) return step("op", "key", "key", m.group(1));
        if ((m = match("(?i)menu \"([^\"]+)\"", line)) != null) return step("op", "menu", "path", m.group(1));
        if ((m = match("(?i)pick " + VALUE + " if a list opens", line)) != null) return step("op", "pick", "value", bare(m.group(1)));
        if ((m = match("(?i)select all lines of \"([^\"]+)\"", line)) != null) return step("op", "selectall", "window", m.group(1));
        if ((m = match("(?i)read \"([^\"]+)\"", line)) != null) return step("op", "read", "field", m.group(1));
        if ((m = match("(?i)(click|double click|right click) at (\\d{1,5}),(\\d{1,5})", line)) != null)
            return step("op", "pointer", "gesture", m.group(1).split(" ")[0].toLowerCase(), "x", m.group(2), "y", m.group(3));
        if ((m = match("(?i)drag from (\\d{1,5}),(\\d{1,5}) to (\\d{1,5}),(\\d{1,5})", line)) != null)
            return step("op", "pointer", "gesture", "drag", "x", m.group(1), "y", m.group(2), "toX", m.group(3), "toY", m.group(4));
        if ((m = match("(?i)scroll (up|down|left|right) (\\d{1,3}) at (\\d{1,5}),(\\d{1,5})", line)) != null)
            return step("op", "scroll", "direction", m.group(1).toLowerCase(), "notches", m.group(2), "x", m.group(3), "y", m.group(4));
        if ((m = match("(?i)ask \"([^\"]+)\"", line)) != null) return step("op", "ask", "question", m.group(1));
        return line.matches("(?i)save|approve") ? step("op", line.toLowerCase()) : null;
    }

    static Matcher match(String pattern, String line) {
        Matcher m = Pattern.compile(pattern).matcher(line);
        return m.matches() ? m : null;
    }

    static String bare(String value) {
        return value.startsWith("\"") ? value.substring(1, value.length() - 1) : value;
    }

    static JsonObject step(String... pairs) {
        JsonObject s = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) s.addProperty(pairs[i], pairs[i + 1]);
        return s;
    }

    /** The procedures of a notes file; what cannot be understood is added to {@code problems}. */
    static List<Procedure> read(String notes, boolean web, List<String> problems) {
        List<Procedure> all = new ArrayList<>();
        boolean inside = false;
        String name = null, about = null, contains = null;
        List<JsonObject> steps = new ArrayList<>();
        boolean when = false;
        for (String raw : (notes + "\n## end").split("\n")) {
            String line = raw.strip();
            if (line.startsWith("#")) {
                if (name != null) {
                    if (!when) problems.add("Procedure \"" + name + "\" has no line starting with When:, so it never runs.");
                    else if (steps.isEmpty()) problems.add("Procedure \"" + name + "\" has no action.");
                    else all.add(new Procedure(name, about, contains, List.copyOf(steps)));
                }
                name = line.startsWith("### ") && inside ? line.substring(4).strip() : null;
                if (line.startsWith("## ") && !line.startsWith("### ")) inside = line.equalsIgnoreCase("## Procedures");
                about = contains = null;
                when = false;
                steps.clear();
            } else if (name != null && !line.isEmpty()) {
                Matcher m = WHEN.matcher(line);
                if (m.matches()) {
                    when = true;
                    about = m.group(1) == null ? null : m.group(1).toLowerCase();
                    contains = m.group(2);
                } else if (line.startsWith("- ")) {
                    JsonObject s = action(line.substring(2), web);
                    if (s == null) problems.add("Procedure \"" + name + "\": the program does not understand \"" + line.substring(2) + "\".");
                    else steps.add(s);
                } else if (line.toLowerCase().startsWith("when")) {
                    problems.add("Procedure \"" + name + "\": write When: the responsibility contains \"...\", "
                            + "When: the function contains \"...\", or When: a skill asks for it.");
                }
            }
        }
        return all;
    }

    /**
     * The steps to run before a skill: procedures whose condition holds, and those the skill names under "needs". Each
     * says where it was written, "shared" (the notes file) and "procedure", for the page to point there.
     */
    static List<JsonObject> before(String notes, boolean web, String responsibility, String function, JsonArray needs) {
        List<String> asked = new ArrayList<>();
        if (needs != null) needs.forEach(n -> asked.add(n.getAsString().toLowerCase()));
        List<JsonObject> out = new ArrayList<>();
        for (Procedure p : read(notes, web, new ArrayList<>())) {
            String of = p.about() == null ? null : p.about().equals("function") ? function : responsibility;
            if (asked.contains(p.name().toLowerCase()) || of != null && of.toLowerCase().contains(p.contains().toLowerCase()))
                p.steps().forEach(s -> {
                    JsonObject copy = s.deepCopy();
                    copy.addProperty("shared", web ? "web" : "forms");
                    copy.addProperty("procedure", p.name());
                    out.add(copy);
                });
        }
        return out;
    }
}
