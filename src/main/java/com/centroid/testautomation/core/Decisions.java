package com.centroid.testautomation.core;

import com.centroid.testautomation.core.config.ConfigManager;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The "why" behind every choice the recorder and the replay make: which layer (Playwright locator, Forms agent, image,
 * OCR, vision, window position, key) found or named a control, and the reason the stronger layers were not used.
 * Printed as one line per decision, starting with {@code DECISION}, so the GUI log panel shows it. Off by default;
 * switch on with {@code debug.decisions=true} (or {@code -Ddebug.decisions=true}).
 */
public final class Decisions {

    private static final Logger LOG = LoggerFactory.getLogger("decision");

    private Decisions() {
    }

    public static boolean enabled() {
        try {
            return ConfigManager.getInstance().getBoolean("debug.decisions", false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * @param phase   RECORD or REPLAY
     * @param tier    OAF or FORMS
     * @param how     the layer used: playwright, agent, image, ocr, vision, position, key, none ...
     * @param subject the control or step
     * @param reason  why this layer, and why the better ones were skipped
     */
    public static void log(String phase, String tier, String how, String subject, String reason) {
        if (enabled()) {
            LOG.info("DECISION {} {} | {} | '{}' | {}", phase, tier, how, subject, reason);
        }
    }

    public static void replayForms(String how, String subject, String reason) {
        log("REPLAY", "FORMS", how, subject, reason);
    }

    public static void replayWeb(String how, String subject, String reason) {
        log("REPLAY", "OAF", how, subject, reason);
    }

    public static void recordForms(String how, String subject, String reason) {
        log("RECORD", "FORMS", how, subject, reason);
    }

    public static void recordWeb(String how, String subject, String reason) {
        log("RECORD", "OAF", how, subject, reason);
    }
}
