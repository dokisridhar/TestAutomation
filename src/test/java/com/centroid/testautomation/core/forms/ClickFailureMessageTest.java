package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClickFailureMessageTest {

    @Test
    void showsTheAgentReasonAndTheFallbackFailure() {
        Throwable sikuli = new IllegalStateException("SikuliX 2.0.5 ships Intel-only OpenCV libraries");
        IllegalStateException e = BaseFormsPage.clickFailure("OK", 839, 567,
                "nearest agent control is 299 px from the recorded position (limit 250 px)", sikuli);
        String m = e.getMessage();
        assertTrue(m.contains("Could not click 'OK' at 839,567"), m);
        assertTrue(m.contains("299 px from the recorded position"), m);
        assertTrue(m.contains("Intel-only OpenCV"), m);
        assertSame(sikuli, e.getCause());
    }

    @Test
    void saysWhenTheAgentWasNotTried() {
        IllegalStateException e = BaseFormsPage.clickFailure("OK", 1, 2, null, new RuntimeException("boom"));
        assertTrue(e.getMessage().contains("the agent was not tried"), e.getMessage());
        assertEquals("boom", e.getCause().getMessage());
    }
}
