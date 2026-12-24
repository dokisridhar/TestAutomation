package com.centroid.testautomation.pages.forms.ebs;

import com.centroid.testautomation.core.forms.BaseFormsPage;
import com.centroid.testautomation.core.forms.FormsApplicationErrorException;
import com.centroid.testautomation.core.report.AuditScreenshotManager;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.sikuli.script.Match;
import org.sikuli.script.Region;


/**
 * Detects Oracle Forms FRM-/APP- error dialogs so tests fail fast with evidence instead of timing out.
 * Anchors are optional; without them detection is disabled with a one-time warning.
 */
public class FormsErrorDetector extends BaseFormsPage {

    static final List<String> ERROR_ANCHORS = List.of("frm_error_dialog.png", "app_error_dialog.png");
    private static final AtomicBoolean WARNED_MISSING = new AtomicBoolean();

    public FormsErrorDetector() {
        super("errors");
    }

    /** Throws {@link FormsApplicationErrorException} if an error dialog is visible inside {@code area}. */
    public void assertNoError(Region area) {
        List<String> available = ERROR_ANCHORS.stream().filter(this::hasImage).toList();
        if (available.isEmpty()) {
            if (WARNED_MISSING.compareAndSet(false, true)) {
                log.warn("No Forms error anchors captured (images/forms/ebs/errors) - FRM-/APP- detection disabled.");
            }
            return;
        }
        for (String anchor : available) {
            Optional<Match> dialog = findIn(area, anchor, 0);
            if (dialog.isPresent()) {
                Region messageArea = dialog.get().grow(config.getInt("forms.error.dialog.search.grow", 250))
                        .intersection(oculix.screen());
                String text = oculix.readText(messageArea);
                AuditScreenshotManager.captureDesktop()
                        .ifPresent(png -> AuditScreenshotManager.attach("Forms error dialog", png));
                throw new FormsApplicationErrorException("Oracle Forms error dialog detected (" + anchor + ")"
                        + (text.isEmpty() ? "" : ": " + text.replaceAll("\\s+", " ")));
            }
        }
    }
}
