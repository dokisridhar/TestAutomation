package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FormsSnapshotLabelTest {

    @Test
    void flexfieldSegmentLabelsMatchTheShortName() {
        assertEquals("Account", FormsSnapshot.baseLabel("Account REQUIRED List Values: Cash"));
        assertEquals("Department", FormsSnapshot.baseLabel("Department REQUIRED List Values"));
        assertEquals("Account Alias", FormsSnapshot.baseLabel("Account Alias List Values"));
        assertTrue(FormsSnapshot.sameLabel("Company REQUIRED List Values: Operations", "Company"));
    }

    @Test
    void buttonHintIsIgnored() {
        assertTrue(FormsSnapshot.sameLabel("OK ALT O", "OK"));
        assertTrue(FormsSnapshot.sameLabel("Find alt i", "Find"));
        assertFalse(FormsSnapshot.sameLabel("Cancel ALT C", "Clear"));
    }

    @Test
    void gridLabelsKeepTheirMeaning() {
        assertEquals("Account Required", FormsSnapshot.baseLabel("Account RequiredList of Values"));
        assertEquals("Account Required", FormsSnapshot.baseLabel("Account Required"));
        assertFalse(FormsSnapshot.sameLabel("Account Required", "Account"));
    }
}
