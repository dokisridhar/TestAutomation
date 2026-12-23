package com.centroid.testautomation.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TabStepsTest {

    private static final List<String> STEPS = List.of(
            "And the user enters \"AS54888\" in the \"Item\" field",
            "And the user selects \"Search\"",
            "And the user enters \"1\" in the \"Qty\" field",
            "And the user presses \"Tab\"",
            "And in Forms the user enters \"2\" in the \"Line\" field of \"Lines\"");

    @Test
    void reportsTypingStepsWithoutATabWhileAutoTabIsOff() {
        assertEquals(List.of(1, 5), TabSteps.missing(STEPS, false, false));
        assertEquals(List.of(5), TabSteps.missing(STEPS, true, false));
        assertEquals(List.of(), TabSteps.missing(STEPS, true, true));
    }
}
