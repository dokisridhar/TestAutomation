package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.Waits;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Lets a step name part of a window title or field label: "Requisitions" finds "Requisitions - [New]". An exact name
 * always wins; a part is used only when it fits exactly one open window (or one control in it). Names that match
 * nothing are returned unchanged, so the other replay layers still get their chance.
 */
public final class FormsNames {

    private static final Logger log = LoggerFactory.getLogger(FormsNames.class);
    /** The outer frame already means "look everywhere", so nothing is resolved for it. */
    private static final String OUTER_FRAME = "Forms main frame";

    public record Target(String window, String label) {
    }

    private FormsNames() {
    }

    /** Resolves against the open applet, waiting a little for a window that has not opened yet. */
    public static Target resolve(String window, String label) {
        FormsAgentClient agent = FormsAgentClient.getInstance();
        if (!agent.isEnabled() || OUTER_FRAME.equalsIgnoreCase(window.trim())) {
            return new Target(window, label);
        }
        long deadline = System.nanoTime()
                + ConfigManager.getInstance().getInt("forms.partial.wait.seconds", 5) * 1_000_000_000L;
        while (true) {
            Optional<FormsSnapshot> snapshot = agent.snapshot();
            if (snapshot.isEmpty()) {
                break;
            }
            Optional<Target> found = match(snapshot.get(), window, label);
            if (found.isPresent()) {
                Target t = found.get();
                if (!t.window().equals(window) || !t.label().equals(label)) {
                    log.info("Forms names: '{}' / '{}' read as '{}' / '{}'", window, label, t.window(), t.label());
                }
                return t;
            }
            if (System.nanoTime() >= deadline) {
                break;
            }
            Waits.pause(Duration.ofMillis(200));
        }
        return new Target(window, label);
    }

    /**
     * @return the full names, or empty when no open window fits yet
     * @throws IllegalStateException when a part fits more than one window or control
     */
    static Optional<Target> match(FormsSnapshot snapshot, String window, String label) {
        List<String> windows = snapshot.windows().stream().filter(w -> !OUTER_FRAME.equals(w)).toList();
        String fullWindow = windows.stream().filter(w -> w.trim().equalsIgnoreCase(window.trim())).findFirst().orElse(null);
        if (fullWindow == null) {
            fullWindow = only("window", window, windows.stream().filter(w -> contains(w, window)).toList());
        }
        if (fullWindow == null) {
            return Optional.empty();
        }
        if (label.isBlank()) {
            return Optional.of(new Target(fullWindow, label));
        }
        String inWindow = fullWindow;
        List<String> labels = snapshot.elements().stream()
                .filter(e -> !"WINDOW".equals(e.kind()) && !"LABEL".equals(e.kind()))
                .filter(e -> Objects.equals(e.window(), inWindow) && e.label() != null)
                .map(FormsSnapshot.Element::label)
                .toList();
        if (labels.stream().anyMatch(l -> FormsSnapshot.sameLabel(l, label))) {
            return Optional.of(new Target(fullWindow, label));
        }
        // a prompt painted on the screen ("PO, Rev") that someone has tied to the field's real name
        Optional<String> known = FieldNames.lookup(java.nio.file.Path.of(""), fullWindow, label)
                .filter(n -> labels.stream().anyMatch(l -> FormsSnapshot.sameLabel(l, n)));
        if (known.isPresent()) {
            return Optional.of(new Target(fullWindow, known.get()));
        }
        String fullLabel = only("field", label, labels.stream()
                .map(FormsSnapshot::baseLabel)
                .filter(l -> contains(l, FormsSnapshot.baseLabel(label)))
                .distinct()
                .toList());
        return Optional.of(new Target(fullWindow, fullLabel == null ? label : fullLabel));
    }

    private static boolean contains(String text, String part) {
        return !part.isBlank() && text.toLowerCase(Locale.ROOT).contains(part.trim().toLowerCase(Locale.ROOT));
    }

    private static String only(String what, String part, List<String> matches) {
        if (matches.size() > 1) {
            throw new IllegalStateException("The " + what + " name '" + part + "' fits more than one: " + matches
                    + ". Use more of the name.");
        }
        return matches.isEmpty() ? null : matches.get(0);
    }
}
