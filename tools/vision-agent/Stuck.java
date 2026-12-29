import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.centroid.testautomation.core.forms.FormsSnapshot.Element;
import com.google.gson.*;
import java.util.*;

/**
 * What the person can do when a step cannot be done. The actions are fixed here; the model only explains the
 * situation, recommends one and may name a tab or button to click first. Nothing offered saves or approves, and no
 * value changes unless the person picks or types it.
 */
public class Stuck {
    static final int MAX_OFFERS = 3, MAX_CHOICES = 40;
    static final Map<String, Integer> offered = new HashMap<>(); // by step, so that a hopeless one ends
    static int shots;

    /** Buttons the model may not suggest: they change or discard data, or answer a question for the person. */
    static final String RISKY = "(?i).*\\b(save|submit|apply|delete|remove|update|create|approve|reject|terminate|cancel"
            + "|add|new|purge|close|complete|clear|commit|rollback|exit|yes|no|order)\\b.*";

    record Option(String key, String label) {}

    /**
     * Asks the person how to go on. Returns how many steps were put in front of {@code todo}, or -1 when the run ends
     * (the failure is then reported).
     *
     * @param blamed  the step Forms objected to
     * @param current the step that was running; it can be a later one than blamed, or null after the last step
     */
    static int options(JsonObject blamed, JsonObject current, String problem, Deque<JsonObject> todo) throws Exception {
        try {
            if (!VisionAgent.unattended && !guarded(blamed) && !VisionAgent.stop && offered.merge(HybridAgent.describe(blamed), 1, Integer::sum) <= MAX_OFFERS) {
                int pushed = ask(blamed, current, problem, todo);
                if (pushed >= 0) return pushed;
            }
        } catch (Exception e) {
            HybridAgent.ui.log("   no way on could be offered: " + e.getMessage());
        }
        HybridAgent.failed(blamed, problem);
        HybridAgent.dismiss();
        return -1;
    }

    static boolean guarded(JsonObject step) {
        String op = HybridAgent.str(step, "op"), target = HybridAgent.norm(HybridAgent.str(step, "target"));
        return op.matches("save|approve|webpage|button") || HybridAgent.str(step, "commit").equals("true") || target.equals("save") || target.startsWith("approve")
                || HybridAgent.str(step, "key").replace(" ", "").equalsIgnoreCase("Ctrl+S")
                || HybridAgent.str(step, "path").toLowerCase().contains("save");
    }

    static int ask(JsonObject blamed, JsonObject current, String problem, Deque<JsonObject> todo) throws Exception {
        boolean sets = HybridAgent.str(blamed, "op").equals("set");
        FormsSnapshot s = HybridAgent.snapshot();
        List<Element> rows = listRows(s);
        JsonObject advice = advice(blamed, problem, s, rows);

        List<Option> options = new ArrayList<>();
        int at = problem.indexOf(HybridAgent.NEW_WINDOW), end = problem.indexOf("\" opened", at + 1);
        String window = at < 0 || end < 0 ? "" : problem.substring(at + HybridAgent.NEW_WINDOW.length(), end);
        if (!window.isEmpty()) options.add(new Option("same", "It is the same form, carry on and remember it in the skill"));
        if (sets && !rows.isEmpty()) options.add(new Option("pick", "Pick from the list Forms is showing"));
        if (sets) options.add(new Option("value", "Enter another value for " + HybridAgent.str(blamed, "field")));
        String click = HybridAgent.str(advice, "click").strip();
        if (!click.isEmpty() && !click.matches(RISKY)) options.add(new Option("click", "Click \"" + click + "\" and try again"));
        options.add(new Option("retry", "I fixed it in Forms, try this step again"));
        options.add(new Option("skip", "I did this step in Forms, carry on"));
        options.add(new Option("stop", "Stop the run"));

        String recommended = HybridAgent.str(advice, "recommend");
        List<Option> shown = new ArrayList<>(options);
        shown.sort(Comparator.comparing(o -> !o.key().equals(recommended))); // the recommended one first
        List<String> labels = new ArrayList<>();
        for (Option o : shown) labels.add(o.label() + (o.key().equals(recommended) ? "  (recommended)" : ""));
        String explain = HybridAgent.str(advice, "explain");
        int chosen = choose(HybridAgent.describe(blamed) + " did not work.\n" + problem
                + (explain.isEmpty() ? "" : "\n" + explain), labels);
        if (chosen < 0) return -1;
        String key = shown.get(chosen).key();
        String said = "[PERSON CHOSE] " + shown.get(chosen).label() + " (after: " + HybridAgent.describe(blamed) + ")";
        HybridAgent.ui.log(said);
        HybridAgent.report.add(said);

        JsonObject again = blamed;
        switch (key) {
            case "stop" -> { return -1; }
            case "same" -> {
                HybridAgent.sameWindow(window);
                if (!sets) again = null; // only entering a value is safe to do twice
            }
            case "pick" -> {
                if (!pick(rows)) return -1;
                forget(blamed);
                again = null; // choosing the row filled the field
            }
            case "value" -> {
                String value = HybridAgent.ui.ask("New value for " + HybridAgent.str(blamed, "field") + " (it was \""
                        + HybridAgent.str(blamed, "value") + "\"). Type stop to end the run.").trim();
                if (value.isEmpty() || value.equalsIgnoreCase("stop")) return -1;
                HybridAgent.dismiss();
                forget(blamed);
                again = blamed.deepCopy();
                again.addProperty("value", value);
            }
            case "skip" -> {
                HybridAgent.dismiss();
                forget(blamed);
                again = null;
            }
            case "click" -> {
                HybridAgent.dismiss();
                VisionAgent.front();
                HybridAgent.click(click);
                Fixes.tried(blamed, List.of(Procedures.step("op", "click", "target", click)));
            }
            default -> HybridAgent.dismiss();
        }
        VisionAgent.front();
        HybridAgent.await();
        int pushed = 0;
        if (current != null && current != blamed) {
            todo.addFirst(current);
            pushed++;
        }
        if (again != null) {
            todo.addFirst(again);
            pushed++;
        }
        return pushed;
    }

    static void forget(JsonObject step) {
        HybridAgent.entered.removeIf(e -> HybridAgent.str(e, "field").equals(HybridAgent.str(step, "field"))
                && HybridAgent.line(e) == HybridAgent.line(step));
    }

    /** The rows of a list Forms opened over the form; the Navigator's own lists are not that. */
    static List<Element> listRows(FormsSnapshot s) {
        if (HybridAgent.strange(s) == null) return List.of();
        return s.elements().stream().filter(e -> e.kind().equals("ROW") && !e.window().startsWith("Navigator")).toList();
    }

    /** The model's reading of the situation. The options stand without it, so a failure here only loses the text. */
    static JsonObject advice(JsonObject blamed, String problem, FormsSnapshot s, List<Element> rows) {
        if (!Shots.aiOn()) return new JsonObject();
        long since = System.currentTimeMillis();
        try {
            HybridAgent.ui.status("Working out what you can do");
            HybridAgent.modelReviews++;
            StringBuilder list = new StringBuilder();
            rows.stream().limit(MAX_CHOICES).forEach(r -> list.append('\n').append(r.label()));
            JsonObject advice = VisionAgent.json(VisionAgent.chat(
                    "You help a person whose program stopped while filling an Oracle Forms window. Use plain words.",
                    "Failed step: " + HybridAgent.describe(blamed) + "\nProblem: " + problem
                            + (list.isEmpty() ? "" : "\nRows of the list on screen:" + list)
                            + "\nFields as the program sees them:\n" + HybridAgent.view(s, true)
                            + "\nReply with ONLY JSON {\"explain\":\"one or two sentences on why it failed and what would help\","
                            + "\"click\":\"the exact label of a tab or button to click before trying again, only when the field is "
                            + "on another tab or hidden, else empty\","
                            + "\"recommend\":\"one of: " + (rows.isEmpty() ? "" : "pick, ") + "value, click, retry, skip, stop\"}.",
                    VisionAgent.shot(950 + ++shots), Schema.object("explain", Schema.text(), "click", Schema.text(),
                            "recommend", Schema.oneOf("pick", "value", "click", "retry", "skip", "stop"))));
            HybridAgent.reviewed("warn", "Advice on your choices", since, VisionAgent.str(advice, "explain"));
            return advice;
        } catch (Exception e) {
            HybridAgent.ui.log("   the model could not be asked: " + e.getMessage());
            HybridAgent.reviewed("warn", "Advice on your choices", since, "could not run: " + e.getMessage());
            return new JsonObject();
        }
    }

    /** Numbered choices, shown by the page as buttons. Returns the index, or -1 for stop or no usable answer. */
    static int choose(String question, List<String> labels) throws Exception {
        JsonArray buttons = new JsonArray();
        StringBuilder text = new StringBuilder(question);
        for (int i = 0; i < labels.size(); i++) {
            buttons.add(labels.get(i));
            text.append("\n  ").append(i + 1).append(". ").append(labels.get(i));
        }
        for (int tries = 0; tries < 3; tries++) {
            HybridAgent.ui.log("CHOICES " + buttons);
            String answer = HybridAgent.ui.ask(text + "\nType the number, or stop.").trim();
            if (answer.equalsIgnoreCase("stop")) return -1;
            if (answer.matches("\\d{1,3}")) {
                int n = Integer.parseInt(answer);
                if (n >= 1 && n <= labels.size()) return n - 1;
            }
        }
        return -1;
    }

    /**
     * Moves the list's highlight to the chosen row with the arrow keys, checks it by the agent, and presses OK. When
     * that does not work the person chooses in Forms. False ends the run.
     */
    static boolean pick(List<Element> rows) throws Exception {
        List<Element> offer = rows.stream().limit(MAX_CHOICES).toList();
        int n = choose("Which row?" + (rows.size() > offer.size() ? " (the first " + offer.size() + " of " + rows.size()
                + "; for another, stop and enter a fuller value)" : ""), offer.stream().map(Element::label).toList());
        if (n < 0) return false;
        Element wanted = offer.get(n);
        try {
            VisionAgent.front();
            for (int i = 0; i <= rows.size() && !VisionAgent.stop; i++) {
                Element at = HybridAgent.snapshot().selectedRow(wanted.window()).orElse(null);
                if (at != null && at.label().equals(wanted.label())) {
                    // The list's own OK: a box open behind the list has an OK too.
                    Element ok = HybridAgent.snapshot().elements().stream().filter(e -> e.kind().equals("BUTTON")
                            && e.window().equals(wanted.window()) && HybridAgent.norm(e.label()).equals("ok")).findFirst().orElse(null);
                    if (ok == null) break;
                    HybridAgent.clickAt(ok);
                    HybridAgent.await();
                    if (HybridAgent.snapshot().rows(wanted.window()).isEmpty()) return true;
                    break;
                }
                VisionAgent.press(at == null || at.y() < wanted.y() ? "Down" : "Up");
                HybridAgent.await();
            }
        } catch (Exception e) {
            HybridAgent.ui.log("   " + e.getMessage());
        }
        String answer = HybridAgent.ui.ask("I could not choose that row. Choose \"" + wanted.label()
                + "\" in Forms yourself, then type done. Type stop to end the run.").trim();
        return answer.equalsIgnoreCase("done");
    }
}
