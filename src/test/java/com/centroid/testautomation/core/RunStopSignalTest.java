package com.centroid.testautomation.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RunStopSignalTest {

    @AfterEach
    void clear() {
        RunStopSignal.reset();
    }

    @Test
    void checkPassesUntilStopIsRequestedThenStaysStopped() {
        assertDoesNotThrow(RunStopSignal::check);
        RunStopSignal.request();
        assertThrows(RunStopSignal.StoppedByUserException.class, RunStopSignal::check);
        assertThrows(RunStopSignal.StoppedByUserException.class, () -> Waits.pause(java.time.Duration.ofMillis(1)));
    }
}
