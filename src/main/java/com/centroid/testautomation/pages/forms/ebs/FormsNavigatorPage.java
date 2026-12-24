package com.centroid.testautomation.pages.forms.ebs;

import com.centroid.testautomation.core.forms.NavigatorMenu;
import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.BaseFormsPage;
import com.centroid.testautomation.core.forms.FormsElementNotFoundException;
import com.centroid.testautomation.core.forms.FormsKey;
import com.centroid.testautomation.core.forms.JnlpLauncher;
import com.centroid.testautomation.core.forms.AnchorProfile;
import com.centroid.testautomation.core.Decisions;
import com.centroid.testautomation.core.forms.MissingVisualAnchorException;
import com.centroid.testautomation.core.forms.ReplayCapabilities;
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
        Screen screen = oculix.screen();
        // Only the first menu items are compared: later menus differ from form to form.
        Pattern windowAnchor = leadingMenuPattern(FORMS_WINDOW, config.getInt("forms.window.anchor.menu.items", 3));
        double poll = oculix.pollInterval().toSeconds();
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
            Optional<Match> window = oculix.find(screen, windowAnchor, poll);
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
     * Looks through the Forms agent first, then the pictures, then OCR for the status bar's "Record" (a form is loaded).
     *
     * @throws MissingVisualAnchorException when nothing found it and the Navigator picture was never captured
     */
    public boolean isNavigatorActive() {
        if (!hasActiveRegion()) {
            return false;
        }
        double poll = oculix.pollInterval().toSeconds();
        Instant deadline = Instant.now().plus(Duration.ofSeconds(formsTimeout()));

        while (Instant.now().isBefore(deadline)) {
            errorDetector.assertNoError(activeRegion());
            if (agentReportsFirstWindow()) {
                Decisions.replayForms("agent", "Navigator", "the applet reported an open Navigator or profile window");
                JnlpLauncher.bringFormsToFront();
                return true;
            }
            Optional<Match> findProfile = hasImage(FIND_PROFILE) ? findInActive(FIND_PROFILE, poll) : Optional.empty();
            if (findProfile.isPresent()) {
                return activate(findProfile.get(), poll);
            }
            Optional<Match> navigator = hasImage(NAVIGATOR) ? findInActive(NAVIGATOR, poll) : Optional.empty();
            if (navigator.isPresent()) {
                return activate(navigator.get(), poll);
            }
            if (ReplayCapabilities.ocr()) {
                // The status bar, not the Navigator: other windows inside Forms can cover or grey out the Navigator.
                var area = activeRegion();
                var lowerHalf = new org.sikuli.script.Region(area.x, area.y + area.h / 2, area.w, area.h - area.h / 2);
                if (!oculix.findTextRegions(lowerHalf, "Record").isEmpty()) {
                    Decisions.replayForms("ocr", "Forms form", "neither the agent nor a picture found the Navigator; OCR read "
                            + "'Record' in the status bar, so a form is loaded (not necessarily the Navigator)");
                    JnlpLauncher.bringFormsToFront();
                    return true;
                }
            }
            securityDialogs.handleIfPresent(oculix.screen());
        }

        if (!hasImage(NAVIGATOR)) {
            throw new MissingVisualAnchorException("Visual anchor '" + imagesRoot() + "/" + imageKey(NAVIGATOR)
                    + "' is missing (profile '" + AnchorProfile.current() + "'), and neither the Forms agent nor OCR found "
                    + "the Navigator. Capture the picture of the Navigator title.");
        }
        log.warn("Neither the Navigator nor the launched function window is visible in the Forms window");
        return false;
    }

    private boolean agentReportsFirstWindow() {
        return FormsAgentClient.getInstance().snapshot()
                .map(s -> s.windows().stream().anyMatch(w -> w.startsWith("Navigator") || w.startsWith("Find System Profile")))
                .orElse(false);
    }

    /** Clicks the matched title to give the window the keyboard, then confirms the Forms window is still on screen. */
    private boolean activate(org.sikuli.script.Region title, double poll) {
        oculix.click(title, "activate Forms window");
        errorDetector.assertNoError(activeRegion());
        return FormsAgentClient.getInstance().windowBounds().isPresent() || findInActive(FORMS_WINDOW, poll).isPresent();
    }

    /** True when the "Find System Profile Values" window (Profile &gt; System) is shown. */
    public boolean isFindProfileWindowDisplayed() {
        return hasActiveRegion() && findInActive(FIND_PROFILE, oculix.pollInterval().toSeconds()).isPresent();
    }

    /**
     * Best-effort OCR of the bottom-left Oracle Forms status bar (e.g. {@code FRM-40400: Transaction complete}).
     * Returns empty string when {@code status_bar_anchor.png} is not captured or OCR is unavailable.
     */
    public String readStatusBar() {
        if (!hasActiveRegion() || !hasImage(STATUS_BAR)) {
            return "";
        }
        return findInActive(STATUS_BAR, oculix.pollInterval().toSeconds())
                .map(anchor -> oculix.readText(anchor.right(450).intersection(activeRegion())))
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

    /**
     * Opens a Navigator entry by its names, such as {@code Requisitions > Requisitions}: opens closed folders on the
     * way, double-clicks the last entry and waits for the new window.
     */
    public void openFromNavigator(String menuPath) {
        var names = NavigatorMenu.path(menuPath);
        var before = openForms();
        if (!before.isEmpty()) {
            throw new FormsElementNotFoundException("Cannot open '" + menuPath + "' from the Navigator while " + before
                    + " is open. Close it first (F4).");
        }
        for (int i = 0; i < names.size(); i++) {
            var row = menuRow(names.subList(0, i + 1));
            boolean last = i == names.size() - 1;
            if (last && (NavigatorMenu.closedFolder(row) || NavigatorMenu.openFolder(row))) {
                throw new FormsElementNotFoundException("'" + menuPath + "' is a folder, not a function. Add the name under it.");
            }
            if (!last && NavigatorMenu.openFolder(row)) {
                continue;
            }
            doubleClick(row);
            var path = names.subList(0, i + 1);
            if (last) {
                await(() -> !openForms().isEmpty(), "'" + menuPath + "' did not open a window");
            } else {
                await(() -> NavigatorMenu.find(menuRows(), path).map(NavigatorMenu::openFolder).orElse(false),
                        "The Navigator folder '" + names.get(i) + "' did not open");
            }
        }
    }

    /**
     * File > Switch Responsibility from the Navigator, unless it already shows that responsibility. The Navigator
     * title afterwards is the proof.
     */
    public void switchResponsibility(String name) {
        String title = "Navigator - " + name;
        if (hasWindow(title)) {
            return;
        }
        var open = openForms();
        if (!open.isEmpty()) {
            throw new FormsElementNotFoundException("Cannot switch responsibility while " + open + " is open. Close it first (F4).");
        }
        chooseMenu("File > Switch Responsibility");
        await(() -> !openForms().isEmpty(), "The responsibility list did not open");
        oculix.typeIntoFocused(name); // the list opens with its Find field focused
        pauseMillis(300);
        oculix.sendShortcut(null, "ENTER", null);
        pauseMillis(1200);
        if (!hasWindow(title)) {
            chooseInList(name);
        }
        await(() -> hasWindow(title), "The Navigator did not change to '" + name + "'");
    }

    /** A menu entry of the current form by name. Greyed out or missing entries fail with what the menu offers. */
    public void chooseMenu(String path) {
        var result = FormsAgentClient.getInstance().menu(path);
        if (!result.ok()) {
            var menu = path.split(">")[0].trim();
            var offered = FormsAgentClient.getInstance().snapshot().map(s -> s.elements().stream()
                    .filter(e -> "MENUITEM".equals(e.kind()) && e.enabled() && e.label().startsWith(menu + " > "))
                    .map(FormsSnapshot.Element::label).toList()).orElse(java.util.List.of());
            throw new FormsElementNotFoundException("Menu '" + path + "' cannot be chosen: " + result.why()
                    + ". Available now: " + offered);
        }
        pauseMillis(600);
    }

    /**
     * Opens a function through the Navigator's own list (Ctrl+L), so no folder has to be open. {@code name} is the
     * function's name as that list shows it.
     */
    public void openFunction(String name) {
        var before = openForms();
        if (!before.isEmpty()) {
            throw new FormsElementNotFoundException("Cannot open '" + name + "' while " + before + " is open. Close it first (F4).");
        }
        oculix.sendShortcut(null, "l", "CTRL");
        await(() -> hasWindow(FUNCTION_LIST), "The function list (Ctrl+L) did not open");
        oculix.typeIntoFocused(name); // the list opens with its Find field focused
        pauseMillis(500);
        oculix.sendShortcut(null, "ENTER", null);
        pauseMillis(1500);
        if (hasWindow(FUNCTION_LIST)) {
            chooseInList(name);
        }
        await(() -> !hasWindow(FUNCTION_LIST) && !openForms().isEmpty(), "'" + name + "' did not open");
    }

    private static final String FUNCTION_LIST = "Form Functions";

    /** The list is still open: move to the exact entry and press OK. */
    private void chooseInList(String name) {
        var agent = FormsAgentClient.getInstance();
        for (String window : openForms()) {
            var rows = agent.snapshot().map(s -> s.rows(window)).orElse(java.util.List.of());
            int wanted = -1;
            int selected = 0;
            for (int i = 0; i < rows.size(); i++) {
                String label = rows.get(i).label().trim();
                if (wanted < 0 && (label.equalsIgnoreCase(name) || label.toLowerCase(java.util.Locale.ROOT)
                        .endsWith(":" + name.toLowerCase(java.util.Locale.ROOT)))) {
                    wanted = i;
                }
                if ("selected".equals(rows.get(i).text())) {
                    selected = i;
                }
            }
            if (wanted < 0) {
                continue;
            }
            for (int i = selected; i != wanted; i += wanted > i ? 1 : -1) {
                oculix.sendShortcut(null, wanted > i ? "DOWN" : "UP", null);
                pauseMillis(200);
            }
            var ok = agent.snapshot().map(s -> buttonLabel(s, window, "ok")).orElse(null);
            if (ok != null) {
                agent.click(window, ok, 0);
                return;
            }
        }
        throw new FormsElementNotFoundException("'" + name + "' was not found in the list.");
    }

    private boolean hasWindow(String title) {
        return FormsAgentClient.getInstance().snapshot()
                .map(s -> s.windows().stream().anyMatch(w -> w.equalsIgnoreCase(title))).orElse(false);
    }

    /**
     * Closes whatever is open above the Navigator without saving. F4 is pressed only while a form is open, because on
     * the Navigator itself it would leave Forms.
     */
    public void returnToNavigator() {
        var agent = FormsAgentClient.getInstance();
        int maxSteps = config.getInt("forms.exit.f4.presses", 8);
        for (int i = 0; i <= maxSteps; i++) {
            var alert = alertWindow(agent);
            if (alert != null) {
                log.info("Forms alert '{}' -> No", alert.title());
                agent.click(alert.title(), alert.no(), 0);
            } else if (openForms().isEmpty()) {
                return;
            } else if (i < maxSteps && !clickButtonOfPopup(agent)) {
                shortcut(FormsKey.CLOSE_WINDOW);
            }
            pauseMillis(900);
        }
        throw new FormsElementNotFoundException("Could not get back to the Navigator; still open: " + openForms());
    }

    /** A message pop-up with only OK (or Cancel) does not close with F4. */
    private boolean clickButtonOfPopup(FormsAgentClient agent) {
        var snap = agent.snapshot();
        if (snap.isEmpty()) {
            return false;
        }
        for (String window : openForms()) {
            var buttons = snap.get().elements().stream()
                    .filter(e -> "BUTTON".equals(e.kind()) && window.equals(e.window())).toList();
            if (buttons.size() == 1 || buttons.size() == 2) {
                for (String name : new String[] {"ok", "cancel"}) {
                    String label = buttonLabel(snap.get(), window, name);
                    if (label != null) {
                        agent.click(window, label, 0);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Windows open besides the main frame and the Navigator. */
    private java.util.List<String> openForms() {
        var snap = FormsAgentClient.getInstance().snapshot().orElseThrow(() -> new FormsElementNotFoundException(
                "The Forms agent cannot read the Forms window. Is Forms open?"));
        return snap.windows().stream()
                .filter(w -> !w.startsWith("Navigator") && !"Forms main frame".equals(w)).toList();
    }

    private java.util.List<FormsSnapshot.Element> menuRows() {
        return FormsAgentClient.getInstance().snapshot()
                .map(s -> s.elements().stream()
                        .filter(e -> "ROW".equals(e.kind()) && e.window().startsWith("Navigator"))
                        .sorted(java.util.Comparator.comparingInt(FormsSnapshot.Element::y)).toList())
                .orElse(java.util.List.of());
    }

    private FormsSnapshot.Element menuRow(java.util.List<String> path) {
        await(() -> !menuRows().isEmpty(), "The Navigator menu cannot be read. If Forms was opened before the tool was "
                + "updated, close Forms and run again");
        var found = NavigatorMenu.find(menuRows(), path);
        if (found.isEmpty() || !found.get().enabled()) {
            clickButton("Collapse All"); // brings the top of the menu back into view
            pauseMillis(700);
            for (int i = 0; i < path.size() - 1; i++) {
                var folder = NavigatorMenu.find(menuRows(), path.subList(0, i + 1));
                if (folder.isPresent() && NavigatorMenu.closedFolder(folder.get())) {
                    doubleClick(folder.get());
                    pauseMillis(700);
                }
            }
            found = NavigatorMenu.find(menuRows(), path);
        }
        var rows = menuRows();
        var row = found.orElseThrow(() -> {
            var parent = NavigatorMenu.find(rows, path.subList(0, path.size() - 1)).orElse(null);
            return new FormsElementNotFoundException("The Navigator has no '" + String.join(" > ", path) + "'. It shows: "
                    + NavigatorMenu.children(rows, parent).stream().map(NavigatorMenu::name).toList());
        });
        if (!row.enabled()) {
            throw new FormsElementNotFoundException("'" + NavigatorMenu.name(row) + "' is below the visible part of the "
                    + "Navigator. Enlarge the Forms window.");
        }
        return row;
    }

    private void doubleClick(FormsSnapshot.Element row) {
        int x = row.x() + Math.min(row.width() / 2, 100);
        int y = row.y() + row.height() / 2;
        pointerAtPosition("double", x, y, x, y);
    }

    private void await(java.util.function.BooleanSupplier done, String failure) {
        var end = java.time.Instant.now().plusSeconds(config.getInt("forms.timeout.seconds", 45));
        while (!done.getAsBoolean()) {
            if (java.time.Instant.now().isAfter(end)) {
                throw new FormsElementNotFoundException(failure + ".");
            }
            pauseMillis(500);
        }
    }

    /** OCR fallback: reads the exit question, or a "Yes"/"No" alert whose text tells exit from save. Null = no alert. */
    private Boolean answerAlertByOcr() {
        var area = activeRegion();
        // The exit prompt has OK and Cancel, whose underlined letters OCR cannot read. OK is its default button, so Enter
        // answers it, and only after the whole question was read.
        if (!oculix.findTextRegions(area, EXIT_QUESTION).isEmpty()) {
            log.info("Forms alert (OCR) '{}' -> Enter (OK)", EXIT_QUESTION);
            shortcut(FormsKey.ACCEPT);
            return true;
        }
        var yes = oculix.findTextRegions(area, "Yes");
        var no = oculix.findTextRegions(area, "No");
        if (yes.isEmpty() || no.isEmpty()) {
            return null;
        }
        String text = oculix.readText(area).toLowerCase(java.util.Locale.ROOT);
        boolean save = text.contains("save") || text.contains("change") || text.contains("commit");
        boolean exit = text.contains("exit") && !save;
        log.info("Forms alert (OCR) -> {}", exit ? "Yes (exit)" : "No (do not save)");
        oculix.click(exit ? yes.get(0) : no.get(0), exit ? "Alert Yes" : "Alert No");
        return exit;
    }

    private static final String EXIT_QUESTION = "Exit Oracle Applications";

    private record Alert(String title, String yes, String no, boolean exitPrompt) { }

    /** The open alert: a window holding both a Yes and a No button. Its text decides whether it is the exit prompt. */
    private static Alert alertWindow(com.centroid.testautomation.core.forms.FormsAgentClient agent) {
        var snap = agent.snapshot();
        if (snap.isEmpty()) {
            return null;
        }
        for (String window : snap.get().windows()) {
            // The exit prompt has OK and Cancel, and the applet reports it inside the main window. The question must be a
            // label: the File menu holds an entry with the same words.
            String ok = buttonLabel(snap.get(), window, "ok");
            if (ok != null && snap.get().elements().stream().anyMatch(e -> window.equals(e.window()) && "LABEL".equals(e.kind())
                    && (e.label() + " " + e.text()).contains(EXIT_QUESTION + "?"))) {
                return new Alert(window, ok, ok, true);
            }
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
