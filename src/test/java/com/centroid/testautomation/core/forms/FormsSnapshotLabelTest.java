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
    void readOnlyFlexfieldSegmentsMatchTheShortNameWhateverTheirValue() {
        assertEquals("Company", FormsSnapshot.baseLabel("Company REQUIRED: Operations"));
        assertEquals("Sub-Account", FormsSnapshot.baseLabel("Sub-Account REQUIRED: No Sub Account"));
        assertTrue(FormsSnapshot.sameLabel("Account REQUIRED: Accounts Payable Clearing", "Account"));
        assertFalse(FormsSnapshot.sameLabel("Accrual", "PO Accrual Account"));
        assertEquals("Requisition : Number", FormsSnapshot.baseLabel("Requisition : Number"));
    }

    @Test
    void agentAndClientUseTheSameRule() throws Exception {
        // the agent is compiled apart, for the Java of the Forms client
        var built = new java.io.File("target/classes/forms-agent-bytecode").toURI().toURL();
        try (var loader = new java.net.URLClassLoader(new java.net.URL[] {built})) {
            var agent = loader.loadClass("com.centroid.testautomation.agent.FormsAgent")
                    .getDeclaredMethod("baseLabel", String.class);
            agent.setAccessible(true);
            for (String label : new String[] {"Company REQUIRED: Operations", "Account REQUIRED List Values: Cash",
                    "Account RequiredList of Values", "Account Required", "OK ALT O", "Requisition : Number"}) {
                assertEquals(FormsSnapshot.baseLabel(label), agent.invoke(null, label), label);
            }
        }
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
