package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.config.ConfigManager;

import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Chooses an item of an Oracle Forms poplist by its text. The open dropdown is not visible to the Forms agent, but the
 * field's value is, so keys are sent to the focused list as key events and the value is read back and must match. No
 * screen position or OS mouse is used, so it does not matter where the list opens.
 *
 * <p>Forms treats a typed letter as a first-letter jump; pressing the same letter again steps to the next item that
 * starts with it. So the first letter of the wanted item is pressed until the list shows it.
 */
public final class PopListChooser {

    private static final Logger LOG = LoggerFactory.getLogger(PopListChooser.class);
    private static final int MAX_STEPS = 15;

    private PopListChooser() {
    }

    public static void choose(String window, String label, String wanted) {
        if (ItemGuard.skipping()) {
            LOG.info("Skipped (rest of item skipped): choose '{}' in '{}'", wanted, label);
            return;
        }
        FormsAgentClient agent = FormsAgentClient.getInstance();
        if (!agent.isEnabled()) {
            throw new FormsElementNotFoundException("Cannot choose '" + wanted + "' in '" + label
                    + "': choosing a list item needs the Forms agent. Set forms.agent.enabled=true.");
        }
        if (wanted == null || wanted.isBlank()) {
            throw new FormsElementNotFoundException("Cannot choose an empty item in the list '" + label + "'.");
        }
        com.centroid.testautomation.core.report.AuditScreenshotManager.beforeFormsAction("choose '" + wanted + "' in list '" + label + "'");
        if (matches(current(agent, window, label), wanted)) {
            LOG.info("List '{}' already shows '{}'", label, wanted);
            return;
        }
        if (!agent.focusWhenReady(window, label, 0)) {
            throw new FormsElementNotFoundException("Forms list '" + label + "' in window '" + window
                    + "' was not found through the Forms agent. Is the window open?");
        }
        long settle = ConfigManager.getInstance().getInt("forms.agent.act.settle.millis", 250);
        // Step through the items that start with the first letter, one per press, until the wanted one shows. Typing
        // the whole text is not used: after a second, different letter Forms keeps a half-built type-ahead string and
        // later presses stop cycling. Stop when a value repeats (every item with this letter was seen).
        Set<String> seen = new HashSet<>();
        current(agent, window, label).ifPresent(v -> seen.add(v.toLowerCase(Locale.ROOT)));
        String first = wanted.trim().substring(0, 1);
        for (int i = 0; i < MAX_STEPS; i++) {
            if (typeAndCheck(agent, window, label, wanted, first, settle)) {
                return;
            }
            Optional<String> now = current(agent, window, label);
            if (now.isPresent() && !seen.add(now.get().toLowerCase(Locale.ROOT))) {
                break;
            }
        }
        throw new FormsElementNotFoundException("Could not choose '" + wanted + "' in the list '" + label + "' of '" + window
                + "': it shows '" + current(agent, window, label).orElse("nothing") + "' afterwards.");
    }

    /** Sends the keys, waits for Forms to settle and reports whether the list now shows the wanted item. */
    private static boolean typeAndCheck(FormsAgentClient agent, String window, String label, String wanted, String keys,
                                        long settle) {
        FormsAgentClient.ActResult r = agent.type(window, label, 0, keys);
        if (!r.ok()) {
            throw new FormsElementNotFoundException("Could not choose '" + wanted + "' in '" + label + "': " + r.why());
        }
        Waits.pause(Duration.ofMillis(settle));
        if (matches(current(agent, window, label), wanted)) {
            LOG.info("List '{}' set to '{}'", label, wanted);
            com.centroid.testautomation.core.Decisions.replayForms("agent events", label,
                    "keys sent to the list as key events and the value read back identical");
            return true;
        }
        return false;
    }

    private static Optional<String> current(FormsAgentClient agent, String window, String label) {
        return agent.snapshot().flatMap(s -> s.elements().stream()
                .filter(e -> "LIST".equals(e.kind()) && e.label() != null && e.label().trim().equalsIgnoreCase(label.trim())
                        && e.window() != null && e.window().trim().equalsIgnoreCase(window.trim()) && e.text() != null)
                .map(e -> e.text().trim()).findFirst());
    }

    static boolean matches(Optional<String> shown, String wanted) {
        return shown.isPresent() && shown.get().equalsIgnoreCase(wanted.trim());
    }
}
