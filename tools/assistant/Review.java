import com.google.gson.*;
import java.awt.image.BufferedImage;
import java.util.*;

/**
 * The model as reviewer of a step that failed. It may only find a way back to that step: click a tab or close a
 * message, press a navigation key, show the Navigator, or do the failed step again. It cannot save, approve, create, or
 * enter a value that was not already given. This is enforced here, not left to the prompt. It is told what it has
 * already tried, and a proposal it has made before ends the attempt.
 */
final class Review {
    /** Keys that only move about or open a list. Enter is not one: it answers a question. */
    static final List<String> KEYS = List.of("Tab", "Shift+Tab", "Up", "Down", "Left", "Right", "PageUp", "PageDown",
            "Shift+PageUp", "Shift+PageDown", "Esc", "F2", "Ctrl+L");
    static final String NAVIGATOR = "View>Show Navigator";

    static final String OPS = """
            The steps you may give, and no others:
            {"op":"click","target":"a tab or button label"}      never one that saves, submits, approves, creates or discards
            {"op":"key","key":"Tab"}                             a navigation key
            {"op":"menu","path":"View>Show Navigator"}
            {"op":"open","name":"function"}                      only the failed step itself
            {"op":"set","field":"label","line":0,"value":"..."}  only the failed step or a value already entered, unchanged
            {"op":"read","field":"label","line":0}               only the failed step
            "set" already moves to the field, types, leaves it with Tab and checks the value.""";

    static final List<String> tried = new ArrayList<>(); // what was proposed for the step in hand

    /** A new step of the plan: nothing has been tried for it. */
    static void forget() {
        tried.clear();
    }

    record Answer(String diagnosis, String ask, List<JsonObject> steps, String refused) {}

    static JsonObject schema() {
        JsonObject s = Schema.text(), n = Schema.number();
        return Schema.object("diagnosis", s, "steps", Schema.list(Schema.anyOf(
                Schema.step("click", "target", s),
                Schema.step("key", "key", Schema.oneOf(KEYS)),
                Schema.step("menu", "path", Schema.oneOf(NAVIGATOR)),
                Schema.step("open", "name", s),
                Schema.step("set", "field", s, "line", n, "value", s),
                Schema.step("read", "field", s, "line", n))), "ask", s);
    }

    static Answer ask(String goal, JsonObject failed, String problem, String rest, String view, String notes,
                      List<JsonObject> entered, BufferedImage screen) throws Exception {
        JsonObject r = VisionAgent.json(VisionAgent.chat(
                "You operate as the reviewer of a program that fills an Oracle Forms window. A step failed. Look at the field list"
                        + (screen == null ? "" : " and the screenshot") + ", say what is wrong, and give the steps that get the program back to the failed step.\n\n"
                        + OPS + "\n\nNotes about these forms, written by the people who use them. They may name actions of another program; "
                        + "give only the steps listed above.\n" + notes,
                "Instruction:\n" + goal + "\nFailed step: " + failed + "\nProblem: " + problem + "\nSteps still to do after it: " + rest
                        + (tried.isEmpty() ? "" : "\nAlready tried for this step, and it still failed. Do not propose any of these again:\n- "
                                + String.join("\n- ", tried))
                        + "\nFields as the program sees them:\n" + view
                        + "\nReply with ONLY JSON {\"diagnosis\":\"one sentence\",\"steps\":[steps that replace the failed step, not the later ones],"
                        + "\"ask\":\"empty, or what the person must change\"}. "
                        + "If the failed step is already complete on screen, give an empty steps list and empty ask.",
                screen, schema()));
        String diagnosis = VisionAgent.str(r, "diagnosis"), ask = VisionAgent.str(r, "ask");
        List<JsonObject> proposed = new ArrayList<>();
        if (r.has("steps") && r.get("steps").isJsonArray()) r.getAsJsonArray("steps").forEach(x -> proposed.add(x.getAsJsonObject()));
        String why = refusal(proposed, failed, entered);
        if (why != null) return new Answer(diagnosis, ask, null, why);
        List<JsonObject> steps = steps(proposed, failed, entered);
        String signature = steps.toString();
        if (!steps.isEmpty() && tried.stream().anyMatch(t -> t.endsWith(signature)))
            return new Answer(diagnosis, ask, null, "the reviewer proposed the same steps again");
        tried.add("\"" + diagnosis + "\" " + signature);
        return new Answer(diagnosis, ask, steps, null);
    }

    /** Why the proposal cannot be used, or null. One step that is not allowed rejects all of it. */
    static String refusal(List<JsonObject> proposed, JsonObject failed, List<JsonObject> entered) {
        for (JsonObject step : proposed) {
            boolean allowed = switch (VisionAgent.str(step, "op")) {
                case "click", "key", "menu" -> navigation(step);
                case "open", "set", "read" -> given(step, failed, entered) != null;
                default -> false;
            };
            if (!allowed) return "the reviewer proposed a step it may not take: " + step;
        }
        return null;
    }

    /** A step that moves about or closes a message, and changes no data. */
    static boolean navigation(JsonObject step) {
        return switch (VisionAgent.str(step, "op")) {
            case "click" -> {
                String target = VisionAgent.str(step, "target").strip();
                yield !target.isEmpty() && !target.matches(Stuck.RISKY) && !VisionAgent.str(step, "commit").equals("true");
            }
            case "key" -> KEYS.stream().anyMatch(k -> k.equalsIgnoreCase(VisionAgent.str(step, "key").replace(" ", "")));
            case "menu" -> VisionAgent.str(step, "path").replace(" ", "").equalsIgnoreCase(NAVIGATOR.replace(" ", ""));
            default -> false;
        };
    }

    /** The step the program already has that this one repeats, with its own value; null when it repeats none. */
    private static JsonObject given(JsonObject step, JsonObject failed, List<JsonObject> entered) {
        List<JsonObject> known = new ArrayList<>(List.of(failed));
        if (VisionAgent.str(step, "op").equals("set")) known.addAll(entered);
        for (JsonObject k : known) {
            boolean same = true;
            for (String key : new String[] {"op", "name", "field", "value"})
                same &= VisionAgent.str(k, key).strip().equalsIgnoreCase(VisionAgent.str(step, key).strip());
            if (same && line(k) == line(step)) return k;
        }
        return null;
    }

    private static int line(JsonObject step) {
        return step.has("line") && !step.get("line").isJsonNull() ? step.get("line").getAsInt() : 0;
    }

    /**
     * The steps to run for an allowed proposal. A repeated step is taken from the program's own copy. A proposal that
     * only finds the way back gets the failed step after it, so that its value is never left out.
     */
    static List<JsonObject> steps(List<JsonObject> proposed, JsonObject failed, List<JsonObject> entered) {
        List<JsonObject> out = new ArrayList<>();
        boolean again = false;
        for (JsonObject step : proposed) {
            JsonObject own = VisionAgent.str(step, "op").matches("open|set|read") ? given(step, failed, entered) : null;
            again |= own == failed;
            out.add((own == null ? step : own).deepCopy());
        }
        if (!out.isEmpty() && !again && VisionAgent.str(failed, "op").matches("open|set|read")) out.add(failed.deepCopy());
        return out;
    }
}
