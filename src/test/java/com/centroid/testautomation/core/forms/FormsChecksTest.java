package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class FormsChecksTest {

    private static final FormsSnapshot SNAPSHOT = FormsSnapshot.parse(List.of(
            "WINDOW\tRequisitions - [New]\tRequisitions - [New]\t\t0\t0\t900\t600\ttrue\tfalse\tFrame",
            "FIELD\tRequisitions - [New]\tItem\t\t10\t100\t80\t20\ttrue\ttrue\tTextField",
            "FIELD\tRequisitions - [New]\tItem\t\t10\t120\t80\t20\ttrue\tfalse\tTextField",
            "FIELD\tRequisitions - [New]\tQuantity Required\t1\t100\t100\t80\t20\ttrue\tfalse\tTextField"));

    @Test
    void windowMatchesByStartOfTitle() {
        assertTrue(FormsChecks.isOpen(SNAPSHOT, "requisitions"));
        assertFalse(FormsChecks.isOpen(SNAPSHOT, "Navigator"));
    }

    @Test
    void emptyNeedsTheFieldAndBlankRows() {
        assertTrue(FormsChecks.isEmpty(SNAPSHOT, "Requisitions - [New]", "Item"));
        assertFalse(FormsChecks.isEmpty(SNAPSHOT, "Requisitions - [New]", "Quantity Required"));
        assertFalse(FormsChecks.isEmpty(SNAPSHOT, "Requisitions - [New]", "No such field"));
    }
}
