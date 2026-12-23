package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.report.AuditScreenshotManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * Ticks the "Select Line" box of every line in a multi-record block such as AutoCreate Documents. A row that holds a
 * line has an enabled box; the box of an empty row is disabled. Only unticked boxes are clicked, because a click on a
 * ticked one would untick it. Only the rows on screen can be read, so a full block is refused.
 */
public final class SelectLines {

    private static final Logger LOG = LoggerFactory.getLogger(SelectLines.class);
    static final String LABEL = "Select Line";
    private static final int POLLS = 100;
    private static final Duration POLL = Duration.ofMillis(300);

    private SelectLines() {
    }

    public static void all(String window) {
        FormsAgentClient agent = FormsAgentClient.getInstance();
        int lines = all(window, () -> boxes(agent, window), index -> click(agent, window, index), () -> Waits.pause(POLL));
        LOG.info("DECISION agent: {} line(s) selected in '{}'", lines, window);
    }

    /** Ticks or unticks the box of one line, counted from 1 as shown on screen; does nothing if it already is. */
    public static void line(String window, int line, boolean tick) {
        FormsAgentClient agent = FormsAgentClient.getInstance();
        line(window, line, tick, () -> boxes(agent, window), index -> click(agent, window, index), () -> Waits.pause(POLL));
        LOG.info("DECISION agent: line {} {} in '{}'", line, tick ? "ticked" : "unticked", window);
    }

    static void line(String window, int line, boolean tick, Supplier<List<FormsSnapshot.Element>> boxes,
                     IntFunction<String> click, Runnable pause) {
        List<FormsSnapshot.Element> rows = awaitLines(window, boxes, pause);
        if (line < 1 || line > rows.size() || !rows.get(line - 1).enabled()) {
            throw new IllegalStateException("There is no line " + line + " on screen in '" + window + "'");
        }
        if (ticked(rows.get(line - 1)) != tick) {
            set(window, line - 1, tick, boxes, click, pause);
        }
    }

    private static void set(String window, int index, boolean tick, Supplier<List<FormsSnapshot.Element>> boxes,
                            IntFunction<String> click, Runnable pause) {
        String why = click.apply(index);
        if (!why.isEmpty()) {
            throw new IllegalStateException("Could not click the box of line " + (index + 1) + " in '" + window + "': " + why);
        }
        for (int poll = 0; poll < POLLS; poll++) {
            pause.run();
            List<FormsSnapshot.Element> rows = boxes.get();
            if (index < rows.size() && ticked(rows.get(index)) == tick) {
                return;
            }
        }
        throw new IllegalStateException("Line " + (index + 1) + " in '" + window + "' did not become "
                + (tick ? "selected" : "unselected"));
    }

    private static String click(FormsAgentClient agent, String window, int index) {
        AuditScreenshotManager.beforeFormsAction("click '" + LABEL + "' row " + (index + 1) + " in '" + window + "'");
        FormsAgentClient.ActResult result = agent.click(window, LABEL, index);
        return result.ok() ? "" : result.why();
    }

    private static List<FormsSnapshot.Element> boxes(FormsAgentClient agent, String window) {
        return boxes(agent.snapshot().orElseThrow(() -> new IllegalStateException(
                "Cannot select lines: the Forms agent gave no snapshot (is forms.agent.enabled=true?)")), window);
    }

    static List<FormsSnapshot.Element> boxes(FormsSnapshot snapshot, String window) {
        return snapshot.elements().stream()
                .filter(e -> "CHECK".equals(e.kind()) && e.window().trim().equalsIgnoreCase(window.trim())
                        && FormsSnapshot.sameLabel(e.label(), LABEL))
                .toList();
    }

    /**
     * @param click ticks the box with this index; returns why it could not, or an empty string
     * @return the number of lines, all of them ticked
     */
    static int all(String window, Supplier<List<FormsSnapshot.Element>> boxes, IntFunction<String> click, Runnable pause) {
        List<FormsSnapshot.Element> rows = awaitLines(window, boxes, pause);
        if (rows.stream().allMatch(FormsSnapshot.Element::enabled)) {
            throw new IllegalStateException("Every one of the " + rows.size() + " rows shown in '" + window + "' holds a "
                    + "line, so there may be more below. Selecting lines beyond the visible rows is not supported.");
        }
        for (int i = 0; i < rows.size(); i++) {
            if (!rows.get(i).enabled() || ticked(rows.get(i))) {
                continue;
            }
            set(window, i, true, boxes, click, pause);
        }
        // read all of them again: ticking one line must not have cleared another
        List<FormsSnapshot.Element> after = boxes.get();
        long lines = after.stream().filter(FormsSnapshot.Element::enabled).count();
        long selected = after.stream().filter(e -> e.enabled() && ticked(e)).count();
        if (lines == 0 || selected != lines) {
            throw new IllegalStateException("Only " + selected + " of " + lines + " lines are selected in '" + window + "'");
        }
        return (int) lines;
    }

    private static boolean ticked(FormsSnapshot.Element box) {
        return "true".equalsIgnoreCase(box.text().trim());
    }

    /** The boxes once a line is shown and the number of lines is the same on two reads in a row. */
    private static List<FormsSnapshot.Element> awaitLines(String window, Supplier<List<FormsSnapshot.Element>> boxes,
                                                          Runnable pause) {
        long previous = 0;
        for (int poll = 0; poll < POLLS; poll++) {
            List<FormsSnapshot.Element> rows = boxes.get();
            long lines = rows.stream().filter(FormsSnapshot.Element::enabled).count();
            if (lines > 0 && lines == previous) {
                return rows;
            }
            previous = lines;
            pause.run();
        }
        throw new IllegalStateException("No lines to select in '" + window + "': Find returned nothing, or the window "
                + "has no '" + LABEL + "' boxes");
    }
}
