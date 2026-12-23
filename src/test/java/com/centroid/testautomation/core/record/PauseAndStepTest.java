package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.PlaybackControl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PauseAndStepTest {

    @TempDir
    Path dir;

    @AfterEach
    void restore() {
        System.clearProperty("ta.run.dir");
        System.clearProperty("playback.pause.on.failure");
    }

    private static RecordedEvent click(long ts, String label) {
        return new RecordedEvent(ts, RecordedEvent.FORMS, "CLICK", "BUTTON", "Forms main frame", label, "", "");
    }

    private static Action select(String window, String label) {
        return new Action(Action.Type.SELECT, RecordedEvent.FORMS, window, label, "", "", false);
    }

    @Test
    void removeLastStepDropsOnlyThatStep() {
        var kept = RecordSession.withoutLastStep(List.of(click(1, "Find"), click(2000, "Create")));
        assertEquals(List.of("Find"), kept.stream().map(RecordedEvent::label).toList());
        assertEquals(0, RecordSession.withoutLastStep(kept).size());
    }

    @Test
    void launcherClicksAreOneUnitThatKeepsTheStepNumbers() {
        var units = StepThrough.units(List.of(select("Security Warning", "Run"), select("Security Warning", "Allow"),
                select("Navigator", "Find")));
        assertEquals(2, units.size());
        assertEquals(1, units.get(0).from());
        assertEquals(2, units.get(0).to());
        assertEquals(3, units.get(1).from());
        assertEquals(3, units.get(1).to());
    }

    @Test
    void aFailureIsNotHeldUnlessSomeoneIsWatchingAndManualIsReported() {
        System.setProperty("ta.run.dir", dir.toString());
        System.setProperty("playback.pause.on.failure", "false");
        var manual = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> PlaybackControl.guard(() -> {
            throw new IllegalStateException("stuck");
        }, manual::incrementAndGet));
        PlaybackControl.guard(() -> {
            PlaybackControl.request(PlaybackControl.dir(), "manual");
            throw new IllegalStateException("stuck");
        }, manual::incrementAndGet);
        assertEquals(1, manual.get());
    }
}
