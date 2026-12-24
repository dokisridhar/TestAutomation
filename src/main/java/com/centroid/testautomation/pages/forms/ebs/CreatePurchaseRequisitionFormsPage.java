package com.centroid.testautomation.pages.forms.ebs;

import com.centroid.testautomation.core.forms.BaseFormsPage;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsElementNotFoundException;
import com.centroid.testautomation.core.forms.KeyNames;
import com.centroid.testautomation.core.forms.ReplayCapabilities;
import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.core.report.SecretMasker;
import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.config.Platform;

import com.centroid.testautomation.pages.forms.RecordedFormsFlow;

import java.time.Duration;

/**
 * DRAFT generated from the 'create_purchase_requisition' recording. Works through the Forms agent (focus) and real key events;
 * it needs forms.agent.enabled=true. Review before relying on it.
 */
public class CreatePurchaseRequisitionFormsPage extends BaseFormsPage implements RecordedFormsFlow {

    public CreatePurchaseRequisitionFormsPage() {
        super("recorded");
    }

    /** Waits for the Forms window; Java Web Start / security prompts on the way are accepted. */
    public void awaitLaunch() {
        new FormsNavigatorPage().waitForFormsLaunch(ConfigManager.getInstance().getInt("forms.timeout.seconds", 45));
    }

    public void select(String window, String label) {
        if (clickButton(label)) {
            return;
        }
        focus(window, label);
        press("Space");
    }

    public void enter(String window, String label, String value) {
        focus(window, label);
        typeValue(window, label, value);
    }

    public void enterSecret(String window, String label, String secret) {
        focus(window, label);
        SecretMasker.register(secret);
        try (AuditScreenshotManager.Suppression ignored = AuditScreenshotManager.suppress()) {
            oculix.typeIntoFocused(secret);
        }
    }

    /**
     * Keyboard first where the OS lets Forms receive the key (Platform.functionKeys: off on macOS),
     * otherwise the recorded menu clicks, each relative to the Forms window.
     */
    public void chooseMenu(String path, String positions, String key) {
        ReplayCapabilities.logOnce();
        if (ReplayCapabilities.menuRoute(ReplayCapabilities.functionKeys(), !key.isBlank()) == ReplayCapabilities.MenuRoute.KEY) {
            com.centroid.testautomation.core.Decisions.replayForms("key", path, "menu has a keyboard shortcut (" + key + ") and function keys work on " + Platform.os() + "; no dependence on menu positions");
            log.info("Menu '{}': using key {} ({})", path, key, Platform.os());
            press(key);
            return;
        }
        if (positions.isBlank()) {
            throw new FormsElementNotFoundException("Menu '" + path + "' cannot use " + key + " on "
                    + Platform.os() + " and no click positions were recorded. Re-record it.");
        }
        log.info("Menu '{}': replaying the recorded menu clicks ({}; the key {} is not used here)", path, Platform.os(), key);
        com.centroid.testautomation.core.Decisions.replayForms("menu clicks", path, key.isBlank() ? "no keyboard shortcut is known for this menu" : "function keys are off on " + Platform.os() + ", so the shortcut " + key + " cannot be used; each click goes through agent/OCR/image/position");
        String[] names = path.split(" > ");
        String[] at = positions.split(";");
        for (int i = 0; i < at.length; i++) {
            String[] xy = at[i].split(",");
            clickByTextOrPosition(i < names.length ? names[i] : "", Integer.parseInt(xy[0].trim()),
                    Integer.parseInt(xy[1].trim()));
            Waits.pause(Duration.ofMillis(400));
        }
    }

    public void clickAtPosition(int x, int y) {
        clickRelativeToWindow(x, y, "unnamed Forms control");
    }

    public void clickAtPosition(String label, int x, int y) {
        clickByTextOrPosition(label, x, y);
    }

    public void press(String keyName) {
        KeyNames.Parsed key = KeyNames.parse(keyName);
        oculix.sendShortcut(null, key.key(), key.modifier());
    }

    private void focus(String window, String label) {
        if (!FormsAgentClient.getInstance().focusWhenReady(window, label, 0)) {
            throw new FormsElementNotFoundException("Forms field '" + label + "' in window '" + window
                    + "' was not found through the Forms agent. Is forms.agent.enabled=true and the window open?");
        }
    }
}
