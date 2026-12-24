package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;

import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.sikuli.script.Region;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the Oracle Forms status bar (bottom-left message line and record counter). Tries the Forms agent first,
 * then OCR on the bottom strip of the Forms window. Never throws: a screen that cannot be read yields empty.
 */
public final class FormsStatusBar {

    private static final Logger LOG = LoggerFactory.getLogger(FormsStatusBar.class);

    private FormsStatusBar() {
    }

    /** The current status bar message, or empty when there is none or it cannot be read. */
    public static Optional<StatusBarMessage> read() {
        try {
            FormsAgentClient agent = FormsAgentClient.getInstance();
            Optional<StatusBarMessage> fromAgent = agent.snapshot()
                    .map(s -> s.elements().stream()
                            .flatMap(e -> Stream.of(e.text(), e.label()))
                            .filter(t -> t != null && !t.isBlank())
                            .collect(Collectors.joining("\n")))
                    .flatMap(StatusBarMessage::parse);
            if (fromAgent.isPresent()) {
                return fromAgent;
            }
            if (!OculixManager.isInitialized()) {
                return Optional.empty();
            }
            Optional<int[]> bounds = agent.windowBounds();
            if (bounds.isEmpty()) {
                return Optional.empty();
            }
            int[] b = bounds.get();
            int strip = Math.min(b[3], ConfigManager.getInstance().getInt("forms.statusbar.strip.height", 60));
            OculixManager oculix = OculixManager.getInstance();
            Region area = new Region(b[0], b[1] + b[3] - strip, b[2], strip).intersection(oculix.screen());
            return StatusBarMessage.parse(oculix.readText(area));
        } catch (RuntimeException | LinkageError e) {
            LOG.debug("Status bar could not be read: {}", e.toString());
            return Optional.empty();
        }
    }
}
