package com.centroid.testautomation.core;

import com.centroid.testautomation.core.config.ConfigManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pause, step forward and hand-over during a playback. The desktop badge and the GUI (a different process) both talk to
 * the test JVM through two small files in {@code <run dir>/control}: {@code PAUSE} (present = hold before the next
 * step) and {@code ACTION} ({@code next}, {@code manual}, {@code retry} or {@code fail}). {@code STATE} tells the GUI
 * what the playback is waiting for. A step cannot be run backwards; the step-through mode does that.
 */
public final class PlaybackControl {

    private static final Logger LOG = LoggerFactory.getLogger(PlaybackControl.class);

    /** Thrown at the next checkpoint when the person says they have done the running step by hand. */
    public static final class ManualStepSignal extends RuntimeException {
        ManualStepSignal() {
            super("The step was done by hand");
        }
    }

    private static final ThreadLocal<Boolean> GUARDED = ThreadLocal.withInitial(() -> false);
    private static volatile String step = "";
    private static volatile boolean skipNext;
    private static volatile Consumer<String> notice = text -> { };
    private static boolean started;

    private PlaybackControl() {
    }

    public static Path dir() {
        return Path.of(System.getProperty("ta.run.dir", "target/run"), "control");
    }

    /** Used by the badge and the GUI. @param action pause, resume, next, manual, retry or fail */
    public static void request(Path dir, String action) {
        try {
            Files.createDirectories(dir);
            switch (action) {
                case "pause" -> Files.writeString(dir.resolve("PAUSE"), "pause");
                case "resume" -> Files.deleteIfExists(dir.resolve("PAUSE"));
                case "next", "manual", "retry", "fail" -> Files.writeString(dir.resolve("ACTION"), action);
                default -> throw new IllegalArgumentException("Unknown playback action: " + action);
            }
        } catch (IOException e) {
            LOG.warn("Could not send '{}' to the playback: {}", action, e.getMessage());
        }
    }

    public static void clear(Path dir) {
        for (String f : new String[] {"PAUSE", "ACTION", "STATE"}) {
            delete(dir.resolve(f));
        }
    }

    /** Where "paused" and "failed" messages are shown (the badge); null text means running again. */
    public static synchronized void listener(Consumer<String> shown) {
        notice = shown == null ? text -> { } : shown;
        if (!started) { // a pause left over from an earlier run must not hold this one
            clear(dir());
            started = true;
        }
    }

    /** Called before every step: holds while paused. */
    public static void atStepBoundary(String label) {
        step = label == null ? "" : label;
        skipNext = false;
        delete(dir().resolve("ACTION"));
        if (!Files.exists(dir().resolve("PAUSE"))) {
            return;
        }
        String action = await("paused", "PAUSED before " + step, true);
        if ("manual".equals(action)) {
            skipNext = true; // PAUSE stays, so the run holds again before the step after it
        }
        resumed();
    }

    /**
     * Runs one automated action of a step. When it fails and the person is watching (Pause was pressed, or
     * {@code playback.pause.on.failure}), it waits for Retry, Done by hand or Fail instead of failing at once.
     *
     * @param onManual called when the person did the action, so the report can say so
     */
    public static void guard(Runnable action, Runnable onManual) {
        if (skipNext) {
            onManual.run();
            return;
        }
        while (true) {
            delete(dir().resolve("ACTION"));
            GUARDED.set(true);
            try {
                action.run();
                return;
            } catch (RunStopSignal.StoppedByUserException e) {
                throw e;
            } catch (RuntimeException | AssertionError e) {
                GUARDED.set(false);
                if ("manual".equals(read())) {
                    onManual.run();
                    return;
                }
                if (!Files.exists(dir().resolve("PAUSE"))
                        && (!ConfigManager.getInstance().getBoolean("playback.pause.on.failure", false)
                        || ConfigManager.getInstance().getBoolean("browser.headless", false))) {
                    throw e;
                }
                LOG.warn("Step failed, waiting for Retry, Done by hand or Fail: {}", e.getMessage());
                String choice = await("failed", "STUCK at " + step, false);
                resumed();
                if ("manual".equals(choice)) {
                    onManual.run();
                    return;
                }
                if (!"retry".equals(choice)) {
                    throw e;
                }
            } finally {
                GUARDED.set(false);
            }
        }
    }

    /** Checkpoint inside waits and Forms input: leaves the running action when the person has done it. */
    static void checkManual() {
        if (GUARDED.get() && "manual".equals(read())) {
            throw new ManualStepSignal();
        }
    }

    /** @return the action that ended the wait; "resume" when PAUSE was removed, "fail" after the time limit */
    private static String await(String state, String message, boolean paused) {
        delete(dir().resolve("ACTION"));
        write(state + "\t" + message);
        notice.accept(message);
        LOG.info("{}", message);
        long limit = System.nanoTime() + Duration.ofMinutes(ConfigManager.getInstance()
                .getInt("playback.pause.max.minutes", 30)).toNanos();
        while (System.nanoTime() < limit) {
            if (RunStopSignal.isRequested()) {
                resumed();
                throw new RunStopSignal.StoppedByUserException();
            }
            String action = read();
            if (paused ? "next".equals(action) || "manual".equals(action) : "retry".equals(action)
                    || "manual".equals(action) || "fail".equals(action)) {
                delete(dir().resolve("ACTION"));
                return action;
            }
            if (paused && !Files.exists(dir().resolve("PAUSE"))) {
                return "resume";
            }
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "fail";
            }
        }
        LOG.warn("Waited the whole playback.pause.max.minutes; carrying on");
        delete(dir().resolve("PAUSE"));
        return paused ? "resume" : "fail";
    }

    private static void resumed() {
        delete(dir().resolve("STATE"));
        notice.accept(null);
    }

    private static String read() {
        try {
            Path f = dir().resolve("ACTION");
            return Files.exists(f) ? Files.readString(f).trim() : "";
        } catch (IOException e) {
            return "";
        }
    }

    private static void write(String state) {
        try {
            Files.createDirectories(dir());
            Files.writeString(dir().resolve("STATE"), state);
        } catch (IOException e) {
            LOG.warn("Could not write the playback state: {}", e.getMessage());
        }
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.debug("Could not delete {}: {}", file, e.getMessage());
        }
    }
}
