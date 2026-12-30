import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.google.gson.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The link to the test framework, both ways, in the framework's own step phrases.
 *
 * <p>Export: what a run did (its actions.jsonl) becomes a .feature file in a zip that the framework's control panel
 * imports. Import: a framework .feature becomes steps the agent runs without a model. Nothing here is specific to a
 * form, and nothing is written into the framework's folders.
 */
final class FrameworkLink {
    static final String ACTIONS = "actions.jsonl";
    static final Path FEATURES = Path.of("src/test/resources/features");

    /** The feature text and what a person should check in it. */
    record Export(String feature, List<String> notes) { }

    /** One scenario of a feature as agent steps, and the lines the agent cannot do. */
    record Import(List<String> scenarios, List<JsonObject> steps, List<String> skipped, String responsibility, String menu) { }

    // ------------------------------------------------------------------ export

    static String quoted(String s) {
        return "\"" + s.replaceAll("[\"\\r\\n]+", " ").strip() + "\"";
    }

    private static String get(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    /** menu is the web menu path that opens Forms; empty when the run's request and settings gave none. */
    static Export export(String name, List<JsonObject> actions, String responsibility, String menu) {
        List<String> lines = new ArrayList<>(), notes = new ArrayList<>();
        // The run's own responsibility and menu path, as its first opened form had them, before the saved defaults.
        for (JsonObject a : actions) {
            if (get(a, "responsibility").isEmpty()) continue;
            if (responsibility.isEmpty()) responsibility = get(a, "responsibility");
            if (!get(a, "menu").isEmpty()) menu = get(a, "menu");
            break;
        }
        String launched = ""; // the function the sign-in step opens, so it is not opened a second time
        if (!responsibility.isEmpty() && !menu.isEmpty()) {
            lines.add("Given the user is signed in to EBS with responsibility " + quoted(responsibility)
                    + " and has opened the Forms function " + quoted(menu));
            String[] parts = menu.split("\\s*>\\s*");
            launched = parts[parts.length - 1].strip();
        } else {
            lines.add("Given the user navigates to the Oracle EBS login page");
            lines.add("When the user logs in with valid credentials");
            lines.add("# TODO: open Forms from the web page here; the run did not say which responsibility and menu path to use");
            notes.add("Add the steps that open Forms: the responsibility or menu path was not known.");
        }
        String window = ""; // the last window acted on, for buttons the run did not place
        if (!launched.isEmpty() && !actions.isEmpty() && get(actions.getFirst(), "op").equals("open")
                && get(actions.getFirst(), "name").equalsIgnoreCase(launched))
            actions = actions.subList(1, actions.size());
        for (JsonObject a : actions) {
            String op = get(a, "op"), label = FormsSnapshot.baseLabel(get(a, "label")), value = get(a, "value");
            if (!get(a, "window").isEmpty()) window = get(a, "window");
            String where = quoted(window);
            switch (op) {
                case "open" -> lines.add(get(a, "path").isEmpty() ? "And in Forms the user opens the function " + quoted(get(a, "name"))
                        : "And in Forms the user opens " + quoted(get(a, "path")) + " from the Navigator");
                case "enter" -> lines.add("And in Forms the user enters " + quoted(value) + " in the " + quoted(label) + " field of " + where);
                case "choose" -> lines.add("And in Forms the user chooses " + quoted(value) + " in the " + quoted(label) + " list of " + where);
                case "click" -> lines.add("And in Forms the user selects " + quoted(label) + " in " + where);
                case "tab" -> {
                    lines.add("And in Forms the user selects " + quoted(label) + " in " + where);
                    notes.add("Check the tab switch to " + label + ": the framework has no step made for tabs.");
                }
                case "key" -> lines.add("And in Forms the user presses " + quoted(value));
                case "menu" -> lines.add("And in Forms the user chooses the menu " + quoted(value));
                case "capture" -> lines.add("And in Forms the user captures the " + quoted(label) + " field of " + where + " as " + quoted(get(a, "as")));
                case "selectall" -> lines.add("And in Forms the user selects all lines of " + where);
                case "responsibility" -> lines.add("And in Forms the user switches the responsibility to " + quoted(get(a, "name")));
                case "wait" -> lines.add("And the user waits " + value + " seconds");
                default -> {
                    lines.add("# Not converted: " + get(a, "about"));
                    notes.add("Not converted: " + get(a, "about"));
                }
            }
        }
        if (!notes.isEmpty()) notes.add("The test is tagged @wip. Remove the tag when it replays correctly.");
        String title = name.replaceAll("[\\r\\n]+", " ").strip();
        StringBuilder text = new StringBuilder("@wip @EBS @assistant\nFeature: ").append(title)
                .append("\n  Written from a run of the Test Automation Assistant. Review it before use.\n\n  Scenario: ").append(title).append('\n');
        lines.forEach(l -> text.append("    ").append(l).append('\n'));
        return new Export(text.toString(), notes);
    }

    static String fileName(String name) {
        String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        return "assistant_" + (slug.isEmpty() ? "run" : slug) + ".feature";
    }

    /** The zip the framework's Import takes: features/&lt;file&gt; and a manifest. */
    static byte[] zip(String file, String feature) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("features/" + file));
            zip.write(feature.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write("{\"format\":1,\"kind\":\"feature\",\"items\":{}}".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    // ------------------------------------------------------------------ import

    private static final Pattern STEP = Pattern.compile("^(Given|When|Then|And|But|\\*)\\s+(.*)$");
    private static final String Q = "\"([^\"]*)\"";

    private static JsonObject op(String op, String... pairs) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        for (int i = 0; i < pairs.length; i += 2) o.addProperty(pairs[i], pairs[i + 1]);
        return o;
    }

    private static String[] match(String regex, String text) {
        Matcher m = Pattern.compile(regex).matcher(text);
        if (!m.matches()) return null;
        String[] groups = new String[m.groupCount()];
        for (int i = 0; i < groups.length; i++) groups[i] = m.group(i + 1);
        return groups;
    }

    /** The step lines of each scenario by name, the Background's before each. */
    private static LinkedHashMap<String, List<String>> scenarios(String text) {
        LinkedHashMap<String, List<String>> all = new LinkedHashMap<>();
        List<String> background = new ArrayList<>(), current = null;
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (line.startsWith("Background:")) current = background;
            else if (line.startsWith("Scenario")) {
                String name = line.substring(line.indexOf(':') + 1).strip();
                current = new ArrayList<>(background);
                all.put(all.containsKey(name) ? name + " (" + (all.size() + 1) + ")" : name, current);
                if (line.startsWith("Scenario Outline") || line.startsWith("Scenario Template"))
                    current.add("When a scenario outline with examples");
            } else if (line.startsWith("Examples:")) current = null;
            else if (current != null && (STEP.matcher(line).matches() || line.startsWith("|"))) current.add(line);
        }
        return all;
    }

    static Import read(String feature, String scenario) {
        var all = scenarios(feature);
        if (all.isEmpty()) throw new IllegalArgumentException("No scenario was found in this feature.");
        List<String> names = new ArrayList<>(all.keySet());
        List<String> lines = all.get(all.containsKey(scenario) ? scenario : names.getFirst());

        List<JsonObject> steps = new ArrayList<>();
        List<String> skipped = new ArrayList<>(), web = new ArrayList<>();
        String responsibility = "", menu = "";
        boolean forms = false, approving = false;
        for (String line : lines) {
            Matcher m = STEP.matcher(line);
            String text = m.matches() ? m.group(2).strip() : line;
            String[] g;
            boolean wasApproving = approving;
            approving = false;
            if ((g = match("the user is signed in to EBS with responsibility " + Q + " and has opened the Forms function " + Q, text)) != null) {
                responsibility = g[0];
                menu = g[1];
                forms = true;
            } else if (text.matches("the user navigates to the .+ login page|the user logs in with .*|the .+ Home Page should be displayed"
                    + "|the Oracle Forms (Navigator )?window should be (open|active)|the user ends the EBS session")) {
                forms |= text.startsWith("the Oracle Forms");
            } else if (!forms && (g = match("the user selects(?: the responsibility)? " + Q, text)) != null) {
                web.add(g[0]); // the web menu clicks that open Forms
            } else if ((g = match("in Forms the user enters " + Q + " in the " + Q + " field(?: of " + Q + ")?", text)) != null) {
                steps.add(op("set", "field", g[1], "value", g[0]));
            } else if ((g = match("in Forms the user chooses " + Q + " in the " + Q + " list of " + Q, text)) != null) {
                steps.add(op("set", "field", g[1], "value", g[0]));
            } else if ((g = match("in Forms the user selects " + Q + " in " + Q, text)) != null) {
                if (wasApproving && g[0].equalsIgnoreCase("OK")) continue; // the agent's approve presses OK itself
                approving = g[0].toLowerCase(Locale.ROOT).startsWith("approve");
                steps.add(approving ? op("approve") : op("click", "target", g[0]));
            } else if ((g = match("in Forms the user presses " + Q, text)) != null) {
                // The agent finds each field itself, so the presses that only moved the cursor are left out.
                if (g[0].equalsIgnoreCase("Commit") || g[0].equalsIgnoreCase("Ctrl+S")) steps.add(op("save"));
                else if (!g[0].matches("(?i)(shift\\+)?tab|backspace")) steps.add(op("key", "key", g[0]));
            } else if ((g = match("in Forms the user captures the " + Q + " field(?: of " + Q + ")? as " + Q, text)) != null) {
                steps.add(op("read", "field", g[0], "as", g[2]));
            } else if ((g = match("in Forms the user closes the " + Q + " window", text)) != null) {
                steps.add(op("key", "key", "F4"));
            } else if ((g = match("in Forms the user opens the function " + Q, text)) != null) {
                steps.add(op("open", "name", g[0]));
            } else if ((g = match("in Forms the user opens " + Q + " from the Navigator", text)) != null) {
                String[] parts = g[0].split("\\s*>\\s*");
                steps.add(op("open", "name", parts[parts.length - 1], "path", g[0]));
            } else if ((g = match("launches the " + Q + " form", text)) != null) {
                menu = g[0];
                forms = true;
            } else if ((g = match("in Forms the user switches the responsibility to " + Q, text)) != null) {
                steps.add(op("responsibility", "name", g[0]));
            } else if (text.equals("in Forms the user returns to the Navigator")) {
                steps.add(op("menu", "path", "View>Show Navigator"));
            } else if ((g = match("in Forms the user chooses the menu " + Q, text)) != null) {
                steps.add(op("menu", "path", g[0]));
            } else if ((g = match("in Forms the user selects all lines of " + Q, text)) != null) {
                steps.add(op("selectall", "window", g[0]));
            } else if ((g = match("the user waits (\\d+) seconds", text)) != null) {
                steps.add(op("wait", "seconds", g[0]));
            } else {
                skipped.add(line);
            }
        }
        if (!web.isEmpty()) {
            if (responsibility.isEmpty()) responsibility = web.getFirst();
            String last = web.getLast(); // "Responsibility › Folder › Function"
            int at = last.indexOf('›');
            if (menu.isEmpty() && at >= 0) menu = String.join(" > ", Arrays.stream(last.substring(at + 1).split("›")).map(String::strip).toList());
        }
        // The web menu opened the form. A Forms window that is already running has to be told to.
        if (!menu.isEmpty() && !steps.isEmpty() && !steps.getFirst().get("op").getAsString().matches("open|responsibility")) {
            String[] parts = menu.split("\\s*>\\s*");
            steps.addFirst(op("open", "name", parts[parts.length - 1]));
        }
        return new Import(names, steps, skipped, responsibility, menu);
    }

    static List<String> features() throws IOException {
        if (!Files.isDirectory(FEATURES)) return List.of();
        try (var files = Files.list(FEATURES)) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".feature")).sorted().toList();
        }
    }
}
