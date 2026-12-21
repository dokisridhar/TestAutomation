package com.centroid.testautomation.core;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;

import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.support.ui.FluentWait;

/**
 * Bounded polling for non-browser conditions (files, processes, desktop state).
 *
 * <p>Built on Selenium's {@link FluentWait} so the whole framework shares one wait/poll implementation
 * and never relies on unbounded {@code Thread.sleep}.
 */
public final class Waits {

    private Waits() {
    }

    /**
     * Polls {@code condition} until it returns a non-null, non-{@code false} value or the timeout elapses.
     *
     * @throws TimeoutException with {@code description} when the condition is not met in time
     */
    public static <T> T until(String description, Duration timeout, Duration pollInterval, Supplier<T> condition) {
        Objects.requireNonNull(condition, "condition");
        return new FluentWait<>(condition)
                .withTimeout(timeout)
                .pollingEvery(pollInterval)
                .withMessage(description)
                .ignoring(RuntimeException.class, TimeoutException.class)
                .until(Supplier::get);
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
