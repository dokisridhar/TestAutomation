package com.centroid.testautomation.core;

import java.util.Optional;

/**
 * Per-thread scenario state shared between test hooks and the framework.
 *
 * <p>Keeps {@code src/main} free of Cucumber types: Hooks register an {@link AttachmentSink}
 * that forwards screenshots to {@code io.cucumber.java.Scenario#attach}.
 */
public final class ScenarioContext {

    /** Receives report attachments (e.g. audit screenshots) for the active scenario. */
    @FunctionalInterface
    public interface AttachmentSink {
        void attach(byte[] data, String mediaType, String name);
    }

    private record State(String scenarioName, String scenarioId, AttachmentSink sink) {
    }

    private static final ThreadLocal<State> CURRENT = new ThreadLocal<>();

    private ScenarioContext() {
    }

    public static void start(String scenarioName, String scenarioId, AttachmentSink sink) {
        CURRENT.set(new State(scenarioName, scenarioId, sink));
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static boolean isActive() {
        return CURRENT.get() != null;
    }

    public static String scenarioName() {
        State s = CURRENT.get();
        return s == null ? "no-scenario" : s.scenarioName();
    }

    public static String scenarioId() {
        State s = CURRENT.get();
        return s == null ? "no-scenario" : s.scenarioId();
    }

    public static Optional<AttachmentSink> sink() {
        State s = CURRENT.get();
        return s == null ? Optional.empty() : Optional.ofNullable(s.sink());
    }

    /** Converts free text into a safe file/folder name. */
    public static String sanitize(String text) {
        String cleaned = text == null ? "unnamed" : text.replaceAll("[^A-Za-z0-9._-]+", "_");
        cleaned = cleaned.replaceAll("_+", "_").replaceAll("^_|_$", "");
        if (cleaned.isEmpty()) {
            cleaned = "unnamed";
        }
        return cleaned.length() > 80 ? cleaned.substring(0, 80) : cleaned;
    }
}
