package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.forms.FormsSnapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

public class FormsSnapshotTest {

    private static String line(String kind, String window, String label, String text, int x, int y, boolean focused) {
        return String.join("\t", kind, window, label, text, Integer.toString(x), Integer.toString(y),
                "100", "27", "true", Boolean.toString(focused), "oracle.forms.ui.VTextField");
    }

    private final FormsSnapshot snapshot = FormsSnapshot.parse(List.of(
            line("WINDOW", "Item Search", "Item Search", "", 0, 0, false),
            line("FIELD", "Item Search", "Item", "AS18947", 22, 110, false),
            line("FIELD", "Item Search", "Item", "50:1 Oil", 22, 83, true),
            line("FIELD", "Item Search", "Description", "Sentinel Deluxe Desktop", 187, 110, false),
            line("FIELD", "Item Search", "Description", "50:1 Oil for small engines", 187, 83, false),
            line("FIELD", "Item Search", "Item", "", 22, 138, false),
            line("FIELD", "Find Items", "Item", "OTHER", 22, 83, false),
            line("BUTTON", "Find Items", "Find", "Find", 5, 5, false),
            "ERROR something",
            "",
            "FIELD\tbroken"));

    @Test
    public void skipsErrorBlankAndMalformedLines() {
        assertEquals(8, snapshot.elements().size());
    }

    @Test
    public void listsWindowsAndMatchesTitlesIgnoringCase() {
        assertTrue(snapshot.hasWindow(" item search "));
        assertFalse(snapshot.hasWindow("Find Items")); // only fields/buttons were reported for it, no WINDOW element
    }

    @Test
    public void valuesAreScopedToWindowAndOrderedTopToBottom() {
        assertEquals(List.of("50:1 Oil", "AS18947"), snapshot.values("Item Search", "Item"));
        assertEquals(List.of("OTHER"), snapshot.values("Find Items", "item"));
    }

    @Test
    public void windowTextJoinsColumnsPerRow() {
        assertEquals("50:1 Oil 50:1 Oil for small engines\nAS18947 Sentinel Deluxe Desktop",
                snapshot.windowText("Item Search"));
    }

    @Test
    public void reportsFocusAndButtons() {
        assertTrue(snapshot.hasFocusIn("Item Search"));
        assertFalse(snapshot.hasFocusIn("Find Items"));
        assertTrue(snapshot.button("Find Items", "Find").isPresent());
    }

    @Test
    public void readsNavigatorSelectionWhenWindowTitleVaries() {
        FormsSnapshot nav = FormsSnapshot.parse(List.of(
                line("WINDOW", "Navigator \u2013 Purchasing, Vision Operations (USA)", "Navigator \u2013 Purchasing, Vision Operations (USA)", "", 0, 0, false),
                line("FIELD", "Navigator \u2013 Purchasing, Vision Operations (USA)", "Hierarchy", "Change Organization", 11, 6, false),
                line("FIELD", "Navigator \u2013 Purchasing, Vision Operations (USA)", "Description", "Change Organization", 11, 34, false)));
        assertEquals("Change Organization", nav.valueInWindowStartingWith("navigator", "Description"));
        assertEquals("Change Organization", nav.valueInWindowStartingWith("Navigator", "hierarchy"));
        assertEquals("", nav.valueInWindowStartingWith("Find Items", "Description"));
        assertEquals("", nav.valueInWindowStartingWith("Navigator", "Nope"));
    }

    @Test
    public void readsListRowsAndSelection() {
        FormsSnapshot lov = FormsSnapshot.parse(List.of(
                String.join("\t", "ROW", "Organizations", "Code:CD Name:Central Depot", "selected", "0", "0", "0", "0", "true", "false", "x"),
                String.join("\t", "ROW", "Organizations", "Code:D1 Name:Singapore Distribution Center", "", "0", "1", "0", "0", "true", "false", "x"),
                String.join("\t", "ROW", "Organizations", "Code:D10 Name:Other", "", "0", "2", "0", "0", "true", "false", "x")));
        assertEquals(3, lov.rows("Organizations").size());
        assertEquals(0, lov.selectedRow("Organizations").orElseThrow().y());
        assertTrue(FormsSnapshot.rowHasCode(lov.rows("Organizations").get(1), "d1"));
        assertFalse(FormsSnapshot.rowHasCode(lov.rows("Organizations").get(2), "D1")); // D10 is not D1
        assertFalse(lov.selectedRow("Nope").isPresent());
    }

    @Test
    public void elementAtIgnoresFieldsOfWindowsHiddenBehindTheFrontOne() {
        String[] front = {"WINDOW", "Shipments", "Shipments", "", "30", "100", "800", "450", "true", "false", "x", ""};
        String[] back = {"WINDOW", "Orders", "Orders", "", "0", "80", "1100", "680", "true", "false", "x", ""};
        String[] hidden = {"FIELD", "Orders", "Category Required", "", "500", "520", "200", "40", "true", "false", "x", ""};
        String[] button = {"BUTTON", "Shipments", "Receiving Controls", "", "300", "500", "200", "30", "true", "false", "x", ""};
        FormsSnapshot snap = FormsSnapshot.parse(List.of(String.join("\t", front), String.join("\t", back),
                String.join("\t", hidden), String.join("\t", button)));
        assertEquals("Receiving Controls", snap.elementAt(400, 510).orElseThrow().label());
        assertTrue(snap.elementAt(510, 530).isEmpty()); // inside Shipments, on no control: not the hidden field
    }
}
