package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.forms.KeyNames;

import java.util.ArrayList;
import java.util.List;

/**
 * Edits a saved recording by step (numbered from 1 as the GUI shows them). Pure logic on the event list: the caller
 * backs up and saves the file (see {@link Rerecord#save}). Key presses only make sense in Forms, so keys are only
 * written for, or next to, Forms steps. Secret values are never read or copied.
 */
public final class StepEdit {

    public enum Op { DELETE, REPLACE_WITH_KEY, INSERT_KEY_AFTER }

    private StepEdit() {
    }

    public static Op op(String name) {
        return switch (name == null ? "" : name) {
            case "delete" -> Op.DELETE;
            case "replace" -> Op.REPLACE_WITH_KEY;
            case "insert" -> Op.INSERT_KEY_AFTER;
            default -> throw new IllegalArgumentException("Unknown edit '" + name + "' (use delete, replace or insert)");
        };
    }

    /** @return the edited event list; the input is not changed */
    public static List<RecordedEvent> apply(List<RecordedEvent> events, Op op, Rerecord.Range range, String key) {
        List<RecordedEvent> sorted = Recording.sorted(events);
        List<RecordingAnalyzer.Step> steps = RecordingAnalyzer.steps(sorted);
        if (range.to() > steps.size()) {
            throw new IllegalArgumentException("The recording has " + steps.size() + " steps; there is no step " + range.to());
        }
        List<RecordingAnalyzer.Step> chosen = steps.subList(range.from() - 1, range.to());
        int first = chosen.get(0).first();
        int last = chosen.get(chosen.size() - 1).last();
        switch (op) {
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
            case INSERT_KEY_AFTER -> {
                if (range.from() != range.to()) {
                    throw new IllegalArgumentException("Pick one step to insert after");
                }
                requireForms(chosen);
                return insertAfter(sorted, last, keyEvent(sorted.get(last), key, sorted.get(last).ts() + 1));
            }
            default -> throw new IllegalArgumentException("Unsupported edit " + op);
        }
    }

    private static void requireForms(List<RecordingAnalyzer.Step> chosen) {
        for (RecordingAnalyzer.Step s : chosen) {
            if (!s.action().isForms()) {
                throw new IllegalArgumentException("Keys can only be used on Forms steps; step '"
                        + Rerecord.describe(s.action()) + "' is in the browser");
            }
        }
    }

    /** A KEY event that carries only the window, never a label or locator from a neighbour (which could be a secret field). */
    private static RecordedEvent keyEvent(RecordedEvent neighbour, String key, long ts) {
        KeyNames.parse(key); // fails with a clear message for a name it cannot send
        return new RecordedEvent(ts, RecordedEvent.FORMS, "KEY", "", neighbour.window(), "", key.trim(), "");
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
