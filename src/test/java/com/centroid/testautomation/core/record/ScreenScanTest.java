package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.forms.FieldNames;
import com.centroid.testautomation.core.forms.FormsSnapshot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScreenScanTest {

    private static String line(String label, String text, int x, int y, int width) {
        return String.join("\t", "FIELD", "Purchase Orders - 6581", label, text, "" + x, "" + y, "" + width, "27",
                "true", "false", "oracle.forms.ui.VTextField");
    }

    private final FormsSnapshot snapshot = FormsSnapshot.parse(List.of(line("Purchase Order Number", "6581", 146, 134, 220),
            line("Purchase Order Revision", "0", 377, 134, 33), line("Password", "abc", 146, 200, 100)));

    @Test
    void readsNamesValuesAndThePaintedPrompt() {
        var fields = ScreenScan.fields(snapshot).get("Purchase Orders - 6581");
        assertEquals("6581", fields.get(0).value());
        assertEquals("", fields.get(2).value(), "secret values are not kept");
        var words = List.of(new ScreenScan.Word(80, 140, 28, 14, "PO,"), new ScreenScan.Word(112, 140, 28, 14, "Rev"),
                new ScreenScan.Word(20, 300, 40, 14, "Other"));
        assertEquals("PO, Rev", ScreenScan.promptFor(fields.get(0), fields, words));
        assertEquals("", ScreenScan.promptFor(fields.get(1), fields, words), "the PO field is in between");
    }

    @Test
    void confirmedPromptStopsTheWarning(@TempDir Path project) throws IOException {
        var screens = List.of(new ScreenScan.Screen("Purchase Orders - 6581", "", 0, 0,
                ScreenScan.fields(snapshot).get("Purchase Orders - 6581")));
        var steps = List.of(new Action(Action.Type.CAPTURE, RecordedEvent.FORMS, "Purchase Orders", "PO, Rev", "po_number", "", false));
        assertEquals(1, ScreenScan.check(steps, screens, project).size());
        FieldNames.save(project, "Purchase Orders - 6581", "PO, Rev", "Purchase Order Number");
        assertEquals("Purchase Order Number", FieldNames.lookup(project, "Purchase Orders - 7000", "PO, Rev").orElseThrow());
        assertTrue(ScreenScan.check(steps, screens, project).isEmpty());
    }
}
