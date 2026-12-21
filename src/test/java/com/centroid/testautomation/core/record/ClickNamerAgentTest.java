package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.centroid.testautomation.core.forms.FormsSnapshot;

import java.util.List;

import org.junit.jupiter.api.Test;

public class ClickNamerAgentTest {

    private static final String WIN = "Find Material Transactions (M1)";

    private static String line(String kind, String label, int x, int y, int w, int h) {
        return String.join("\t", kind, WIN, label, "", String.valueOf(x), String.valueOf(y), String.valueOf(w),
                String.valueOf(h), "true", "false", "oracle.forms.ui.VTextField");
    }

    private final FormsSnapshot snapshot = FormsSnapshot.parse(List.of(
            line("WINDOW", WIN, 0, 40, 700, 500),
            line("FIELD", "From Date: Transaction DatesList of Values", 300, 140, 150, 22),
            line("FIELD", "Item", 100, 240, 120, 22),
            line("BUTTON", "Find", 700, 570, 80, 28),
            line("LABEL", "From Date", 220, 140, 70, 22)));

    private static RecordedEvent click(int x, int y) {
        return new RecordedEvent(1L, RecordedEvent.FORMS, "CLICK", "", "w", "", "",
                "class:oracle.ewt.event.tracking.GlassMouseGrabProvider$Proxy;x:" + x + ";y:" + y + ";via:listener", "");
    }

    @Test
    public void aClickInsideAFieldTakesTheFieldsName() {
        assertEquals("From Date: Transaction DatesList of Values",
                ClickNamer.nameFromSnapshot(click(351, 150), snapshot, new int[] {351, 150}).label());
        assertEquals("Find", ClickNamer.nameFromSnapshot(click(740, 580), snapshot, new int[] {740, 580}).label());
    }

    @Test
    public void emptyAreasAndPlainLabelsStayUnnamed() {
        assertEquals("", ClickNamer.nameFromSnapshot(click(600, 400), snapshot, new int[] {600, 400}).label());
        assertEquals("", ClickNamer.nameFromSnapshot(click(250, 150), snapshot, new int[] {250, 150}).label());
    }
}
