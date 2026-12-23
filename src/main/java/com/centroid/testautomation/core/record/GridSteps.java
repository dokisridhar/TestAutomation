package com.centroid.testautomation.core.record;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns what was recorded in a multi-record block into steps that playback can repeat: ticked line boxes become
 * "selects all lines" or "ticks line n", and typing on a further line becomes "starts a new record". The row of each
 * control comes from the Forms agent ({@code row:n} in the locator).
 */
final class GridSteps {

    static final String ALL = "all";
    static final String TICK = "tick";
    static final String UNTICK = "untick";
    static final String NEW = "new";
    static final String LAST = "last";

    private static final String LINE_BOX = "Select Line";
    private static final Set<String> NEXT_RECORD = Set.of("down", "shift+down");
    private static final Set<String> TABS = Set.of("tab", "shift+tab");
    private static final Set<String> ENDS_BLOCK = Set.of("ctrl+s", "f10", "f4", "commit", "save");

    private GridSteps() {
    }

    static boolean isLineBox(String kind, String label) {
        return "CHECK".equals(kind) && LINE_BOX.equalsIgnoreCase(label.trim());
    }

    static boolean sameBox(Action a, Action b) {
        return isTick(a) && isTick(b) && a.window().equals(b.window()) && hint(a, "row").equals(hint(b, "row"));
    }

    static List<RecordingAnalyzer.Step> apply(List<RecordingAnalyzer.Step> steps, int events) {
        return newLines(ticks(steps), events);
    }

    private static boolean isTick(Action a) {
        return a.type() == Action.Type.SELECT && a.isForms() && LINE_BOX.equalsIgnoreCase(a.label().trim())
                && !hint(a, "row").isEmpty();
    }

    private static String hint(Action a, String key) {
        Matcher m = Pattern.compile("(?:^|;)" + key + ":([^;]*)").matcher(a.locator());
        return m.find() ? m.group(1) : "";
    }

    private static int number(Action a, String key) {
        try {
            return Integer.parseInt(hint(a, key));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Action grid(Action like, String what, String value) {
        return new Action(Action.Type.GRID, like.source(), like.window(), what, value, "", false);
    }

    /** A run of clicks on line boxes becomes its result: every line ticked, or the lines whose box changed. */
    private static List<RecordingAnalyzer.Step> ticks(List<RecordingAnalyzer.Step> steps) {
        List<RecordingAnalyzer.Step> out = new ArrayList<>();
        int i = 0;
        while (i < steps.size()) {
            Action first = steps.get(i).action();
            if (!isTick(first)) {
                out.add(steps.get(i++));
                continue;
            }
            Map<Integer, Boolean> before = new LinkedHashMap<>();
            Map<Integer, Boolean> after = new LinkedHashMap<>();
            int end = i;
            while (end < steps.size() && isTick(steps.get(end).action())
                    && steps.get(end).action().window().equals(first.window())) {
                Action a = steps.get(end).action();
                int row = number(a, "row");
                before.putIfAbsent(row, "true".equals(hint(a, "state")));
                after.put(row, !after.getOrDefault(row, before.get(row)));
                end++;
            }
            int ticked = number(first, "ticked");
            for (Integer row : after.keySet()) {
                ticked += (after.get(row) ? 1 : 0) - (before.get(row) ? 1 : 0);
            }
            int lines = number(first, "lines");
            int from = steps.get(i).first();
            int to = steps.get(end - 1).last();
            // a full block may have more lines below, which "all lines" refuses: keep the rows one by one
            if (lines > 0 && ticked == lines && lines < number(first, "rows")) {
                out.add(new RecordingAnalyzer.Step(grid(first, ALL, ""), from, to));
            } else {
                for (Integer row : after.keySet()) {
                    if (!after.get(row).equals(before.get(row))) {
                        out.add(new RecordingAnalyzer.Step(grid(first, after.get(row) ? TICK : UNTICK, String.valueOf(row)), from, to));
                    }
                }
            }
            i = end;
        }
        return out;
    }

    /** What is known about the block being typed in. */
    private static final class Block {
        private String window;
        private String firstField;
        private int lowestRow;
        private int lastEntry = -1;
        private boolean further;
    }

    private static List<RecordingAnalyzer.Step> newLines(List<RecordingAnalyzer.Step> steps, int events) {
        List<RecordingAnalyzer.Step> out = new ArrayList<>();
        Block block = new Block();
        for (RecordingAnalyzer.Step step : steps) {
            Action a = step.action();
            String key = a.type() == Action.Type.PRESS && a.isForms() ? a.value().trim().toLowerCase(java.util.Locale.ROOT) : "";
            int row = a.type() == Action.Type.ENTER && a.isForms() ? number(a, "row") : 0;
            if (ENDS_BLOCK.contains(key) || (row > 0 && block.window != null && !block.window.equals(a.window()))) {
                close(out, block, events);
                block = new Block();
            }
            if (row > 0) {
                if (block.window == null) {
                    block.window = a.window();
                    block.firstField = a.label();
                } else {
                    int down = nextRecordPress(out, block.lastEntry);
                    // a grid that scrolls keeps the cursor on its bottom row: then only the key shows the new line
                    if (row > block.lowestRow || (down >= 0 && row == block.lowestRow && a.label().equals(block.firstField))) {
                        startLine(out, step, down);
                        block.further = true;
                    }
                }
                block.lowestRow = Math.max(block.lowestRow, row);
                block.lastEntry = out.size();
            }
            out.add(step);
        }
        close(out, block, events);
        return out;
    }

    /** Index of the Next Record key pressed after the last entry, or -1. */
    private static int nextRecordPress(List<RecordingAnalyzer.Step> out, int lastEntry) {
        for (int i = lastEntry + 1; i < out.size(); i++) {
            Action a = out.get(i).action();
            if (a.type() == Action.Type.PRESS && NEXT_RECORD.contains(a.value().trim().toLowerCase(java.util.Locale.ROOT))) {
                return i;
            }
        }
        return -1;
    }

    /** Replaces the Next Record key, and the Tabs that walked to the field, by one "starts a new record" step. */
    private static void startLine(List<RecordingAnalyzer.Step> out, RecordingAnalyzer.Step entry, int down) {
        int first = entry.first();
        int last = entry.first();
        if (down >= 0) {
            first = out.get(down).first();
            last = out.get(down).last();
            out.remove(down);
            while (down < out.size() && out.get(down).action().type() == Action.Type.PRESS
                    && TABS.contains(out.get(down).action().value().trim().toLowerCase(java.util.Locale.ROOT))) {
                last = out.remove(down).last();
            }
        }
        out.add(new RecordingAnalyzer.Step(grid(entry.action(), NEW, entry.action().label()), first, last));
    }

    /** Marks the end of a block with more than one line, after the Tabs that leave its last field. */
    private static void close(List<RecordingAnalyzer.Step> out, Block block, int events) {
        if (!block.further) {
            return;
        }
        int at = block.lastEntry + 1;
        while (at < out.size() && out.get(at).action().type() == Action.Type.PRESS
                && TABS.contains(out.get(at).action().value().trim().toLowerCase(java.util.Locale.ROOT))) {
            at++;
        }
        int event = Math.min(out.get(at - 1).last(), events - 1);
        out.add(at, new RecordingAnalyzer.Step(grid(out.get(block.lastEntry).action(), LAST, ""), event, event));
    }
}
