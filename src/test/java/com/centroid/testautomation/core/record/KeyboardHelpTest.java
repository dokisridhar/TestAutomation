package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KeyboardHelpTest {

    @Test
    void onlyKeysThatDifferAreReported() {
        KeyboardHelp.Comparison c = KeyboardHelp.compare(List.of("Commit Ctrl+S", "Function:Actions LOV Key:Shift+Ctrl+F8",
                "Insert Record Ctrl+Insert", "Down Down", "Function Key", "OK "));
        assertEquals(3, c.read());
        assertEquals(Map.of("forms.key.insert_record", "Ctrl+Insert"), c.differences());
    }

    @Test
    void anUnreadableListReadsNothing() {
        assertEquals(0, KeyboardHelp.compare(List.of("", "OK ")).read());
    }
}
