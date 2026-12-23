package com.centroid.testautomation.core;

/**
 * "Stop" requested by the person watching a playback (the Stop button on the desktop badge). Sticky for the whole
 * test JVM: the current scenario fails at its next step and every later scenario fails at once, so the run ends.
 * It never interrupts a click or keystroke in flight, and it is checked in {@link Waits#pause} too.
 */
public final class RunStopSignal {

    /** Thrown at the next checkpoint after Stop was pressed. */
    public static final class StoppedByUserException extends RuntimeException {
        public StoppedByUserException() {
            super("Test stopped by the user (Stop button).");
        }
    }

    private static volatile boolean requested;

    private RunStopSignal() {
    }

    public static void request() {
        requested = true;
    }

    /** Test use only: the signal is otherwise sticky for the JVM. */
    static void reset() {
        requested = false;
    }

    public static boolean isRequested() {
        return requested;
    }

    /** @throws StoppedByUserException when Stop was pressed */
    public static void check() {
        PlaybackControl.checkManual();
        if (requested) {
            throw new StoppedByUserException();
        }
    }
}
