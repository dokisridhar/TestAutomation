package com.centroid.testautomation.core.record;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Looks at a recording's steps and proposes concrete fixes the user can preview and then accept or ignore. Nothing is
 * changed here: {@link #preview} shows the result, {@link #apply} returns the edited events for the caller to save.
 * Rules are fixed and run on this machine; an optional AI model (Ollama or GitHub Copilot) may propose more (same two operations only).
 */
public final class StepAdvisor {

    /** The only operations a suggestion may use, whether a rule or a model proposed it. */
    public static final Set<String> OPS = Set.of("check-after", "type-after", "capture-after", "delete");

    private static final java.util.regex.Pattern SAVE_LIKE = java.util.regex.Pattern.compile("(?i)(save|apply|submit|finish|create|update|approve|next|continue|confirm|place order|complete|autocreate|auto-create)\\b.*");
    private static final java.util.regex.Pattern LOV = java.util.regex.Pattern.compile("(?i).*list of values.*");

    private StepAdvisor() {
    }

    /**
     * @param step   the step (1-based) the change is made after
     * @param op     {@code check-after} adds "the Forms status bar (or, on a web page, the page) should show no error"; {@code type-after} types a value; {@code capture-after} keeps the status bar or page message under a name; {@code delete} removes a dead or repeated step
     * @param prompt when not blank, the user must give a value (for {@code type-after}) before the change can be applied
     * @param source {@code rule} or {@code ai}
     */
    public record Suggestion(String id, String source, int step, String op, String title, String reason, String prompt) {
    }

    /** One line of a preview: {@code ctx} (unchanged), {@code add} or {@code del}. */
    public record Line(String kind, String text) {
    }

    /** @param input the value for {@code type-after}; ignored for {@code check-after} */
    public record Change(int step, String op, String input) {
    }

    public static List<Suggestion> advise(List<RecordedEvent> events) {
        List<RecordingAnalyzer.Step> steps = RecordingAnalyzer.steps(Recording.sorted(events));
        List<Suggestion> out = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            Action a = steps.get(i).action();
            int n = i + 1;
            if (!a.isForms()) {
                if (a.type() == Action.Type.SELECT && SAVE_LIKE.matcher(a.label().trim()).matches()) {
                    addCheck(steps, n, "check-after:" + n, out, "Check the page after \"" + a.label().trim() + "\"",
                            "After \"" + a.label().trim() + "\", an error on the page (an Error box or an APP-/ORA- message) should stop the run.");
                    addCapture(n, out, "\"" + a.label().trim() + "\"");
                }
                continue;
            }
            if ((a.type() == Action.Type.SELECT || a.type() == Action.Type.CHOOSE) && SAVE_LIKE.matcher(a.label().trim()).matches()) {
                addCheck(steps, n, "check-after:" + n, out, "Check the save worked after \"" + a.label().trim() + "\"",
                        "After \"" + a.label().trim() + "\", an error in the status bar (for example a missing required field) should stop the run.");
                addCapture(n, out, "\"" + a.label().trim() + "\"");
            } else if (a.type() == Action.Type.MENU && a.label().toLowerCase(java.util.Locale.ROOT).contains("save")) {
                addCheck(steps, n, "check-after:" + n, out, "Check the save worked",
                        "After Save, an error in the status bar (for example a missing required field) should stop the run.");
                addCapture(n, out, "Save");
            } else if (a.type() == Action.Type.SELECT && LOV.matcher(a.label()).matches() && isTab(steps, i + 1)) {
                out.add(new Suggestion("type-after:" + n, "rule", n, "type-after",
                        "Type a value into \"" + a.label() + "\"",
                        "\"" + a.label() + "\" is clicked and then Tab is pressed, but no value is recorded. A value pasted from the clipboard"
                                + " is not captured by older recordings. Without it the field stays empty.",
                        "Value to type into " + a.label() + " (for example the item you pasted)"));
                addCheck(steps, i + 2, "check-after:" + (i + 2), out,
                        "Stop if \"" + a.label() + "\" is rejected",
                        "After the value is accepted with Tab, a rejected value (FRM-/APP-/ORA- message or no records) should stop the run here"
                                + " so the steps after it do not run on bad data.");
            } else if (a.type() == Action.Type.ENTER && LOV.matcher(a.label()).matches()) {
                int target = isTab(steps, i + 1) ? i + 2 : n;
                addCheck(steps, target, "check-after:" + target, out,
                        "Stop if \"" + a.label() + "\" is rejected",
                        "A typed value in a list of values can be rejected. Without a check the run carries on with the next steps.");
            } else if (deletes(a)) {
                addCheck(steps, n, "check-after:" + n, out, "Check the delete worked",
                        "After Delete Record, an error in the status bar (for example a record that cannot be deleted) should stop the run.");
            } else if (a.type() == Action.Type.PRESS && "Ctrl+S".equalsIgnoreCase(a.value().trim())) {
                addCheck(steps, n, "check-after:" + n, out, "Check the save worked",
                        "After Save, an error in the status bar (for example a missing required field) should stop the run.");
                addCapture(n, out, "Save");
            }
        }
        addRepeatedSteps(steps, out);
        return out;
    }

    /** A recorded Delete Record, pressed as a key or picked from the Edit menu. */
    private static boolean deletes(Action a) {
        if (a.type() == Action.Type.MENU) {
            return "Delete Record".equalsIgnoreCase(a.value().trim());
        }
        return a.type() == Action.Type.PRESS && com.centroid.testautomation.core.forms.FormsKey.pressed(a.value())
                .filter(k -> k == com.centroid.testautomation.core.forms.FormsKey.DELETE_RECORD).isPresent();
    }

    /** Capture suggestion offered next to every save-like check; the user names the value. */
    private static void addCapture(int step, List<Suggestion> out, String what) {
        String id = "capture-after:" + step;
        if (out.stream().noneMatch(x -> x.id().equals(id))) {
            out.add(new Suggestion(id, "rule", step, "capture-after", "Keep the message after " + what,
                    "After " + what + " the message (a saved record, a document number or an error) can be kept under a name,"
                            + " so a later step can test it or the report can show it.",
                    "Name to keep the message under, for example msg"));
        }
    }

    /** A click repeated right after the same click is usually one click recorded twice. */
    private static void addRepeatedSteps(List<RecordingAnalyzer.Step> steps, List<Suggestion> out) {
        List<Action> actions = steps.stream().map(RecordingAnalyzer.Step::action).toList();
        for (RecordingLint.Issue issue : RecordingLint.check(actions)) {
            if ("DUPLICATE".equals(issue.code()) && "delete".equals(issue.fix())) {
                out.add(new Suggestion("delete:" + issue.from(), "rule", issue.from(), "delete",
                        "Remove step " + issue.from() + " (repeated click)", issue.message(), ""));
            }
        }
    }

    private static boolean isTab(List<RecordingAnalyzer.Step> steps, int index) {
        if (index >= steps.size()) {
            return false;
        }
        Action a = steps.get(index).action();
        return a.type() == Action.Type.PRESS && "Tab".equalsIgnoreCase(a.value().trim());
    }

    private static void addCheck(List<RecordingAnalyzer.Step> steps, int step, String id, List<Suggestion> out,
                                 String title, String reason) {
        if (step > steps.size() || alreadyChecked(steps, step) || out.stream().anyMatch(s -> s.id().equals(id))) {
            return;
        }
        out.add(new Suggestion(id, "rule", step, "check-after", title, reason, ""));
    }

    /** True when the step after {@code step} (1-based) already looks at the status bar. */
    private static boolean alreadyChecked(List<RecordingAnalyzer.Step> steps, int step) {
        if (step >= steps.size()) {
            return false;
        }
        Action next = steps.get(step).action();
        String v = next.value().toLowerCase(java.util.Locale.ROOT);
        return next.type() == Action.Type.LOGIC && (v.contains("status bar should show no error") || v.contains("page should show no error"));
    }

    /** True when {@code step} exists in the recording, so a suggestion from a model cannot point outside it. */
    public static boolean validStep(List<RecordedEvent> events, int step) {
        return step >= 1 && step <= RecordingAnalyzer.steps(Recording.sorted(events)).size();
    }

    /** The recording after the given changes. Changes are applied from the last step to the first so numbers stay right. */
    public static List<RecordedEvent> apply(List<RecordedEvent> events, List<Change> changes) {
        List<Change> ordered = new ArrayList<>(changes);
        ordered.sort(Comparator.comparingInt(Change::step).reversed()
                .thenComparing(c -> "delete".equals(c.op()) ? 2 : "check-after".equals(c.op()) ? 0 : 1));
        List<RecordedEvent> out = events;
        for (Change c : ordered) {
            if (!OPS.contains(c.op())) {
                throw new IllegalArgumentException("Unknown change '" + c.op() + "'");
            }
            Rerecord.Range at = Rerecord.parse(Integer.toString(c.step()));
            if ("check-after".equals(c.op())) {
                List<RecordingAnalyzer.Step> now = RecordingAnalyzer.steps(Recording.sorted(out));
                boolean forms = c.step() >= 1 && c.step() <= now.size() && now.get(c.step() - 1).action().isForms();
                out = StepEdit.apply(out, StepEdit.Op.LOGIC_AFTER, at, forms ? "status-error" : "page-error");
            } else if ("delete".equals(c.op())) {
                out = StepEdit.apply(out, StepEdit.Op.DELETE, at, null);
            } else if ("capture-after".equals(c.op())) {
                if (c.input() == null || !c.input().trim().matches("[A-Za-z][A-Za-z0-9_.-]*")) {
                    throw new IllegalArgumentException("Step " + c.step() + ": give the name to keep the message under, for example msg");
                }
                List<RecordingAnalyzer.Step> now = RecordingAnalyzer.steps(Recording.sorted(out));
                boolean forms = c.step() >= 1 && c.step() <= now.size() && now.get(c.step() - 1).action().isForms();
                out = StepEdit.apply(out, StepEdit.Op.LOGIC_AFTER, at, (forms ? "capture-status|" : "capture-page|") + c.input().trim());
            } else {
                if (c.input() == null || c.input().isBlank()) {
                    throw new IllegalArgumentException("Step " + c.step() + ": give the value to type");
                }
                out = StepEdit.apply(out, StepEdit.Op.INSERT_TEXT_AFTER, at, "|" + c.input());
            }
        }
        return out;
    }

    /**
     * Where a step is after the changes were applied, or -1 when it was deleted. A step added after step S pushes the
     * later steps down by one (and a suggestion "after step S" now goes after the added step); a deleted step pulls them up.
     */
    public static int mapStep(int step, List<Change> changes) {
        int shifted = step;
        for (Change c : changes) {
            if ("delete".equals(c.op())) {
                if (c.step() == step) {
                    return -1;
                }
                if (c.step() < step) {
                    shifted--;
                }
            } else if (c.step() <= step) {
                shifted++;
            }
        }
        return shifted;
    }

    /** How many steps the recording has after the changes, to check {@link #mapStep} against what really happened. */
    public static int expectedSteps(int before, List<Change> changes) {
        int n = before;
        for (Change c : changes) {
            n += "delete".equals(c.op()) ? -1 : 1;
        }
        return n;
    }

    /** Before-and-after of the steps around the change, with one unchanged line either side. */
    public static List<Line> preview(List<RecordedEvent> events, List<Change> changes) {
        List<String> before = describe(events);
        List<String> after = describe(apply(events, changes));
        int head = 0;
        while (head < before.size() && head < after.size() && before.get(head).equals(after.get(head))) {
            head++;
        }
        int tail = 0;
        while (tail < before.size() - head && tail < after.size() - head
                && before.get(before.size() - 1 - tail).equals(after.get(after.size() - 1 - tail))) {
            tail++;
        }
        List<Line> lines = new ArrayList<>();
        if (head > 0) {
            lines.add(new Line("ctx", (head) + ". " + before.get(head - 1)));
        }
        for (int i = head; i < before.size() - tail; i++) {
            lines.add(new Line("del", (i + 1) + ". " + before.get(i)));
        }
        for (int i = head; i < after.size() - tail; i++) {
            lines.add(new Line("add", (i + 1) + ". " + after.get(i)));
        }
        if (tail > 0) {
            lines.add(new Line("ctx", (before.size() - tail + 1) + ". " + before.get(before.size() - tail)));
        }
        return lines;
    }

    private static List<String> describe(List<RecordedEvent> events) {
        List<String> out = new ArrayList<>();
        for (RecordingAnalyzer.Step s : RecordingAnalyzer.steps(Recording.sorted(events))) {
            out.add(Rerecord.describe(s.action()));
        }
        return out;
    }
}
