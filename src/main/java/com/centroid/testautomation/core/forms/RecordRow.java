package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.Waits;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The record (grid line) being entered in a multi-record block. A grid has one field per visible row, all with the same
 * name, so after {@link #next} every lookup by name picks the field on the current row. Without a current row (all
 * single-line flows) the first field is used, as before.
 */
public final class RecordRow {

    private record Row(String window, int y) {
    }

    private static final ThreadLocal<Row> CURRENT = new ThreadLocal<>();
    private static final int SAME_COLUMN_PIXELS = 4;
    /** Next Record can leave the cursor left of the anchor (Requisitions: Num, Type, then Item). */
    private static final int MAX_TABS_TO_ANCHOR = 4;
    private static final int POLLS_PER_KEY = 5;
    private static final int POLLS = 34;
    private static final Duration POLL = Duration.ofMillis(300);

    private RecordRow() {
    }

    public static void clear() {
        CURRENT.remove();
    }

    /** Index, as the agent counts them, of the field to use for {@code label}; 0 unless it is a grid column. */
    public static int index(FormsSnapshot snapshot, String window, String label) {
        Row row = CURRENT.get();
        if (row == null || !row.window().equalsIgnoreCase(window.trim())) {
            return 0;
        }
        return index(snapshot, window, label, row.y());
    }

    static int index(FormsSnapshot snapshot, String window, String label, int rowY) {
        List<FormsSnapshot.Element> named = named(snapshot, window, label);
        int best = 0;
        for (int i = 0; i < named.size(); i++) {
            FormsSnapshot.Element e = named.get(i);
            boolean column = named.stream().anyMatch(o -> o != e && Math.abs(o.x() - e.x()) <= SAME_COLUMN_PIXELS && o.y() != e.y());
            if (column && Math.abs(e.y() - rowY) < Math.abs(named.get(best).y() - rowY)) {
                best = i;
            }
        }
        return best;
    }

    /** Text shown by the field a step for {@code label} works on: the current row's, else every field of that name. */
    public static List<String> values(FormsSnapshot snapshot, String window, String label) {
        if (CURRENT.get() == null) {
            return snapshot.values(window, label);
        }
        List<FormsSnapshot.Element> named = named(snapshot, window, label);
        if (named.isEmpty()) {
            return List.of();
        }
        String text = named.get(index(snapshot, window, label)).text().trim();
        return text.isEmpty() ? List.of() : List.of(text);
    }

    private static List<FormsSnapshot.Element> named(FormsSnapshot snapshot, String window, String label) {
        return snapshot.elements().stream()
                .filter(e -> !"WINDOW".equals(e.kind()) && !"LABEL".equals(e.kind()))
                .filter(e -> e.window() != null && e.window().trim().equalsIgnoreCase(window.trim())
                        && FormsSnapshot.sameLabel(e.label(), label))
                .toList();
    }

    /**
     * Moves to the next record: focuses {@code anchor} on the current row, runs {@code pressNextRecord}, and waits for
     * the cursor to be in an empty {@code anchor} field, pressing Tab to get there when the new line starts in an
     * earlier field. Fails rather than let the next line overwrite this one.
     */
    public static void next(String window, String anchor, Runnable pressNextRecord, Runnable pressTab) {
        FormsAgentClient agent = FormsAgentClient.getInstance();
        if (!agent.focusWhenReady(window, anchor, 0)) {
            throw new FormsElementNotFoundException("Cannot start a new line: field '" + anchor + "' in window '" + window
                    + "' was not found through the Forms agent");
        }
        pressNextRecord.run();
        FormsSnapshot.Element at = awaitAnchor(agent::snapshot, window, anchor, pressTab, () -> Waits.pause(POLL))
                .orElseThrow(() -> new IllegalStateException("Forms did not move to a new line: after Next Record the cursor "
                        + "is not in an empty '" + anchor + "' field of '" + window
                        + "'. Check the status bar for a required value or an invalid entry."));
        CURRENT.set(new Row(window.trim(), at.y()));
    }

    static Optional<FormsSnapshot.Element> awaitAnchor(Supplier<Optional<FormsSnapshot>> snapshots, String window,
                                                       String anchor, Runnable pressTab, Runnable pause) {
        int tabs = 0;
        int sinceKey = 0;
        for (int poll = 0; poll < POLLS; poll++) {
            pause.run();
            Optional<FormsSnapshot> snapshot = snapshots.get();
            Optional<FormsSnapshot.Element> at = snapshot.flatMap(s -> named(s, window, anchor).stream()
                    .filter(e -> e.focused() && e.text().isBlank()).findFirst());
            if (at.isPresent()) {
                return at;
            }
            // give Forms time to act on the last key before sending another
            if (++sinceKey >= POLLS_PER_KEY && snapshot.isPresent() && tabs < MAX_TABS_TO_ANCHOR) {
                pressTab.run();
                tabs++;
                sinceKey = 0;
            }
        }
        return Optional.empty();
    }
}
