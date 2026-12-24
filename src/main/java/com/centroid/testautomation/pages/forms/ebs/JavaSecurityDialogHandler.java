package com.centroid.testautomation.pages.forms.ebs;

import com.centroid.testautomation.core.forms.BaseFormsPage;
import com.centroid.testautomation.core.forms.FormsKey;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.sikuli.script.Match;
import org.sikuli.script.Region;


/**
 * Accepts the Java / OpenWebStart security prompts that may appear before the Forms canvas loads.
 * Anchors are optional; without them the handler is a no-op (pre-trust certificates instead).
 *
 * <p>These dialogs appear before any Forms window exists, so callers pass the search area (normally the
 * screen); once found, every follow-up search is bounded to the dialog's neighbourhood.
 */
public class JavaSecurityDialogHandler extends BaseFormsPage {

    static final String WARNING_DIALOG = "security_warning_dialog.png";
    static final String ACCEPT_CHECKBOX = "security_accept_checkbox.png";
    static final String RUN_BUTTON = "security_run_button.png";
    static final String CONTINUE_DIALOG = "security_continue_dialog.png";
    static final String CONTINUE_BUTTON = "security_continue_button.png";
    static final String JAVA_UPDATER_DIALOG = "java_updater_dialog.png";
    static final String JAVA_UPDATER_OK = "java_updater_ok_button.png";

    private static final AtomicBoolean WARNED_MISSING = new AtomicBoolean();

    public JavaSecurityDialogHandler() {
        super("security");
    }

    /** @return true if a security dialog was found and accepted */
    public boolean handleIfPresent(Region searchArea) {
        if (handleJavaUpdaterDialog(searchArea)) {
            return true;
        }
        if (handleContinueDialog(searchArea)) {
            return true;
        }
        if (!hasImage(WARNING_DIALOG)) {
            if (!hasImage(CONTINUE_DIALOG) && WARNED_MISSING.compareAndSet(false, true)) {
                log.warn("No security dialog anchors captured (images/forms/ebs/security). If a Java security prompt "
                        + "appears, the Forms launch will time out - capture anchors or pre-trust the certificate.");
            }
            return false;
        }
        Optional<Match> dialog = findIn(searchArea, WARNING_DIALOG, 0);
        if (dialog.isEmpty()) {
            return false;
        }
        int grow = config.getInt("forms.security.dialog.search.grow", 400);
        Region dialogArea = dialog.get().grow(grow).intersection(oculix.screen());
        setActiveRegion(dialogArea);
        log.info("Java security dialog detected - accepting");

        if (hasImage(ACCEPT_CHECKBOX)) {
            findInActive(ACCEPT_CHECKBOX, 2).ifPresent(cb -> oculix.click(cb, "accept security risk"));
        }
        if (hasImage(RUN_BUTTON)) {
            Optional<Match> run = findInActive(RUN_BUTTON, 2);
            if (run.isPresent()) {
                oculix.click(run.get(), "Run");
                return true;
            }
        }
        shortcut(FormsKey.ACCEPT);
        return true;
    }

    private boolean handleJavaUpdaterDialog(Region searchArea) {
        if (!hasImage(JAVA_UPDATER_DIALOG)) {
            return false;
        }
        Optional<Match> dialog = findIn(searchArea, JAVA_UPDATER_DIALOG, 0);
        if (dialog.isEmpty()) {
            return false;
        }
        int grow = config.getInt("forms.security.dialog.search.grow", 400);
        setActiveRegion(dialog.get().grow(grow).intersection(oculix.screen()));
        log.info("macOS Java Updater alert detected - dismissing");
        if (hasImage(JAVA_UPDATER_OK)) {
            Optional<Match> ok = findInActive(JAVA_UPDATER_OK, 2);
            if (ok.isPresent()) {
                oculix.click(ok.get(), "Dismiss Java Updater alert");
                return true;
            }
        }
        shortcut(FormsKey.ACCEPT);
        return true;
    }

    private boolean handleContinueDialog(Region searchArea) {
        if (hasImage(CONTINUE_DIALOG)) {
            Optional<Match> dialog = findIn(searchArea, CONTINUE_DIALOG, 0);
            if (dialog.isPresent()) {
                int grow = config.getInt("forms.security.dialog.search.grow", 400);
                Region dialogArea = dialog.get().grow(grow).intersection(oculix.screen());
                setActiveRegion(dialogArea);
                log.info("Java SSL security warning detected - clicking Continue");

                if (hasImage(CONTINUE_BUTTON)) {
                    Optional<Match> cont = findInActive(CONTINUE_BUTTON, 2);
                    if (cont.isPresent()) {
                        oculix.click(cont.get(), "Continue");
                        return true;
                    }
                }
                shortcut(FormsKey.ACCEPT);
                return true;
            }
        }
        if (hasImage(CONTINUE_BUTTON)) {
            Optional<Match> cont = findIn(searchArea, CONTINUE_BUTTON, 0);
            if (cont.isPresent()) {
                log.info("Java SSL Continue button detected - clicking Continue");
                oculix.click(cont.get(), "Continue");
                return true;
            }
        }
        return false;
    }
}
