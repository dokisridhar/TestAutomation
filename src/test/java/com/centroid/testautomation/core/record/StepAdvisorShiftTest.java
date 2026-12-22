package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class StepAdvisorShiftTest {
    private static StepAdvisor.Change c(int step, String op) {
        return new StepAdvisor.Change(step, op, "");
    }

    @Test
    void stepsAfterAnAddedStepMoveDown() {
        var changes = List.of(c(5, "check-after"));
        assertEquals(4, StepAdvisor.mapStep(4, changes));
        assertEquals(6, StepAdvisor.mapStep(5, changes)); // "after step 5" now goes after the added step
        assertEquals(7, StepAdvisor.mapStep(6, changes));
    }

    @Test
    void aDeletedStepPullsLaterOnesUpAndItselfGoes() {
        var changes = List.of(c(3, "delete"));
        assertEquals(-1, StepAdvisor.mapStep(3, changes));
        assertEquals(3, StepAdvisor.mapStep(4, changes));
        assertEquals(2, StepAdvisor.mapStep(2, changes));
    }

    @Test
    void severalChangesCombine() {
        var changes = List.of(c(2, "check-after"), c(4, "delete"), c(6, "capture-after"));
        assertEquals(7, StepAdvisor.mapStep(6, changes)); // +1 (step 2), -1 (step 4), +1 (step 6)
        assertEquals(10, StepAdvisor.expectedSteps(10, List.of(c(1, "type-after"), c(2, "delete"))) );
    }
}
