package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.Expressions;
import com.centroid.testautomation.core.forms.KeyNames;

import java.util.ArrayList;
import java.util.List;

/**
 * Edits a saved recording by step (numbered from 1 as the GUI shows them). Pure logic on the event list: the caller
 * backs up and saves the file (see {@link Rerecord#save}). Key presses only make sense in Forms, so keys are only
 * written for, or next to, Forms steps. Secret values are never read or copied.
 */
public final class StepEdit {

    public enum Op { DELETE, REPLACE_WITH_KEY, INSERT_KEY_AFTER, CAPTURE_BEFORE, CAPTURE_AFTER, LOGIC_BEFORE, LOGIC_AFTER, DYNAMIC, INSERT_TEXT_AFTER, REPLACE_WITH_TEXT, DUPLICATE_ABOVE, DUPLICATE_BELOW }

    private StepEdit() {
    }

    public static Op op(String name) {
        return switch (name == null ? "" : name) {
            case "delete" -> Op.DELETE;
            case "replace" -> Op.REPLACE_WITH_KEY;
            case "insert" -> Op.INSERT_KEY_AFTER;
            case "capture-before" -> Op.CAPTURE_BEFORE;
            case "capture-after" -> Op.CAPTURE_AFTER;
            case "logic-before" -> Op.LOGIC_BEFORE;
            case "logic-after" -> Op.LOGIC_AFTER;
            case "dynamic" -> Op.DYNAMIC;
            case "duplicate-above" -> Op.DUPLICATE_ABOVE;
            case "duplicate-below" -> Op.DUPLICATE_BELOW;
            case "type-after" -> Op.INSERT_TEXT_AFTER;
            case "type-replace" -> Op.REPLACE_WITH_TEXT;
            default -> throw new IllegalArgumentException("Unknown edit '" + name + "' (use delete, replace, insert, capture-before, capture-after, logic-before, logic-after, dynamic, type-after, type-replace, duplicate-above or duplicate-below)");
        };
    }

    /**
     * @return the edited event list; the input is not changed. A capture key ending in {@code |secret} also adds a
     *         "marks as secret" step just before the capture, so the value is hidden in the report, log and GUI.
     */
    public static List<RecordedEvent> apply(List<RecordedEvent> events, Op op, Rerecord.Range range, String key) {
        boolean secret = (op == Op.CAPTURE_BEFORE || op == Op.CAPTURE_AFTER) && key != null && key.endsWith("|secret");
        String plain = secret ? key.substring(0, key.length() - "|secret".length()) : key;
        List<RecordedEvent> out = applyOne(events, op, range, plain);
        if (!secret) {
            return out;
        }
        List<RecordedEvent> input = Recording.sorted(events);
        int at = -1;
        for (int i = 0; i < out.size() && at < 0; i++) {
            RecordedEvent e = out.get(i);
            if ("CAPTURE".equals(e.type()) && !input.contains(e) && e.ts() >= 0) {
                at = i;
            }
        }
        if (at < 0) {
            return out;
        }
        RecordedEvent capture = out.get(at);
        RecordedEvent mark = logicEvent(capture, "secret|" + capture.value(), capture.ts() - 1);
        if (at == 0) {
            List<RecordedEvent> first = new ArrayList<>();
            first.add(mark);
            first.addAll(out);
            return first;
        }
        return insertAfter(out, at - 1, logicEvent(capture, "secret|" + capture.value(), out.get(at - 1).ts() + 1));
    }

    private static List<RecordedEvent> applyOne(List<RecordedEvent> events, Op op, Rerecord.Range range, String key) {
        List<RecordedEvent> sorted = Recording.sorted(events);
        List<RecordingAnalyzer.Step> steps = RecordingAnalyzer.steps(sorted);
        if (range.to() > steps.size()) {
            throw new IllegalArgumentException("The recording has " + steps.size() + " steps; there is no step " + range.to());
        }
        List<RecordingAnalyzer.Step> chosen = steps.subList(range.from() - 1, range.to());
        int first = chosen.get(0).first();
        int last = chosen.get(chosen.size() - 1).last();
        if ((op == Op.LOGIC_BEFORE || op == Op.LOGIC_AFTER) && key != null && key.startsWith("set|")) {
            key = setKey(steps, key);
        }
        switch (op) {
            case DYNAMIC -> {
                if (range.from() != range.to()) {
                    throw new IllegalArgumentException("Pick one step to make dynamic");
                }
                Action a = chosen.get(0).action();
                if (a.type() != Action.Type.ENTER || a.secret()) {
                    throw new IllegalArgumentException("Only a typed value can be made dynamic; step '" + Rerecord.describe(a) + "' is not one");
                }
                String[] p = (key == null ? "" : key).split("\\|", 2);
                String template = template(p[0], p.length > 1 ? p[1] : "", a.value());
                RecordedEvent lastEvent = sorted.get(last);
                if (lastEvent.label().isBlank() && lastEvent.locator().isBlank()) {
                    throw new IllegalArgumentException("This typed value has no field name, so it cannot be replaced");
                }
                RecordedEvent changed = new RecordedEvent(sorted.get(first).ts(), lastEvent.source(), "CHANGE", lastEvent.kind(),
                        lastEvent.window(), lastEvent.label(), template, lastEvent.locator());
                return Recording.replaceRange(sorted, first, last, List.of(changed));
            }
            case DELETE -> {
                if (steps.size() - chosen.size() < 1) {
                    throw new IllegalArgumentException("A recording needs at least one step; delete the recording instead");
                }
                return Recording.replaceRange(sorted, first, last, List.of());
            }
            case REPLACE_WITH_KEY -> {
                requireForms(chosen);
                RecordedEvent press = keyEvent(sorted.get(first), key, sorted.get(first).ts());
                return Recording.replaceRange(sorted, first, last, List.of(press));
            }
            case DUPLICATE_ABOVE, DUPLICATE_BELOW -> {
                for (int i = first; i <= last; i++) {
                    if (sorted.get(i).isSecret()) {
                        throw new IllegalArgumentException("A step that holds a secret cannot be duplicated; the secret is not stored in the recording");
                    }
                }
                List<RecordedEvent> copy = new ArrayList<>();
                // copies keep their spacing but start a second after the original, so two identical clicks are not read as a double click
                long base = op == Op.DUPLICATE_BELOW ? sorted.get(last).ts() + 1000 : sorted.get(first).ts() - 1000 - (sorted.get(last).ts() - sorted.get(first).ts());
                for (int i = first; i <= last; i++) {
                    copy.add(sorted.get(i).withTs(base + (sorted.get(i).ts() - sorted.get(first).ts())).withShot(""));
                }
                List<RecordedEvent> out = new ArrayList<>();
                if (op == Op.DUPLICATE_BELOW) {
                    out.addAll(sorted.subList(0, last + 1));
                    out.addAll(copy);
                    out.addAll(sorted.subList(last + 1, sorted.size()));
                } else {
                    out.addAll(sorted.subList(0, first));
                    out.addAll(copy);
                    out.addAll(sorted.subList(first, sorted.size()));
                }
                return strictlyIncreasing(out);
            }
            case REPLACE_WITH_TEXT -> {
                requireForms(chosen);
                RecordedEvent typed = textEvent(sorted.get(last), chosen.get(chosen.size() - 1).action().label(), key, sorted.get(first).ts());
                return Recording.replaceRange(sorted, first, last, List.of(typed));
            }
            case INSERT_TEXT_AFTER -> {
                if (range.from() != range.to()) {
                    throw new IllegalArgumentException("Pick one step to type after");
                }
                requireForms(chosen);
                return insertAfter(sorted, last, textEvent(sorted.get(last), chosen.get(0).action().label(), key, sorted.get(last).ts() + 1));
            }
            case INSERT_KEY_AFTER -> {
                if (range.from() != range.to()) {
                    throw new IllegalArgumentException("Pick one step to insert after");
                }
                requireForms(chosen);
                return insertAfter(sorted, last, keyEvent(sorted.get(last), key, sorted.get(last).ts() + 1));
            }
            case CAPTURE_AFTER -> {
                if (range.from() != range.to()) {
                    throw new IllegalArgumentException("Pick one step to capture after");
                }
                return insertAfter(sorted, last, captureEvent(sorted.get(last), key, sorted.get(last).ts() + 1));
            }
            case LOGIC_AFTER -> {
                if (range.from() != range.to()) {
                    throw new IllegalArgumentException("Pick one step to add the logic step after");
                }
                return insertAfter(sorted, last, logicEvent(sorted.get(last), key, sorted.get(last).ts() + 1));
            }
            case LOGIC_BEFORE -> {
                if (range.from() != range.to()) {
                    throw new IllegalArgumentException("Pick one step to add the logic step before");
                }
                if (first == 0) {
                    List<RecordedEvent> out = new ArrayList<>();
                    out.add(logicEvent(sorted.get(0), key, sorted.get(0).ts() - 1));
                    out.addAll(sorted);
                    return out;
                }
                return insertAfter(sorted, first - 1, logicEvent(sorted.get(first), key, sorted.get(first - 1).ts() + 1));
            }
            case CAPTURE_BEFORE -> {
                if (range.from() != range.to()) {
                    throw new IllegalArgumentException("Pick one step to capture before");
                }
                if (first == 0) {
                    List<RecordedEvent> out = new ArrayList<>();
                    out.add(captureEvent(sorted.get(0), key, sorted.get(0).ts() - 1));
                    out.addAll(sorted);
                    return out;
                }
                return insertAfter(sorted, first - 1, captureEvent(sorted.get(first), key, sorted.get(first - 1).ts() + 1));
            }
            default -> throw new IllegalArgumentException("Unsupported edit " + op);
        }
    }

    /**
     * Turns what the user typed in the dialog into the text that is stored: {@code today+1} becomes {@code {today+1:dd-MMM-yyyy}}
     * where the format is the one given, else the one the recorded value was written in, else none (the default applies).
     * Text that already contains braces is kept as it is.
     */
    static String template(String expression, String format, String recorded) {
        String expr = expression == null ? "" : expression.trim();
        if (expr.isEmpty()) {
            throw new IllegalArgumentException("Give the value, for example today+1, or {requisition_number}+1");
        }
        if (expr.contains("\"") || expr.contains("\\") || expr.contains("\n")) {
            throw new IllegalArgumentException("Quotes, backslashes and line breaks cannot be used");
        }
        String text = expr;
        if (!expr.contains("{")) {
            String fmt = format == null ? "" : format.trim();
            if (fmt.isEmpty() && Expressions.isDateExpression(expr)) {
                fmt = Expressions.detectDateFormat(recorded).orElse("");
            }
            text = "{" + expr + (fmt.isEmpty() || expr.contains(":") ? "" : ":" + fmt) + "}";
        }
        checkTemplate(text);
        return text;
    }

    /** Evaluates every {...} with made-up numbers so a typo is reported now, not in the middle of a run. */
    private static void checkTemplate(String text) {
        String flat = text;
        while (true) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{([^{}]+)}").matcher(flat);
            if (!m.find()) {
                return;
            }
            String v = Expressions.evaluate(m.group(1), n -> java.util.Optional.of("1")).orElse("1");
            flat = flat.substring(0, m.start()) + v + flat.substring(m.end());
        }
    }

    /** {@code set|name|value|format}: puts the format the recording used on a bare date such as {@code today+1}. */
    private static String setKey(List<RecordingAnalyzer.Step> steps, String key) {
        String[] p = key.split("\\|", 4);
        String recorded = "";
        for (RecordingAnalyzer.Step s : steps) {
            Action a = s.action();
            if (a.type() == Action.Type.ENTER && !a.secret() && Expressions.detectDateFormat(a.value()).isPresent()) {
                recorded = a.value();
                break;
            }
        }
        String value = p.length > 2 ? p[2] : "";
        return "set|" + (p.length > 1 ? p[1] : "") + "|" + template(value, p.length > 3 ? p[3] : "", recorded);
    }

    private static void requireForms(List<RecordingAnalyzer.Step> chosen) {
        for (RecordingAnalyzer.Step s : chosen) {
            if (!s.action().isForms()) {
                throw new IllegalArgumentException("Keys can only be used on Forms steps; step '"
                        + Rerecord.describe(s.action()) + "' is in the browser");
            }
        }
    }

    /**
     * A CAPTURE event: read a field and keep it by name. {@code spec} is {@code name|field label}; leave the label blank
     * to capture whichever field is focused (highlighted) at that point. Works for browser and Forms steps alike; it
     * takes only the source and window from the neighbour, never its label or locator.
     */
    static RecordedEvent captureEvent(RecordedEvent neighbour, String spec, long ts) {
        String text = spec == null ? "" : spec.trim();
        int bar = text.indexOf('|');
        String rawName = (bar < 0 ? text : text.substring(0, bar)).trim();
        String label = bar < 0 ? "" : text.substring(bar + 1).trim();
        if (rawName.isEmpty()) {
            throw new IllegalArgumentException("Give the captured value a name, for example requisition_number");
        }
        String name = NameUtil.slug(rawName);
        return new RecordedEvent(ts, neighbour.source(), "CAPTURE", "", neighbour.window(), label, name, "");
    }

    private static final java.util.Set<String> CONDITION_OPS = java.util.Set.of(
            "is empty", "is not empty", "equals", "does not equal", "contains", "does not contain");

    /**
     * A LOGIC event: a condition, exit or message capture, written as the step text the feature file will contain.
     * {@code spec} is {@code kind|subject|operator|operand}: kind is skip, stop, capture-status or capture-page. For skip
     * and stop, subject is the variable (with or without braces), operator is one of the condition operators, and the
     * operand is left out for "is empty" and "is not empty". For the captures, subject is the name to keep the message under.
     */
    static RecordedEvent logicEvent(RecordedEvent neighbour, String spec, long ts) {
        String[] p = (spec == null ? "" : spec).split("\\|", 4);
        String kind = p[0].trim();
        String subject = p.length > 1 ? p[1].trim() : "";
        String op = p.length > 2 ? p[2].trim() : "";
        String operand = p.length > 3 ? p[3].trim() : "";
        for (String part : new String[] {subject, operand}) {
            if (part.contains("\"") || part.contains("\\") || part.contains("\n")) {
                throw new IllegalArgumentException("Quotes, backslashes and line breaks cannot be used in a condition");
            }
        }
        String text;
        switch (kind) {
            case "capture-status", "capture-page" -> {
                if (subject.isEmpty()) {
                    throw new IllegalArgumentException("Give the message a name, for example msg");
                }
                String name = NameUtil.slug(subject);
                text = "capture-status".equals(kind)
                        ? "the user captures the Forms status bar message as \"" + name + "\""
                        : "the user captures the page message as \"" + name + "\"";
            }
            case "status-error" -> text = "the Forms status bar should show no error";
            case "page-error" -> text = "the page should show no error";
            case "secret" -> {
                if (!subject.matches("[A-Za-z][A-Za-z0-9_.-]*")) {
                    throw new IllegalArgumentException("Give the name the value is captured under, for example requisition_number");
                }
                text = "the user marks \"" + subject + "\" as secret";
            }
            case "set" -> {
                if (!subject.matches("[A-Za-z][A-Za-z0-9_.-]*")) {
                    throw new IllegalArgumentException("Give the variable a name made of letters, digits and _, for example needby");
                }
                if (op.isEmpty() || op.contains("\"") || op.contains("\\") || op.contains("\n")) {
                    throw new IllegalArgumentException("Give the value, for example {today+1}. Quotes, backslashes and line breaks cannot be used");
                }
                checkTemplate(op);
                text = "the user sets the value \"" + subject + "\" to \"" + op + "\"";
            }
            case "skip", "stop" -> {
                if (subject.isEmpty()) {
                    throw new IllegalArgumentException("Give the variable to test, for example {requisition_number}");
                }
                if (!CONDITION_OPS.contains(op)) {
                    throw new IllegalArgumentException("Operator must be one of " + CONDITION_OPS);
                }
                boolean needsOperand = !op.equals("is empty") && !op.equals("is not empty");
                if (needsOperand && operand.isEmpty()) {
                    throw new IllegalArgumentException("Give the value to compare with, or use 'is empty' / 'is not empty'");
                }
                String variable = subject.startsWith("{") ? subject : "{" + subject + "}";
                text = "the user " + ("skip".equals(kind) ? "skips the rest of the item" : "stops the scenario") + " if \""
                        + variable + "\" " + op + (needsOperand ? " \"" + operand + "\"" : "");
            }
            default -> throw new IllegalArgumentException("Unknown logic step '" + kind + "'");
        }
        return new RecordedEvent(ts, neighbour.source(), "LOGIC", "", neighbour.window(), "", text, "");
    }

    /**
     * A typed value for a Forms field: {@code spec} is {@code field label|value}. A blank label means the field of the
     * step the edit is made on (for example the click on the Item field). The value may contain {variables} and dates.
     * A secret field is refused: its value would be written into the recording file.
     */
    static RecordedEvent textEvent(RecordedEvent neighbour, String neighbourLabel, String spec, long ts) {
        String text = spec == null ? "" : spec;
        int bar = text.indexOf('|');
        String label = (bar < 0 ? "" : text.substring(0, bar)).trim();
        String value = bar < 0 ? text : text.substring(bar + 1);
        if (label.isEmpty()) {
            label = neighbourLabel == null ? "" : neighbourLabel.trim();
        }
        if (label.isEmpty()) {
            throw new IllegalArgumentException("Give the field name as shown on screen, for example Item");
        }
        if (SecretLabels.looksSecret(label)) {
            throw new IllegalArgumentException("'" + label + "' looks like a secret field. Secrets are never written into a recording; set it in the configuration");
        }
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Give the value to type");
        }
        if (value.contains("\"") || value.contains("\\") || value.contains("\n") || value.contains("\t")) {
            throw new IllegalArgumentException("Quotes, backslashes, tabs and line breaks cannot be used in a typed value");
        }
        if (value.contains("{")) {
            checkTemplate(value);
        }
        return new RecordedEvent(ts, RecordedEvent.FORMS, "CHANGE", "FIELD", neighbour.window(), label, value, "");
    }

    /** A KEY event that carries only the window, never a label or locator from a neighbour (which could be a secret field). */
    private static RecordedEvent keyEvent(RecordedEvent neighbour, String key, long ts) {
        KeyNames.parse(key); // fails with a clear message for a name it cannot send
        return new RecordedEvent(ts, RecordedEvent.FORMS, "KEY", "", neighbour.window(), "", key.trim(), "");
    }

    /** Keeps the order as it is and moves any event that is not later than the one before it on by a millisecond. */
    private static List<RecordedEvent> strictlyIncreasing(List<RecordedEvent> in) {
        List<RecordedEvent> out = new ArrayList<>();
        long previous = Long.MIN_VALUE;
        for (RecordedEvent e : in) {
            RecordedEvent next = e.ts() <= previous ? e.withTs(previous + 1) : e;
            out.add(next);
            previous = next.ts();
        }
        return out;
    }

    /** Inserts after {@code index}; later events move on by one millisecond where needed so time order stays strict. */
    private static List<RecordedEvent> insertAfter(List<RecordedEvent> sorted, int index, RecordedEvent added) {
        List<RecordedEvent> out = new ArrayList<>(sorted.subList(0, index + 1));
        out.add(added);
        long previous = added.ts();
        for (RecordedEvent e : sorted.subList(index + 1, sorted.size())) {
            RecordedEvent next = e.ts() <= previous ? e.withTs(previous + 1) : e;
            out.add(next);
            previous = next.ts();
        }
        return out;
    }
}
