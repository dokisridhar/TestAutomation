package com.centroid.testautomation.pages.forms.ebs;

import com.centroid.testautomation.core.forms.BaseFormsPage;
import com.centroid.testautomation.core.forms.FormsElementNotFoundException;
import com.centroid.testautomation.core.forms.FormsKey;
import com.centroid.testautomation.core.forms.JnlpLauncher;
import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.config.ConfigManager;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.sikuli.script.Match;
import org.sikuli.script.Pattern;
import org.sikuli.script.Screen;


/**
 * Oracle Forms main window and Navigator.
 *
 * <p>Anchors ({@code images/forms/ebs/login/}): {@code forms_window_anchor.png} (Forms window title bar/logo),
 * {@code navigator_tree_anchor.png} (Navigator window header), {@code find_profile_modal.png}
 * ("Find System Profile Values" window opened by System Administrator &gt; Profile &gt; System).
 */
public class FormsNavigatorPage extends BaseFormsPage {

    static final String FORMS_WINDOW = ConfigManager.getInstance().get("forms.window.anchor.image", "forms_window_anchor.png");
    static final String NAVIGATOR = "navigator_tree_anchor.png";
    static final String FIND_PROFILE = "find_profile_modal.png";
    static final String STATUS_BAR = "status_bar_anchor.png";

    private final JavaSecurityDialogHandler securityDialogs = new JavaSecurityDialogHandler();
    private final FormsErrorDetector errorDetector = new FormsErrorDetector();

    public FormsNavigatorPage() {
        super("login");
    }

    /**
     * Waits for the Java Web Start Forms window to mount, accepting security prompts and failing fast on
     * Forms error dialogs, then bounds the page's active region to the Forms window.
     */
    public void waitForFormsLaunch(int timeoutSeconds) {
        Screen screen = sikuli.screen();
        // Only the first menu items are compared: later menus differ from form to form.
        Pattern windowAnchor = leadingMenuPattern(FORMS_WINDOW, config.getInt("forms.window.anchor.menu.items", 3));
        double poll = sikuli.pollInterval().toSeconds();
        Instant deadline = Instant.now().plus(Duration.ofSeconds(timeoutSeconds));

        while (Instant.now().isBefore(deadline)) {
            // Primary: ask the applet itself where its window is. Works for every form, whatever its menu bar says.
            Optional<int[]> bounds = com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().windowBounds();
            if (bounds.isPresent() && bounds.get()[2] > 0 && bounds.get()[3] > 0) {
                int[] b = bounds.get();
                int x = Math.max(screen.x, b[0]);
                int y = Math.max(screen.y, b[1]);
                setActiveRegion(new org.sikuli.script.Region(x, y, screen.x + screen.w - x, screen.y + screen.h - y));
                errorDetector.assertNoError(activeRegion());
                com.centroid.testautomation.core.Decisions.replayForms("agent", "Forms window", "the applet reported its own window bounds, so the menu-bar image anchor is not needed");
                log.info("Oracle Forms window detected via the Forms agent at [{},{} {}x{}]", b[0], b[1], b[2], b[3]);
                return;
            }
            // Fallback (agent off or not attached): image anchor.
            Optional<Match> window = sikuli.find(screen, windowAnchor, poll);
            if (window.isPresent()) {
                setActiveRegion(regionFromAnchorToScreenEdge(window.get()));
                errorDetector.assertNoError(activeRegion());
                com.centroid.testautomation.core.Decisions.replayForms("image", "Forms window", "the agent did not report the window, so the first " + config.getInt("forms.window.anchor.menu.items", 3)
                        + " items of the menu-bar picture '" + FORMS_WINDOW + "' were matched on screen (depends on the captured picture, theme and scale)");
                log.info("Oracle Forms window detected");
                return;
            }
            securityDialogs.handleIfPresent(screen);
            errorDetector.assertNoError(screen);
            // The browser often stays frontmost and hides the Forms window; raise it before the next poll.
            com.centroid.testautomation.core.forms.JnlpLauncher.bringFormsToFront();
        }
        com.centroid.testautomation.core.forms.JnlpLauncher.logLaunchDiagnostics();
        com.centroid.testautomation.core.forms.JnlpLauncher.dumpFormsThreads();
        throw new FormsElementNotFoundException("Oracle Forms window did not appear within " + timeoutSeconds
                + "s. Check target/logs/forms-launcher.log, the Forms launcher installation (OpenWebStart) and "
                + "that anchor '" + FORMS_WINDOW + "' matches your environment.");
    }

    /**
     * True when the Forms window is visible, the Navigator (or the launched function's first window) is shown,
     * no error dialog is present, and the window keeps focus after being activated for keyboard input.
     */
    public boolean isNavigatorActive() {
        if (!hasActiveRegion()) {
            return false;
        }
        double poll = sikuli.pollInterval().toSeconds();
        Instant deadline = Instant.now().plus(Duration.ofSeconds(formsTimeout()));
        Optional<Match> navigator = Optional.empty();
        Optional<Match> findProfile = Optional.empty();

        while (Instant.now().isBefore(deadline)) {
            errorDetector.assertNoError(activeRegion());
            navigator = hasImage(NAVIGATOR) ? findInActive(NAVIGATOR, poll) : Optional.empty();
            findProfile = hasImage(FIND_PROFILE) ? findInActive(FIND_PROFILE, poll) : Optional.empty();
            if (navigator.isPresent() || findProfile.isPresent()) {
                break;
            }
            securityDialogs.handleIfPresent(sikuli.screen());
        }

        if (navigator.isEmpty() && findProfile.isEmpty()) {
            log.warn("Neither the Navigator nor the launched function window is visible in the Forms window");
            return false;
        }

        Match focusTarget = findProfile.orElseGet(navigator::get);
        sikuli.click(focusTarget, "activate Forms window header");
        errorDetector.assertNoError(activeRegion());
        return findInActive(FORMS_WINDOW, poll).isPresent();
    }

    /** True when the "Find System Profile Values" window (Profile &gt; System) is shown. */
    public boolean isFindProfileWindowDisplayed() {
        return hasActiveRegion() && findInActive(FIND_PROFILE, sikuli.pollInterval().toSeconds()).isPresent();
    }

    /**
     * Best-effort OCR of the bottom-left Oracle Forms status bar (e.g. {@code FRM-40400: Transaction complete}).
     * Returns empty string when {@code status_bar_anchor.png} is not captured or OCR is unavailable.
     */
    public String readStatusBar() {
        if (!hasActiveRegion() || !hasImage(STATUS_BAR)) {
            return "";
        }
        return findInActive(STATUS_BAR, sikuli.pollInterval().toSeconds())
                .map(anchor -> sikuli.readText(anchor.right(450).intersection(activeRegion())))
                .orElse("");
    }

    /**
     * Graceful exit, never committing: F4 closes forms one by one. A "save changes?" alert is answered No (the work is
     * discarded, nothing is committed); the final "exit Oracle Applications?" alert is answered Yes. The alerts are read
     * through the Forms agent, or by OCR (tesseract) when the agent is off. If neither can read them the exit is skipped and
     * the processes are terminated (never a blind ENTER, which would accept the default Yes and could commit).
     */
    public boolean exitApplication() {
        if (!hasActiveRegion()) {
            return true;
        }
        var config = com.centroid.testautomation.core.config.ConfigManager.getInstance();
        var agent = com.centroid.testautomation.core.forms.FormsAgentClient.getInstance();
        boolean useAgent = agent.isEnabled();
        if (!useAgent && !com.centroid.testautomation.core.forms.ReplayCapabilities.ocr()) {
            log.warn("Graceful Forms exit needs the Forms agent or OCR (tesseract) to read the save/exit alerts safely; skipping");
            return false;
        }
        int maxSteps = config.getInt("forms.exit.f4.presses", 8);
        for (int i = 0; i < maxSteps; i++) {
            boolean exitPrompt;
            if (useAgent) {
                var alert = alertWindow(agent);
                if (alert == null) {
                    shortcut(FormsKey.CLOSE_WINDOW);
                    pauseMillis(700);
                    continue;
                }
                exitPrompt = alert.exitPrompt();
                log.info("Forms alert '{}' -> {}", alert.title(), exitPrompt ? "Yes (exit)" : "No (do not save)");
                agent.click(alert.title(), exitPrompt ? alert.yes() : alert.no(), 0);
            } else {
                Boolean ocrExit = answerAlertByOcr();
                if (ocrExit == null) {
                    shortcut(FormsKey.CLOSE_WINDOW);
                    pauseMillis(700);
                    continue;
                }
                exitPrompt = ocrExit;
            }
            pauseMillis(700);
            if (exitPrompt) {
                break;
            }
        }
        return com.centroid.testautomation.core.forms.JnlpLauncher.awaitFormsExit(java.time.Duration.ofSeconds(
                config.getInt("forms.exit.wait.seconds", 20)));
    }

    /** OCR fallback: an alert is on screen when both "Yes" and "No" are read; the alert text tells exit from save. Null = no alert. */
    private Boolean answerAlertByOcr() {
        var area = activeRegion();
        var yes = sikuli.findTextRegions(area, "Yes");
        var no = sikuli.findTextRegions(area, "No");
        if (yes.isEmpty() || no.isEmpty()) {
            return null;
        }
        String text = sikuli.readText(area).toLowerCase(java.util.Locale.ROOT);
        boolean save = text.contains("save") || text.contains("change") || text.contains("commit");
        boolean exit = text.contains("exit") && !save;
        log.info("Forms alert (OCR) -> {}", exit ? "Yes (exit)" : "No (do not save)");
        sikuli.click(exit ? yes.get(0) : no.get(0), exit ? "Alert Yes" : "Alert No");
        return exit;
    }

    private record Alert(String title, String yes, String no, boolean exitPrompt) { }

    /** The open alert: a window holding both a Yes and a No button. Its text decides whether it is the exit prompt. */
    private static Alert alertWindow(com.centroid.testautomation.core.forms.FormsAgentClient agent) {
        var snap = agent.snapshot();
        if (snap.isEmpty()) {
            return null;
        }
        for (String window : snap.get().windows()) {
            String yes = buttonLabel(snap.get(), window, "yes");
            String no = buttonLabel(snap.get(), window, "no");
            if (yes != null && no != null) {
                String text = (window + " " + snap.get().elements().stream()
                        .filter(e -> window.equals(e.window()) && !"BUTTON".equals(e.kind()))
                        .map(e -> e.label() + " " + e.text()).collect(java.util.stream.Collectors.joining(" ")))
                        .toLowerCase(java.util.Locale.ROOT);
                boolean save = text.contains("save") || text.contains("change") || text.contains("commit");
                return new Alert(window, yes, no, text.contains("exit") && !save);
            }
        }
        return null;
    }

    private static String buttonLabel(com.centroid.testautomation.core.forms.FormsSnapshot snap, String window, String name) {
        return snap.elements().stream()
                .filter(e -> "BUTTON".equals(e.kind()) && window.equals(e.window()))
                .map(e -> e.label())
                .filter(l -> com.centroid.testautomation.core.forms.FormsSnapshot.baseLabel(l).equalsIgnoreCase(name))
                .findFirst().orElse(null);
    }

    private static void pauseMillis(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
