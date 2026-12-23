package com.centroid.testautomation.core.forms;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SelectLinesTest {

    /** A grid of {@code rows} boxes where the first {@code state.length} rows hold a line. */
    private static List<FormsSnapshot.Element> grid(int rows, boolean[] state) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < rows; i++) {
            String y = "" + (227 + i * 28);
            // the unlabelled wrapper the applet reports next to each box
            out.add(String.join("\t", "CHECK", "W", "", "", "17", y, "22", "28", "true", "false", "Wrapper"));
            out.add(String.join("\t", "CHECK", "W", "Select Line", "" + (i < state.length && state[i]), "17", y,
                    "19", "23", "" + (i < state.length), "false", "Box"));
        }
        return SelectLines.boxes(FormsSnapshot.parse(out), "W");
    }

    private static int run(int rows, boolean[] state, List<Integer> clicks) {
        return SelectLines.all("W", () -> grid(rows, state), i -> {
            clicks.add(i);
            state[i] = !state[i];
            return "";
        }, () -> { });
    }

    @Test
    void ticksEveryLineAndLeavesEmptyRowsAlone() {
        boolean[] state = {false, false, false};
        List<Integer> clicks = new ArrayList<>();
        assertEquals(3, run(9, state, clicks));
        assertEquals(List.of(0, 1, 2), clicks);
    }

    @Test
    void doesNotClickATickedBox() {
        boolean[] state = {true, false};
        List<Integer> clicks = new ArrayList<>();
        assertEquals(2, run(9, state, clicks));
        assertEquals(List.of(1), clicks);
    }

    @Test
    void setsOneLineAndLeavesItIfAlreadySet() {
        boolean[] state = {false, false};
        List<Integer> clicks = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            SelectLines.line("W", 2, true, () -> grid(9, state), n -> {
                clicks.add(n);
                state[n] = !state[n];
                return "";
            }, () -> { });
        }
        assertEquals(List.of(1), clicks);
        assertThrows(IllegalStateException.class,
                () -> SelectLines.line("W", 3, true, () -> grid(9, state), n -> "", () -> { }));
    }

    @Test
    void refusesAFullBlockBecauseThereMayBeMoreLines() {
        boolean[] state = new boolean[3];
        List<Integer> clicks = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> run(3, state, clicks));
        assertEquals(List.of(), clicks);
    }

    @Test
    void failsWhenFindReturnedNothing() {
        assertThrows(IllegalStateException.class, () -> run(9, new boolean[0], new ArrayList<>()));
    }

    @Test
    void failsWhenAClickDoesNotTickTheBox() {
        boolean[] state = {false, false};
        assertThrows(IllegalStateException.class,
                () -> SelectLines.all("W", () -> grid(9, state), i -> "", () -> { }));
        assertEquals("[false, false]", Arrays.toString(state));
    }
}
