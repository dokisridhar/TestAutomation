package com.centroid.testautomation.pages.forms.ebs;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.config.Platform;
import com.centroid.testautomation.core.forms.BaseFormsPage;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsElementNotFoundException;
import com.centroid.testautomation.core.forms.FormsKey;
import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.centroid.testautomation.core.forms.JnlpLauncher;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.sikuli.script.Match;
import org.sikuli.script.Region;

import com.centroid.testautomation.core.Waits;

/**
 * Oracle Forms Item Search window ({@code Purchasing, Vision Operations (USA) > Item Search}).
 *
 * <p>Anchors ({@code images/forms/ebs/po/}): {@code organizations_lov_modal.png}, {@code organizations_ok_button.png},
 * and {@code item_search_window_anchor.png}.
 */
public class PoItemSearchPage extends BaseFormsPage {

    static final String ORGANIZATIONS_LOV = "organizations_lov_modal.png";
    static final String ORGANIZATIONS_OK = "organizations_ok_button.png";
    static final String CHANGING_ORG_CAUTION = "changing_org_caution_modal.png";
    static final String FIND_ITEMS_FIND_BUTTON = "find_items_find_button.png";
    static final String ITEM_SEARCH_WINDOW = "item_search_window_anchor.png";
    static final String NAV_CHANGE_ORGANIZATION = "navigator_change_organization.png";
    static final String NAV_ITEM_SEARCH = "navigator_item_search.png";

    /** Title of the results window and label of its item column, as Forms reports them to the UI agent. */
    static final String RESULTS_WINDOW_TITLE = "Item Search";
    static final String FIND_WINDOW_TITLE = "Find Items";
    static final String ORGANIZATIONS_WINDOW_TITLE = "Organizations";
    static final String ITEM_FIELD_LABEL = "Item";
    static final String ORGANIZATION_FIELD_LABEL = "Organization";

    private final FormsErrorDetector errorDetector = new FormsErrorDetector();
    private final FormsAgentClient agent = FormsAgentClient.getInstance();

    public PoItemSearchPage() {
        super("po");
    }

    /** Selects an organization code (e.g. {@code CD}, {@code D1}, {@code D2}) from the Organizations LOV. */
    public void selectOrganization(String orgCode) {
        Match formsWindow = sikuli.waitAndGetRegion(
                sikuli.screen(), pattern("login/" + FormsNavigatorPage.FORMS_WINDOW), formsTimeout());
        setActiveRegion(regionFromAnchorToScreenEdge(formsWindow));
        errorDetector.assertNoError(activeRegion());

        chooseOrganizationInLov(orgCode);
        submitFindUntilResults();
    }

    /**
     * Switches to another organization without restarting Forms: returns to the Navigator, runs "Change
     * Organization", then reopens "Item Search" from the Navigator list and clicks Find. The Organization field
     * on Find Items is locked, so it cannot be used.
     *
     * <p>The whole sequence is retried at most {@code forms.change.org.max.attempts} times (default 3) and then
     * fails with a clear message - it never loops indefinitely.
     */
    public void changeOrganization(String orgCode) {
        if (!hasActiveRegion()) {
            Match formsWindow = sikuli.waitAndGetRegion(
                    sikuli.screen(), pattern("login/" + FormsNavigatorPage.FORMS_WINDOW), formsTimeout());
            setActiveRegion(regionFromAnchorToScreenEdge(formsWindow));
        }
        int maxAttempts = Math.max(1, config.getInt("forms.change.org.max.attempts", 3));
        String lastFailure = "";
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            log.info("Changing organization to {} (attempt {}/{})", orgCode, attempt, maxAttempts);
            closeItemSearchWindows();
            try {
                openNavigatorFunction(NAV_CHANGE_ORGANIZATION, "Change Organization");
                chooseOrganizationInLov(orgCode);
                openNavigatorFunction(NAV_ITEM_SEARCH, "Item Search");
                if (submitFindUntilResults(orgCode)) {
                    Optional<String> wrongOrg = resultsOrganizationMismatch(orgCode);
                    if (wrongOrg.isEmpty()) {
                        return;
                    }
                    lastFailure = "results are for organization '" + wrongOrg.get() + "' instead of '" + orgCode + "'";
                } else {
                    lastFailure = "Item Search results did not open";
                }
            } catch (FormsElementNotFoundException e) {
                lastFailure = e.getMessage();
            }
            log.warn("Change organization to {} failed on attempt {}/{}: {}", orgCode, attempt, maxAttempts, lastFailure);
        }
        throw new FormsElementNotFoundException("Could not change organization to '" + orgCode + "' after "
                + maxAttempts + " attempt(s). Last problem: " + lastFailure
                + ". Raise forms.change.org.max.attempts if Forms is just slow, otherwise check the audit screenshots.");
    }

    /**
     * With the Forms agent on: the first visible result row whose Organization column differs from
     * {@code orgCode} (the LOV can accept the wrong row). Empty when all rows match or the agent cannot tell.
     */
    private Optional<String> resultsOrganizationMismatch(String orgCode) {
        return agent.snapshot().flatMap(s -> s.values(RESULTS_WINDOW_TITLE, ORGANIZATION_FIELD_LABEL).stream()
                .filter(v -> !v.equalsIgnoreCase(orgCode))
                .findFirst());
    }

    /**
     * Opens a function from the Navigator list. The method depends on the OS and on
     * {@code forms.navigator.open.method} (see {@link Platform#navigatorOpenOrder()}):
     * <ul>
     *   <li>{@code double-click}: double-click the entry (used on macOS, where Alt+letter mnemonics do not work);</li>
     *   <li>{@code click-open}: click the entry, confirm it is selected (Forms agent, when on), then press the Open
     *       button shortcut (Alt+O) - the keyboard-first default where mnemonics work (Windows, Linux).</li>
     * </ul>
     * Attempt n uses the n-th method of the order (the last one repeats), so a keyboard path that does not work falls
     * back to the click. After each try the function must really open (LOV, Find Items or results visible); otherwise
     * the try is repeated, at most {@code forms.navigator.open.max.attempts} times, then the step fails. Retries use a
     * short anchor search because a selected row no longer matches its image.
     */
    private void openNavigatorFunction(String imageName, String functionName) {
        List<String> methods = Platform.navigatorOpenOrder();
        int maxTries = Math.max(1, config.getInt("forms.navigator.open.max.attempts", 3));
        int shortSearch = Math.max(1, config.getInt("forms.navigator.open.confirm.seconds", 8));
        for (int attempt = 1; attempt <= maxTries; attempt++) {
            String method = methods.get(Math.min(attempt, methods.size()) - 1);
            Match entry = attempt == 1 ? waitFor(imageName) : waitFor(imageName, shortSearch);
            if (Platform.DOUBLE_CLICK.equals(method)) {
                sikuli.doubleClick(entry, "Navigator: " + functionName);
            } else {
                sikuli.click(entry, "Navigator: " + functionName);
                if (!navigatorSelectionConfirmed(functionName)) {
                    log.warn("Navigator did not select '{}' (try {}/{})", functionName, attempt, maxTries);
                    continue;
                }
                shortcut(FormsKey.OPEN_BUTTON);
            }
            if (navigatorFunctionOpened(shortSearch)) {
                return;
            }
            log.warn("'{}' did not open after {} (try {}/{})", functionName, method, attempt, maxTries);
        }
        throw new FormsElementNotFoundException("Navigator function '" + functionName + "' did not open after "
                + maxTries + " attempt(s) (methods tried: " + methods + "; forms.navigator.open.method="
                + config.get("forms.navigator.open.method", "auto") + ", forms.navigator.open.max.attempts). "
                + "Try another method or check the audit screenshots.");
    }

    /**
     * A Navigator function has opened: the Organizations LOV, the Find Items button/window, the results or the
     * org-change caution is on screen (bounded wait of {@code seconds}).
     */
    private boolean navigatorFunctionOpened(int seconds) {
        double poll = sikuli.pollInterval().toSeconds();
        Instant deadline = Instant.now().plus(Duration.ofSeconds(seconds));
        while (Instant.now().isBefore(deadline)) {
            Optional<FormsSnapshot> snapshot = agent.snapshot();
            if (snapshot.isPresent() && (snapshot.get().hasWindow(FIND_WINDOW_TITLE)
                    || snapshot.get().hasWindow(RESULTS_WINDOW_TITLE))) {
                return true;
            }
            if (findInActive(ORGANIZATIONS_LOV, poll).isPresent()
                    || (hasImage(FIND_ITEMS_FIND_BUTTON) && findInActive(FIND_ITEMS_FIND_BUTTON, 0).isPresent())
                    || (hasImage(CHANGING_ORG_CAUTION) && findInActive(CHANGING_ORG_CAUTION, 0).isPresent())) {
                return true;
            }
        }
        return false;
    }

    /** True when the agent shows the function as selected; true without verification when the agent is unavailable. */
    private boolean navigatorSelectionConfirmed(String functionName) {
        if (agent.snapshot().isEmpty()) {
            return true;
        }
        try {
            Waits.until("Navigator to show '" + functionName + "' as selected (Forms agent)",
                    Duration.ofSeconds(config.getInt("forms.navigator.select.confirm.seconds", 3)),
                    sikuli.pollInterval(),
                    () -> agent.snapshot().filter(s -> isSelectedInNavigator(s, functionName)).orElse(null));
            return true;
        } catch (com.centroid.testautomation.core.WaitTimeoutException e) {
            return false;
        }
    }

    private static boolean isSelectedInNavigator(FormsSnapshot snapshot, String functionName) {
        String description = snapshot.valueInWindowStartingWith("Navigator", "Description");
        String hierarchy = snapshot.valueInWindowStartingWith("Navigator", "Hierarchy");
        return functionName.equalsIgnoreCase(description) || hierarchy.toLowerCase(java.util.Locale.ROOT)
                .startsWith(functionName.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Returns to the Navigator. F4 closes the whole Item Search form (results and Find Items together) and, on the
     * Navigator itself, asks to exit Oracle Applications - so F4 must never be sent blindly twice.
     *
     * <ul>
     *   <li>With the Forms agent on, F4 is sent only while Item Search / Find Items is really open, waiting for each
     *       close to take effect.</li>
     *   <li>Without the agent, F4 is sent only while the Navigator's "Change Organization" entry is not visible, and
     *       the Navigator is re-checked after every press (at most twice).</li>
     * </ul>
     */
    private void closeItemSearchWindows() {
        if (agent.snapshot().isEmpty()) {
            int wait = Math.max(1, config.getInt("forms.navigator.open.confirm.seconds", 8));
            for (int press = 0; press < 2; press++) {
                if (findInActive(NAV_CHANGE_ORGANIZATION, press == 0 ? 0 : wait).isPresent()) {
                    return; // already on the Navigator: another F4 would offer to exit Oracle Applications
                }
                shortcut(FormsKey.CLOSE_WINDOW);
                if (findInActive(NAV_CHANGE_ORGANIZATION, wait).isPresent()) {
                    return;
                }
            }
            return;
        }
        for (int attempt = 1; attempt <= 3; attempt++) {
            Optional<FormsSnapshot> now = agent.snapshot();
            if (now.isEmpty() || !itemSearchOpen(now.get())) {
                return;
            }
            List<String> before = now.get().windows();
            shortcut(FormsKey.CLOSE_WINDOW);
            try {
                Waits.until("Item Search windows to close after F4 (Forms agent)",
                        Duration.ofSeconds(formsTimeout()), sikuli.pollInterval(),
                        () -> agent.snapshot().filter(s -> !s.windows().equals(before)).orElse(null));
            } catch (com.centroid.testautomation.core.WaitTimeoutException e) {
                log.warn("Forms windows did not change after F4 ({}); re-checking", e.getMessage());
            }
        }
    }

    private static boolean itemSearchOpen(FormsSnapshot snapshot) {
        return snapshot.hasWindow(RESULTS_WINDOW_TITLE) || snapshot.hasWindow(FIND_WINDOW_TITLE);
    }

    /**
     * Chooses an organization in the Organizations LOV: types the code into the LOV's Find field and runs the
     * filter with Enter, then - with the Forms agent on - picks the row by keyboard and verifies it
     * ({@link #selectLovRowByKeyboard}). When the agent is off, or the keyboard selection cannot be verified,
     * it falls back to the original behaviour: accept with Enter or click the OK button.
     */
    private void chooseOrganizationInLov(String orgCode) {
        Match lov = waitForOrganizationsLov();
        // Click the Find input field just below the "Organizations" title bar so all characters are captured.
        sikuli.typeSafe(lov.below(80), orgCode); // centre lands on the Find field (~40px under the title text)
        shortcut(FormsKey.ACCEPT);
        if (selectLovRowByKeyboard(orgCode)) {
            return;
        }

        // If filtering leaves the LOV open on the matching row, accept/click OK to confirm it.
        double poll = sikuli.pollInterval().toSeconds();
        if (findInActive(ORGANIZATIONS_LOV, poll).isPresent()) {
            if (hasImage(ORGANIZATIONS_OK)) {
                findInActive(ORGANIZATIONS_OK, poll).ifPresentOrElse(
                        ok -> sikuli.click(ok, "Organizations OK"),
                        () -> shortcut(FormsKey.ACCEPT));
            } else {
                shortcut(FormsKey.ACCEPT);
            }
        }
    }

    /**
     * Keyboard-first LOV selection, verified through the Forms agent: waits until the LOV lists the organization,
     * moves the highlight with Down/Up until it is on that row (at most {@code forms.lov.select.max.moves} correction
     * rounds), accepts with Enter and waits for the LOV to close. Only keys that work on every platform are used
     * (Enter and the arrow keys; Alt mnemonics do not work on macOS).
     *
     * @return {@code true} when the LOV closed on the requested row; {@code false} when the agent is unavailable or
     *         the selection could not be confirmed - the caller then falls back to the click-based path
     */
    private boolean selectLovRowByKeyboard(String orgCode) {
        if (agent.snapshot().isEmpty()) {
            return false;
        }
        int maxRounds = Math.max(1, config.getInt("forms.lov.select.max.moves", 3));
        Duration confirm = Duration.ofSeconds(Math.max(1, config.getInt("forms.lov.select.confirm.seconds", 8)));
        try {
            // After the filter Enter the LOV either lists the organization, or - when exactly one row matches - Forms
            // accepts it at once and the LOV is already gone.
            FormsSnapshot afterFilter = Waits.until("Organizations LOV to list " + orgCode + " or close (Forms agent)",
                    confirm, sikuli.pollInterval(), () -> agent.snapshot()
                            .filter(s -> !s.hasWindow(ORGANIZATIONS_WINDOW_TITLE) || lovRowIndex(s, orgCode) >= 0)
                            .orElse(null));
            if (!afterFilter.hasWindow(ORGANIZATIONS_WINDOW_TITLE)) {
                log.info("Organizations LOV closed right after the filter (single match accepted) for {}", orgCode);
                return true;
            }
            for (int round = 1; round <= maxRounds + 1; round++) {
                Optional<FormsSnapshot> now = agent.snapshot();
                if (now.isEmpty()) {
                    return false;
                }
                FormsSnapshot lov = now.get();
                if (!lov.hasWindow(ORGANIZATIONS_WINDOW_TITLE)) {
                    return true; // already closed
                }
                int target = lovRowIndex(lov, orgCode);
                int selected = lov.selectedRow(ORGANIZATIONS_WINDOW_TITLE).map(FormsSnapshot.Element::y).orElse(-1);
                if (target < 0) {
                    return false;
                }
                if (selected == target) {
                    shortcut(FormsKey.ACCEPT);
                    Waits.until("Organizations LOV to close (Forms agent)", confirm, sikuli.pollInterval(),
                            () -> agent.snapshot().filter(s -> !s.hasWindow(ORGANIZATIONS_WINDOW_TITLE)).orElse(null));
                    return true;
                }
                log.info("Organizations LOV highlight is on row {} but {} is row {} - moving with the arrow keys",
                        selected, orgCode, target);
                for (int step = 0; step < Math.abs(target - selected); step++) {
                    shortcut(target > selected ? FormsKey.NEXT_RECORD : FormsKey.PREVIOUS_RECORD);
                }
                int expected = target;
                try {
                    Waits.until("Organizations LOV highlight to move to " + orgCode + " (Forms agent)", confirm,
                            sikuli.pollInterval(), () -> agent.snapshot()
                                    .filter(s -> s.selectedRow(ORGANIZATIONS_WINDOW_TITLE)
                                            .map(r -> r.y() == lovRowIndex(s, orgCode)).orElse(false)
                                            || !s.hasWindow(ORGANIZATIONS_WINDOW_TITLE))
                                    .orElse(null));
                } catch (com.centroid.testautomation.core.WaitTimeoutException e) {
                    log.warn("LOV highlight did not reach row {} (round {}/{})", expected, round, maxRounds);
                }
            }
        } catch (com.centroid.testautomation.core.WaitTimeoutException e) {
            log.warn("Keyboard LOV selection of {} could not be confirmed ({}); falling back to clicking OK",
                    orgCode, e.getMessage());
            agent.snapshot().ifPresent(s -> log.warn("Forms agent saw windows {} and {} list row(s): {}", s.windows(),
                    s.elements().stream().filter(el -> "ROW".equals(el.kind())).count(),
                    s.elements().stream().filter(el -> "ROW".equals(el.kind()))
                            .map(el -> el.window() + "#" + el.y() + ":" + el.label() + (el.text().isEmpty() ? "" : "*"))
                            .limit(12).toList()));
        }
        return false;
    }

    /** Index of the LOV row whose code is {@code orgCode}, or -1. */
    private static int lovRowIndex(FormsSnapshot snapshot, String orgCode) {
        return snapshot.rows(ORGANIZATIONS_WINDOW_TITLE).stream()
                .filter(r -> FormsSnapshot.rowHasCode(r, orgCode))
                .map(FormsSnapshot.Element::y)
                .findFirst()
                .orElse(-1);
    }

    private void submitFindUntilResults() {
        submitFindUntilResults(null);
    }

    /**
     * Dismisses APP-INV-05197 if shown and clicks Find until the Item Search results open. When
     * {@code orgCode} is given and the Organizations LOV pops up again, the same organization is chosen - at most
     * {@code forms.lov.reselect.max.attempts} times (default 3).
     *
     * @return {@code true} when the results opened; {@code false} on timeout or too many LOV re-selections
     */
    private boolean submitFindUntilResults(String orgCode) {
        double poll = sikuli.pollInterval().toSeconds();
        int maxReselects = Math.max(1, config.getInt("forms.lov.reselect.max.attempts", 3));
        int reselects = 0;
        Instant deadline = Instant.now().plus(Duration.ofSeconds(formsTimeout()));
        while (Instant.now().isBefore(deadline)) {
            if (orgCode != null && findInActive(ORGANIZATIONS_LOV, 0).isPresent()) {
                if (++reselects > maxReselects) {
                    log.warn("Organizations LOV came back {} times - giving up on this attempt", reselects - 1);
                    return false;
                }
                log.info("Organizations LOV shown again after reopening Item Search - choosing {} ({}/{})",
                        orgCode, reselects, maxReselects);
                chooseOrganizationInLov(orgCode);
            }
            if (hasImage(CHANGING_ORG_CAUTION) && findInActive(CHANGING_ORG_CAUTION, poll).isPresent()) {
                log.info("APP-INV-05197 caution detected - accepting");
                shortcut(FormsKey.ACCEPT);
            }
            if (resultsWindowVisible(poll)) {
                return true;
            }
            if (findItemsWindowMayBeOpen() && hasImage(FIND_ITEMS_FIND_BUTTON)) {
                Optional<Match> findBtn = findInActive(FIND_ITEMS_FIND_BUTTON, poll);
                if (findBtn.isPresent()) {
                    sikuli.click(findBtn.get(), "Find Items");
                } else {
                    // The IDE/terminal that launched the run can steal focus and cover Forms.
                    com.centroid.testautomation.core.forms.JnlpLauncher.bringFormsToFront();
                }
            }
        }
        return false;
    }

    /**
     * Item Search results are open. Forms opens the (empty) Item Search window together with Find Items, so the
     * window's mere presence is not enough: with the agent the window must list items. Without the agent the
     * window anchor image is used, as before.
     */
    private boolean resultsWindowVisible(double pollSeconds) {
        Optional<FormsSnapshot> snapshot = agent.snapshot();
        if (snapshot.isPresent()) {
            if (!snapshot.get().values(RESULTS_WINDOW_TITLE, ITEM_FIELD_LABEL).isEmpty()) {
                return true;
            }
            if (snapshot.get().hasWindow(FIND_WINDOW_TITLE)) {
                return false; // Find Items is still in front: Find has not been run yet
            }
        }
        return findInActive(ITEM_SEARCH_WINDOW, pollSeconds).isPresent();
    }

    /** With the agent, Find is only clicked while the Find Items window is shown; without it, always (as before). */
    private boolean findItemsWindowMayBeOpen() {
        return agent.snapshot().map(s -> s.hasWindow(FIND_WINDOW_TITLE)).orElse(true);
    }

    /**
     * Waits for the Organizations LOV, re-raising the Forms window on each poll: the IDE/terminal that launched
     * the run can steal focus and cover the dialog, which makes the anchor impossible to match.
     */
    private Match waitForOrganizationsLov() {
        double poll = sikuli.pollInterval().toSeconds();
        Instant deadline = Instant.now().plus(Duration.ofSeconds(formsTimeout()));
        while (Instant.now().isBefore(deadline)) {
            Optional<Match> found = findInActive(ORGANIZATIONS_LOV, poll);
            if (found.isPresent()) {
                return found.get();
            }
            com.centroid.testautomation.core.forms.JnlpLauncher.bringFormsToFront();
        }
        return waitFor(ORGANIZATIONS_LOV, 1); // throws the standard element-not-found exception with hints
    }

    /**
     * Reads the Item Search results so step definitions can assert expected item IDs.
     *
     * <p>With {@code forms.agent.enabled=true} the visible grid is read straight from the Forms UI (exact field
     * values, no OCR). When the agent is disabled or cannot attach, the results region is read via OCR as before.
     */
    public String readResultsText() {
        if (!hasActiveRegion()) {
            Match formsWindow = sikuli.waitAndGetRegion(
                    sikuli.screen(), pattern("login/" + FormsNavigatorPage.FORMS_WINDOW), formsTimeout());
            setActiveRegion(regionFromAnchorToScreenEdge(formsWindow));
        }
        Optional<String> viaAgent = readResultsViaAgent();
        if (viaAgent.isPresent()) {
            errorDetector.assertNoError(activeRegion());
            return viaAgent.get();
        }
        return readResultsViaOcr();
    }

    /** Waits (bounded) until the results window lists items, then returns its text; empty = use OCR instead. */
    private Optional<String> readResultsViaAgent() {
        if (agent.snapshot().isEmpty()) {
            return Optional.empty(); // agent disabled or not attachable
        }
        FormsSnapshot ready;
        try {
            ready = Waits.until("Item Search results to list items (Forms agent)",
                    Duration.ofSeconds(formsTimeout()), sikuli.pollInterval(),
                    () -> agent.snapshot()
                            .filter(s -> s.hasWindow(RESULTS_WINDOW_TITLE)
                                    && !s.values(RESULTS_WINDOW_TITLE, ITEM_FIELD_LABEL).isEmpty())
                            .orElse(null));
        } catch (com.centroid.testautomation.core.WaitTimeoutException e) {
            log.warn("Forms agent saw no Item Search results ({}); falling back to OCR", e.getMessage());
            return Optional.empty();
        }
        if (!ready.hasFocusIn(RESULTS_WINDOW_TITLE) && hasImage(ITEM_SEARCH_WINDOW)) {
            findInActive(ITEM_SEARCH_WINDOW, sikuli.pollInterval().toSeconds())
                    .ifPresent(header -> sikuli.click(header, "focus Item Search window"));
        }
        String text = ready.windowText(RESULTS_WINDOW_TITLE);
        log.info("Item Search results read via Forms agent:\n{}", text);
        return Optional.of(text);
    }

    private String readResultsViaOcr() {
        Match header = waitFor(ITEM_SEARCH_WINDOW);
        sikuli.click(header, "focus Item Search window");
        errorDetector.assertNoError(activeRegion());

        Region tableArea = header.below(580).grow(540, 0).intersection(activeRegion());
        String text = sikuli.readText(tableArea);
        log.info("Item Search OCR text:\n{}", text);
        return text;
    }

    public boolean resultsContainAll(List<String> expectedItems) {
        return findMissingItems(expectedItems).isEmpty();
    }

    /**
     * Returns the expected items that were NOT found in the results (empty = all found). If some are missing
     * from the visible rows, scrolls the results with Page Down (up to {@code forms.results.max.pages}) and
     * keeps reading until everything is found, the text stops changing, or the page limit is reached.
     */
    public List<String> findMissingItems(List<String> expectedItems) {
        String text = readResultsText();
        if (text.isBlank()) {
            throw new FormsElementNotFoundException("No text read from Item Search results (Forms agent and OCR)");
        }
        StringBuilder seen = new StringBuilder(text);
        List<String> missing = missingFrom(expectedItems, seen);
        int maxPages = com.centroid.testautomation.core.config.ConfigManager.getInstance().getInt("forms.results.max.pages", 6);
        String previous = text;
        for (int page = 1; page <= maxPages && !missing.isEmpty(); page++) {
            shortcut(FormsKey.SCROLL_DOWN);
            String next = readResultsText();
            if (next.equals(previous)) {
                break; // end of the list
            }
            seen.append('\n').append(next);
            previous = next;
            missing = missingFrom(expectedItems, seen);
        }
        lastResultsText = seen.toString();
        return missing;
    }

    /** All OCR text gathered by the last {@link #findMissingItems(List)} call, for failure messages. */
    public String lastResultsText() {
        return lastResultsText;
    }

    private String lastResultsText = "";

    private static List<String> missingFrom(List<String> expectedItems, CharSequence text) {
        String haystack = text.toString();
        return expectedItems.stream().filter(item -> !haystack.contains(item)).toList();
    }
}
