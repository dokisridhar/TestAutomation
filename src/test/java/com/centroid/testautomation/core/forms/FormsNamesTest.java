package com.centroid.testautomation.core.forms;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormsNamesTest {

    private static String line(String kind, String window, String label) {
        return String.join("\t", kind, window, label, "", "0", "0", "10", "10", "true", "false", "x");
    }

    private final FormsSnapshot snapshot = FormsSnapshot.parse(List.of(
            line("WINDOW", "", "Requisitions - 15919"),
            line("WINDOW", "", "Find Requisition Lines"),
            line("FIELD", "Find Requisition Lines", "RequisitionList of Values"),
            line("FIELD", "Requisitions - 15919", "Quantity Required"),
            line("FIELD", "Requisitions - 15919", "Need-By Required")));

    @Test
    void partOfAWindowAndFieldNameIsExpanded() {
        assertEquals(new FormsNames.Target("Requisitions - 15919", "Quantity Required"),
                FormsNames.match(snapshot, "requisitions -", "quantity").orElseThrow());
    }

    @Test
    void exactNamesAreKept() {
        assertEquals(new FormsNames.Target("Find Requisition Lines", "Requisition"),
                FormsNames.match(snapshot, "Find Requisition Lines", "Requisition").orElseThrow());
    }

    @Test
    void aPartThatFitsTwoIsRefused() {
        assertThrows(IllegalStateException.class, () -> FormsNames.match(snapshot, "Requisition", "Quantity"));
        assertThrows(IllegalStateException.class, () -> FormsNames.match(snapshot, "15919", "Required"));
    }

    @Test
    void aWindowThatIsNotOpenIsNotGuessed() {
        assertTrue(FormsNames.match(snapshot, "Purchase Orders", "Number").isEmpty());
    }
}
