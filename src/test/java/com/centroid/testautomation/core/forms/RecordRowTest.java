package com.centroid.testautomation.core.forms;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RecordRowTest {

    private static String field(String label, int x, int y) {
        return String.join("\t", "FIELD", "W", label, "", "" + x, "" + y, "80", "20", "true", "false", "T");
    }

    @Test
    void picksTheFieldOnTheCurrentRowOfAGridColumn() {
        FormsSnapshot grid = FormsSnapshot.parse(List.of(field("Item", 10, 100), field("Qty", 200, 100),
                field("Item", 10, 120), field("Qty", 200, 120), field("Supplier", 10, 300)));
        assertEquals(1, RecordRow.index(grid, "W", "Item", 120));
        assertEquals(1, RecordRow.index(grid, "W", "Qty", 120));
        assertEquals(0, RecordRow.index(grid, "W", "Supplier", 120)); // one field: not part of the grid
    }

    @Test
    void sameNameInDifferentColumnsIsNotAGrid() {
        FormsSnapshot form = FormsSnapshot.parse(List.of(field("Site", 10, 100), field("Site", 300, 200)));
        assertEquals(0, RecordRow.index(form, "W", "Site", 200));
    }

    @Test
    void tabsFromTheStartOfTheNewLineToTheAnchor() {
        int[] tabs = {0};
        var at = RecordRow.awaitAnchor(() -> Optional.of(FormsSnapshot.parse(List.of(
                        cell("Num", 10, tabs[0] == 0), cell("Type", 60, tabs[0] == 1), cell("Item", 160, tabs[0] == 2)))),
                "W", "Item", () -> tabs[0]++, () -> { });
        assertEquals(120, at.orElseThrow().y());
        assertEquals(2, tabs[0]);
    }

    private static String cell(String label, int x, boolean focused) {
        return String.join("\t", "FIELD", "W", label, "", "" + x, "120", "40", "20", "true", "" + focused, "T");
    }
}
