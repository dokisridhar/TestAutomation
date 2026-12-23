package com.centroid.testautomation.core;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;


/**
 * Bounded polling for non-browser conditions (files, processes, desktop state) and for page state that
 * Playwright's own auto-waiting does not cover (for example the title). Never an unbounded {@code Thread.sleep}.
 */
public final class Waits {

    private Waits() {
    }

    /**
     * Polls {@code condition} until it returns a non-null, non-{@code false} value or the timeout elapses.
     *
     * @throws WaitTimeoutException with {@code description} when the condition is not met in time
     */
    public static <T> T until(String description, Duration timeout, Duration pollInterval, Supplier<T> condition) {
        Objects.requireNonNull(condition, "condition");
        long deadline = System.nanoTime() + timeout.toNanos();
        long pollMillis = Math.max(1, pollInterval.toMillis());
        Throwable last = null;
        while (true) {
            RunStopSignal.check(); // Stop pressed on the badge: leave the wait now, do not poll until the timeout
            try {
                T value = condition.get();
                if (value != null && !Boolean.FALSE.equals(value)) {
                    return value;
                }
            } catch (RunStopSignal.StoppedByUserException | PlaybackControl.ManualStepSignal e) {
                throw e;
            } catch (RuntimeException e) {
                last = e;
            }
            if (System.nanoTime() >= deadline) {
                throw new WaitTimeoutException(description + " (timed out after " + timeout.toSeconds() + " seconds)", last);
            }
            try {
                Thread.sleep(pollMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for: " + description, e);
            }
        }
    }

    /** Bounded pause used only where the target system needs settle time (e.g. inter-key typing delays). */
    public static void pause(Duration duration) {
        RunStopSignal.check();
        long millis = Math.max(0, Math.min(duration.toMillis(), 5_000));
        if (millis == 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during bounded pause", e);
        }
    }
}
