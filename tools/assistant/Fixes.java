import com.google.gson.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Corrections that worked, kept in a skill's notes once the person agrees, and applied by the program the next time the
 * same step fails, before the model is asked:
 *
 * <pre>
 * ## Learned fixes
 * ### set Quantity
 * When: set "Quantity" fails
 * - click "Lines"
 * </pre>
 *
 * Only navigation is kept (see Review.navigation), so a fix edited by hand cannot save or enter anything either.
 */
final class Fixes {
    static final String HEADING = "## Learned fixes";
    static final Pattern WHEN = Pattern.compile("(?i)When:\\s*([a-z-]+) \"([^\"]+)\" fails\\.?");

    static final Map<String, Candidate> pending = new LinkedHashMap<>(); // tried, not yet seen to work
    static final List<Candidate> worked = new ArrayList<>();
    static final Set<String> applied = new HashSet<>(); // one go for each step of a run

    record Candidate(JsonObject failed, List<JsonObject> steps) {}

    static void forget() {
        pending.clear();
        worked.clear();
        applied.clear();
    }

    /** What a fix is about: the step's kind and the field, button or function it names, never a value. */
    static String subject(JsonObject step) {
        for (String key : new String[] {"field", "target", "name"})
            if (!VisionAgent.str(step, key).isEmpty()) return VisionAgent.str(step, key);
        return "";
    }

    private static String key(JsonObject step) {
        return VisionAgent.str(step, "op") + " " + subject(step).toLowerCase() + " " + VisionAgent.str(step, "line");
    }

    /** A correction is about to be tried for this step. */
    static void tried(JsonObject failed, List<JsonObject> steps) {
        List<JsonObject> moves = steps.stream().filter(Review::navigation).toList();
        if (!moves.isEmpty() && !subject(failed).isEmpty()) pending.put(key(failed), new Candidate(failed, moves));
    }

    /** The step succeeded: what was tried for it worked. */
    static void succeeded(JsonObject step) {
        Candidate c = pending.remove(key(step));
        if (c != null && !applied.contains(key(step))) worked.add(c);
    }

    /** The learned steps for a failed step, once per step of a run; empty when there are none. */
    static List<JsonObject> forStep(String notes, JsonObject failed) {
        List<JsonObject> steps = new ArrayList<>();
        boolean inside = false, match = false;
        for (String raw : notes.split("\n")) {
            String line = raw.strip();
            if (line.startsWith("### ")) match = false;
            else if (line.startsWith("#")) {
                inside = line.equalsIgnoreCase(HEADING);
                match = false;
            } else if (inside) {
                Matcher when = WHEN.matcher(line);
                if (when.matches()) match = steps.isEmpty() && when.group(1).equalsIgnoreCase(VisionAgent.str(failed, "op"))
                        && when.group(2).equalsIgnoreCase(subject(failed));
                else if (match && line.startsWith("- ")) {
                    JsonObject s = Procedures.action(line.substring(2), false);
                    if (s != null && Review.navigation(s)) steps.add(s);
                }
            }
        }
        if (!steps.isEmpty() && !applied.add(key(failed))) return List.of();
        return steps;
    }

    /** The fix as the notes write it; null when a step of it has no wording there. */
    static String entry(Candidate c) {
        StringBuilder out = new StringBuilder("### " + VisionAgent.str(c.failed(), "op") + " " + subject(c.failed()) + "\nWhen: "
                + VisionAgent.str(c.failed(), "op") + " \"" + subject(c.failed()) + "\" fails\n");
        for (JsonObject s : c.steps()) {
            switch (VisionAgent.str(s, "op")) {
                case "click" -> out.append("- click \"").append(VisionAgent.str(s, "target")).append("\"\n");
                case "key" -> out.append("- press ").append(VisionAgent.str(s, "key")).append('\n');
                case "menu" -> out.append("- menu \"").append(VisionAgent.str(s, "path")).append("\"\n");
                default -> { return null; }
            }
        }
        return out.toString();
    }

    /** The notes with the entry under "Learned fixes"; unchanged when a fix for that step is there already. */
    static String add(String notes, String entry) {
        String when = entry.split("\n")[1];
        if (notes.lines().anyMatch(l -> l.strip().equalsIgnoreCase(when))) return notes;
        int at = notes.indexOf(HEADING);
        if (at < 0) return notes.stripTrailing() + "\n\n" + HEADING + "\n" + entry;
        int body = at + HEADING.length();
        return notes.substring(0, body) + "\n" + entry + notes.substring(body).replaceFirst("^\\n", "");
    }
}
