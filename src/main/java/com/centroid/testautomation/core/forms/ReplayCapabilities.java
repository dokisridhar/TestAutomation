package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.config.Platform;

import java.io.File;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What this machine can do when replaying a Forms action that was recorded as a menu command, tab or icon. Detected
 * at run time (nothing to configure by hand) and logged once, so the report shows why a route was chosen.
 */
public final class ReplayCapabilities {

    private static final Logger LOG = LoggerFactory.getLogger(ReplayCapabilities.class);
    private static boolean logged;

    /** How a recorded menu command is replayed, best first. */
    public enum MenuRoute { KEY, CLICKS }

    private ReplayCapabilities() {
    }

    public static boolean functionKeys() {
        return Platform.functionKeys();
    }

    /** True when OCR clicking is switched on and the Tesseract command is installed. */
    public static boolean ocr() {
        return ConfigManager.getInstance().getBoolean("forms.ocr.click", true) && tesseractOnPath(System.getenv("PATH"));
    }

    public static boolean agent() {
        return FormsAgentClient.getInstance().isEnabled();
    }

    /** Keys win where the OS lets Forms receive them and a key is known; otherwise the recorded clicks. */
    public static MenuRoute menuRoute(boolean functionKeys, boolean keyKnown) {
        return functionKeys && keyKnown ? MenuRoute.KEY : MenuRoute.CLICKS;
    }

    static boolean tesseractOnPath(String path) {
        if (path == null) {
            return false;
        }
        for (String dir : path.split(File.pathSeparator)) {
            if (new File(dir, "tesseract").canExecute() || new File(dir, "tesseract.exe").canExecute()) {
                return true;
            }
        }
        return false;
    }

    /** One INFO line per run: the OS and which routes are available. */
    public static synchronized void logOnce() {
        if (logged) {
            return;
        }
        logged = true;
        LOG.info("Forms replay routes on {}: function keys={}, agent (window position, focus)={}, OCR text click={}; "
                + "order: key, agent focus, image anchor, OCR, window-relative position", Platform.os(), functionKeys(),
                agent(), ocr());
        if (!agent()) {
            LOG.warn("Forms agent is off: menu, tab and icon clicks cannot be replayed (they need the window position). "
                    + "Set forms.agent.enabled=true.");
        }
    }
}
