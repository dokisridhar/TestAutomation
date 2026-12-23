package com.centroid.testautomation.core.record;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CaptureTargetTest {

    private static RecordedEvent forms(String type, String kind, String label) {
        return new RecordedEvent(1, RecordedEvent.FORMS, type, kind, "Forms main frame", label, "", "");
    }

    @Test
    void clickedFieldIsTheTargetEvenAfterADrag() {
        var events = List.of(forms("CLICK", "FIELD", "Purchase Order Number"), forms("DRAG", "", ""));
        assertEquals("Purchase Order Number", RecordSession.lastClickedField(events).orElseThrow().label());
    }

    @Test
    void aKeyAfterTheClickMeansTheFocusDecides() {
        var events = List.of(forms("CLICK", "FIELD", "Purchase Order Number"), forms("KEY", "FIELD", "Type Required"));
        assertTrue(RecordSession.lastClickedField(events).isEmpty());
    }
}
