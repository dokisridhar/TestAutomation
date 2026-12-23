package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.WaitTimeoutException;
import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.config.ConfigManager;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/** Checks of the open applet through the Forms agent: which windows are showing and whether fields are empty. */
public final class FormsChecks {

    private FormsChecks() {
    }

    /** True when an open window's title starts with {@code title} (case-insensitive). */
    static boolean isOpen(FormsSnapshot snapshot, String title) {
        String wanted = title.trim().toLowerCase(Locale.ROOT);
        return snapshot.windows().stream().anyMatch(w -> w.trim().toLowerCase(Locale.ROOT).startsWith(wanted));
    }

    /** True when the field exists and every visible row of it is blank. A missing field is not "empty". */
    static boolean isEmpty(FormsSnapshot snapshot, String window, String label) {
        List<FormsSnapshot.Element> fields = snapshot.fields(window, label);
        return !fields.isEmpty() && fields.stream().allMatch(f -> f.text().isBlank());
    }

    public static void awaitOpen(String title) {
        await("the '" + title + "' window to be open", s -> isOpen(s, title));
    }

    public static void awaitClosed(String title) {
        await("the '" + title + "' window to close", s -> !isOpen(s, title));
    }

    public static void awaitEmpty(String window, String label) {
        await("an empty '" + label + "' field in '" + window + "'", s -> isEmpty(s, window, label));
    }

    /** Waits for the condition; fails with the open window titles. No snapshot never counts as a pass. */
    private static void await(String what, Predicate<FormsSnapshot> condition) {
        FormsAgentClient agent = FormsAgentClient.getInstance();
        List<String>[] seen = new List[] {List.of()};
        try {
            Waits.until(what, Duration.ofSeconds(ConfigManager.getInstance().getInt("forms.check.wait.seconds", 15)),
                    Duration.ofMillis(500), () -> agent.snapshot().map(s -> {
                        seen[0] = s.windows();
                        return condition.test(s) ? Boolean.TRUE : null;
                    }).orElse(null));
        } catch (WaitTimeoutException e) {
            throw new AssertionError("Timed out waiting for " + what + ". Open windows: " + seen[0], e);
        }
    }
}
