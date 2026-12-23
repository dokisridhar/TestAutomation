package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.forms.FormsRecorder;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** From the agent's recording lines to the step text of the feature file. */
class GridStepsTest {

    private static final String W = "AutoCreate Documents";
    private long ts;

    private String line(String type, String kind, String window, String label, String value, String grid) {
        ts += 1000;
        return String.join("\t", "" + ts, type, window, kind, label, value, "C", "17", "227", "listener", grid);
    }

    private String tick(int row, boolean state, int ticked, int lines) {
        return line("CLICK", "CHECK", W, "Select Line", "",
                "row:" + row + ";state:" + state + ";ticked:" + ticked + ";lines:" + lines + ";rows:9");
    }

    private String type(String label, int row, String text) {
        return line("CHAR", "FIELD", "R", label, text, "row:" + row);
    }

    private String key(String name) {
        return line("KEY", "FIELD", "R", "", name, "");
    }

    private static List<String> steps(String... lines) {
        List<String> out = new ArrayList<>();
        for (Action a : RecordingAnalyzer.analyze(FormsRecorder.parse(List.of(lines)))) {
            out.add(RecordingGenerator.step(a, "f"));
        }
        return out;
    }

    @Test
    void tickingEveryLineIsSelectingAllLines() {
        assertEquals(List.of("in Forms the user selects all lines of \"" + W + "\""),
                steps(tick(1, false, 0, 2), tick(2, false, 1, 2)));
    }

    @Test
    void tickingSomeLinesNamesThem() {
        assertEquals(List.of("in Forms the user ticks line 2 of \"" + W + "\""), steps(tick(2, false, 0, 3)));
        assertEquals(List.of("in Forms the user unticks line 1 of \"" + W + "\""), steps(tick(1, true, 1, 3)));
    }

    @Test
    void aBoxClickedTwiceChangesNothing() {
        assertEquals(List.of(), steps(tick(1, false, 0, 3), tick(2, false, 1, 3), tick(2, true, 2, 3),
                tick(1, true, 1, 3)));
    }

    @Test
    void typingOnTheNextLineStartsANewRecord() {
        assertEquals(List.of(
                        "in Forms the user enters \"A\" in the \"Item\" field of \"R\"",
                        "in Forms the user presses \"TAB\"",
                        "in Forms the user starts a new record from the \"Item\" field of \"R\"",
                        "in Forms the user enters \"B\" in the \"Item\" field of \"R\"",
                        "in Forms the user presses \"TAB\"",
                        "in Forms the user has entered the last line"),
                steps(type("Item", 1, "A"), key("TAB"), key("DOWN"), key("TAB"), type("Item", 2, "B"), key("TAB")));
    }

    @Test
    void aGridThatScrollsKeepsItsRowAndTheKeyShowsTheNewLine() {
        List<String> out = steps(type("Item", 9, "A"), key("DOWN"), type("Item", 9, "B"));
        assertEquals("in Forms the user starts a new record from the \"Item\" field of \"R\"", out.get(1));
    }

    @Test
    void oneLineStaysAsRecorded() {
        List<String> out = steps(type("Item", 1, "A"), key("TAB"), type("Quantity", 1, "2"));
        assertEquals(3, out.size());
    }
}
