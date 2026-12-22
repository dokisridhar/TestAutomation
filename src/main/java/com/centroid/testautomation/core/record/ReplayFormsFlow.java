package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.config.Platform;
import com.centroid.testautomation.core.forms.BaseFormsPage;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsElementNotFoundException;
import com.centroid.testautomation.core.forms.KeyNames;
import com.centroid.testautomation.core.forms.ReplayCapabilities;
import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.core.report.SecretMasker;
import com.centroid.testautomation.pages.forms.RecordedFormsFlow;
import com.centroid.testautomation.pages.forms.ebs.FormsNavigatorPage;

import java.time.Duration;

/**
 * The Forms (applet) half of a recorded flow for replaying the first steps of a recording before re-recording the
 * rest. Same behaviour as the generated {@code <Name>FormsPage}: keyboard first, agent focus, then window position.
 */
final class ReplayFormsFlow extends BaseFormsPage implements RecordedFormsFlow {

    ReplayFormsFlow() {
        super("recorded");
    }

    @Override
    public void awaitLaunch() {
        new FormsNavigatorPage().waitForFormsLaunch(ConfigManager.getInstance().getInt("forms.timeout.seconds", 45));
    }

    @Override
    public void select(String window, String label) {
        // a button is clicked through the agent: a key press needs a focused component, which Forms often lacks
        java.util.Optional<com.centroid.testautomation.core.forms.FormsSnapshot.Element> button =
                com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().snapshot()
                        .flatMap(s -> s.elements().stream()
                                .filter(e -> "BUTTON".equals(e.kind()) && e.enabled() && e.label() != null
                                        && com.centroid.testautomation.core.forms.FormsSnapshot.sameLabel(e.label(), label))
                                .findFirst());
        if (button.isPresent()) {
            var b = button.get();
            clickByTextOrPosition(label, b.x() + b.width() / 2, b.y() + b.height() / 2);
            return;
        }
        focus(window, label);
        press("Space");
    }

    @Override
    public void enter(String window, String label, String value) {
        focus(window, label);
        typeValue(window, label, value);
    }

    @Override
    public void enterSecret(String window, String label, String secret) {
        focus(window, label);
        SecretMasker.register(secret);
        try (AuditScreenshotManager.Suppression ignored = AuditScreenshotManager.suppress()) {
            sikuli.typeIntoFocused(secret);
        }
    }

    @Override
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

    @Override
    public void clickAtPosition(int x, int y) {
        clickRelativeToWindow(x, y, "unnamed Forms control");
    }

    @Override
    public void clickAtPosition(String label, int x, int y) {
        clickByTextOrPosition(label, x, y);
    }

    @Override
    public void press(String keyName) {
        KeyNames.Parsed key = KeyNames.parse(keyName);
        sikuli.sendShortcut(null, key.key(), key.modifier());
    }

    private void focus(String window, String label) {
        if (!FormsAgentClient.getInstance().focusWhenReady(window, label, 0)) {
            throw new FormsElementNotFoundException("Forms field '" + label + "' in window '" + window
                    + "' was not found through the Forms agent. Is forms.agent.enabled=true and the window open?");
        }
    }
}
