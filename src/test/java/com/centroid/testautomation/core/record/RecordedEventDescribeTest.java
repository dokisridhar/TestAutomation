package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class RecordedEventDescribeTest {

    @Test
    public void describesAnEventWithItsDetails() {
        String d = new RecordedEvent(1, RecordedEvent.FORMS, "CHAR", "FIELD", "Master Item", "Item", "A", "").describe();
        assertTrue(d.contains("FORMS CHAR FIELD") && d.contains("label='Item'") && d.contains("value='A'"), d);
    }

    @Test
    public void neverPutsASecretInTheLog() {
        String d = new RecordedEvent(1, RecordedEvent.OAF, "CHANGE", "PASSWORD", "Login", "Password", "hunter2", "id:pw").describe();
        assertFalse(d.contains("hunter2"), d);
        assertTrue(d.contains("value='*'"), d);
    }
}
