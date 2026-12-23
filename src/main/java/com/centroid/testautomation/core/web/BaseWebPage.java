package com.centroid.testautomation.core.web;

import com.centroid.testautomation.core.CapturedValues;
import com.centroid.testautomation.core.WaitTimeoutException;
import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.core.report.SecretMasker;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.TimeoutError;
import com.microsoft.playwright.options.SelectOption;
import com.microsoft.playwright.options.WaitForSelectorState;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Base class for Playwright OAF page objects. Playwright auto-waits for an element to be visible, enabled and
 * stable before every action, so there are no hand-written retry loops; every interaction still records a
 * pre-click audit screenshot with the target element outlined.
 *
 * <p>Locators are Playwright selector strings: {@code xpath=//a[...]}, {@code css=#id} or plain CSS. Use
 * {@link #xpath} / {@link #css} to build them. A selector that matches several elements acts on the first one,
 * as the Selenium version did.
 */
public abstract class BaseWebPage {

    protected final Logger log = LoggerFactory.getLogger(getClass());
    protected final ConfigManager config;
    private final Duration timeout;

    protected BaseWebPage() {
        this.config = ConfigManager.getInstance();
        this.timeout = Duration.ofSeconds(config.getInt("web.timeout.seconds", 15));
    }

    /** The page the tests drive (re-read on every use, because session reuse can switch the active tab). */
    protected Page page() {
        return DriverManager.getPage();
    }

    public static String xpath(String expression) {
        return "xpath=" + expression;
    }

    public static String css(String selector) {
        return "css=" + selector;
    }

    protected void open(String url) {
        log.info("Opening {}", url);
        page().navigate(url);
        settle();
    }

    /** Waits for a load, refresh or partial refresh to finish; before every read and around every action. */
    protected void settle() {
        PageSettle.await(page());
    }

    private Locator first(String selector) {
        // first VISIBLE match: an earlier hidden element with the same text must not be waited on
        return page().locator(selector).filter(new Locator.FilterOptions().setVisible(true)).first();
    }

    /**
     * Clicks a link named by its folder path ({@link TreePath}), expanding folders on the way. A folder that is already
     * open is left alone, so replay does not collapse it. Returns false when the label is not a path.
     */
    protected boolean selectTreeIfPath(String label) {
        if (!TreePath.isPath(label)) {
            return false;
        }
        long end = System.nanoTime() + timeout.toNanos();
        int matches = 0;
        boolean open = false;
        int reclicks = 0;
        long retryAt = System.nanoTime() + java.time.Duration.ofSeconds(4).toNanos();
        while (true) {
            try {
                page().evaluate(TreePath.DEFS);
                @SuppressWarnings("unchecked")
                java.util.Map<String, Object> r = (java.util.Map<String, Object>) page().evaluate(
                        "p => window.__ebsTree.find(p)", label);
                matches = ((Number) r.get("n")).intValue();
                open = Boolean.TRUE.equals(r.get("open"));
            } catch (PlaywrightException e) {
                log.debug("Tree lookup retry ({}): {}", label, e.getMessage());
            }
            if (matches > 0 || System.nanoTime() > end) {
                break;
            }
            com.centroid.testautomation.core.RunStopSignal.check();
            page().waitForTimeout(250);
            // the parent click can land before the page's expand script is ready: re-click a still-closed parent
            if (System.nanoTime() > retryAt && reclicks < 2) {
                reclicks++;
                retryAt = System.nanoTime() + java.time.Duration.ofSeconds(4).toNanos();
                reopenParent(label);
            }
        }
        if (matches == 0) {
            throw targetNotFound(label);
        }
        if (matches > 1) {
            log.warn("'{}' matched {} visible links; using the first", label, matches);
        }
        if (open) {
            log.info("Web click skipped, folder already open: {}", label);
            return true;
        }
        click("css=[data-ebs-target]", label);
        return true;
    }

    /** Clicks the folder above {@code label} when it is visible but closed. Quiet when it is not there. */
    private void reopenParent(String label) {
        try {
            int cut = label.lastIndexOf(TreePath.SEP);
            if (cut < 0) {
                return;
            }
            String parent = label.substring(0, cut);
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> r = (java.util.Map<String, Object>) page().evaluate(
                    "p => window.__ebsTree.find(p)", parent);
            if (((Number) r.get("n")).intValue() > 0 && !Boolean.TRUE.equals(r.get("open"))) {
                log.info("Folder '{}' did not open; clicking it again", parent);
                click("css=[data-ebs-target]", parent);
            }
        } catch (RuntimeException e) {
            log.debug("Parent re-click skipped ({}): {}", label, e.getMessage());
        }
    }

    /**
     * Stops the run with a clear message when a recorded target is not on the page. Lists a few visible link texts so
     * the reader can see what the logged-in user does have (for EBS Home: the user's responsibilities).
     */
    protected RecordedTargetNotFoundException targetNotFound(String label) {
        List<String> seen = new ArrayList<>();
        try {
            for (Locator a : page().locator("a").all()) {
                if (seen.size() >= 25) {
                    break;
                }
                if (!a.isVisible()) {
                    continue;
                }
                String text = a.innerText() == null ? "" : a.innerText().strip();
                if (!text.isEmpty() && !seen.contains(text)) {
                    seen.add(text);
                }
            }
        } catch (RuntimeException e) {
            log.debug("Could not list the visible links: {}", e.toString());
        }
        String found = "";
        try {
            if (TreePath.isPath(label)) {
                found = " (matched as a menu path: none visible)";
            } else {
                Locator any = page().locator("xpath=//a[normalize-space(.)=" + xpathQuote(label) + "]");
                found = " (links with this text: " + any.count() + " in the page, "
                        + any.filter(new Locator.FilterOptions().setVisible(true)).count() + " visible)";
            }
        } catch (RuntimeException e) {
            log.debug("Could not count matches for {}: {}", label, e.toString());
        }
        String msg = "No valid responsibility or link '" + label + "' for the logged-in user: it is not on the page. "
                + "If it is a responsibility, this user does not have it - run with a user that does, or assign it. "
                + "Stopping the test." + found + " Visible links: " + seen;
        log.error(msg);
        return new RecordedTargetNotFoundException(msg);
    }

    /**
     * First candidate that is visible within a short probe; otherwise waits the normal timeout for the first one and,
     * if it never shows, stops the run with {@link #targetNotFound}.
     */
    protected String firstVisibleOrFail(List<String> candidates, String label) {
        return firstVisibleOrFail(candidates, label, () -> targetNotFound(label));
    }

    /** As above, with the caller's own failure, for a target that is not a link or responsibility. */
    protected String firstVisibleOrFail(List<String> candidates, String label, Supplier<RuntimeException> notFound) {
        int tried = 0;
        settle();
        for (String selector : candidates) {
            tried++;
            if (isDisplayed(selector, Duration.ofSeconds(2))) {
                com.centroid.testautomation.core.Decisions.replayWeb("playwright locator " + tried + " of " + candidates.size(), label,
                        (tried == 1 ? "the first recorded locator was visible: " : "locators 1-" + (tried - 1) + " were not visible within 2s, so this fallback was used: ") + selector);
                return selector;
            }
        }
        com.centroid.testautomation.core.Decisions.replayWeb("playwright locator 1 (waiting)", label,
                "none of the " + candidates.size() + " recorded locators was visible within 2s; waiting the full timeout for the first: " + candidates.get(0));
        try {
            waitVisible(candidates.get(0));
            return candidates.get(0);
        } catch (TimeoutError e) {
            throw notFound.get();
        }
    }

    /** Waits until the first match is visible. @throws TimeoutError when it never is */
    protected Locator waitVisible(String selector) {
        settle();
        Locator locator = first(selector);
        waitVisibleStoppable(locator, timeout);
        return locator;
    }

    /** Waits for visibility in slices of at most half a second so the Stop button is heard; times out as usual. */
    private static void waitVisibleStoppable(Locator locator, Duration total) {
        long deadline = System.nanoTime() + total.toNanos();
        while (true) {
            com.centroid.testautomation.core.RunStopSignal.check();
            long leftMs = Math.max(1, (deadline - System.nanoTime()) / 1_000_000L);
            try {
                locator.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
                        .setTimeout((double) Math.min(leftMs, 500)));
                return;
            } catch (TimeoutError e) {
                if (System.nanoTime() >= deadline) {
                    throw e;
                }
            }
        }
    }

    protected boolean isDisplayed(String selector, Duration wait) {
        try {
            waitVisibleStoppable(first(selector), wait);
            return true;
        } catch (TimeoutError e) {
            return false;
        }
    }

    protected boolean waitForTitleContains(String fragment) {
        return waitUntil(() -> page().title().contains(fragment));
    }

    /** Polls a page condition for the normal timeout; {@code false} when it never holds. */
    protected boolean waitUntil(Supplier<Boolean> condition) {
        try {
            Waits.until("page condition", timeout, Duration.ofMillis(250), condition);
            return true;
        } catch (com.centroid.testautomation.core.WaitTimeoutException e) {
            return false;
        }
    }

    /** Clicks after an audit screenshot showing the element outlined. Playwright waits until it is clickable. */
    protected void click(String selector, String description) {
        Locator element = waitVisible(selector);
        auditWithHighlight(element, "click " + description);
        log.info("Web click: {}", description);
        element.click(new Locator.ClickOptions().setTimeout((double) timeout.toMillis()));
        settle();
    }

    protected void type(String selector, String text, String description) {
        Locator element = waitVisible(selector);
        auditWithHighlight(element, "type " + description);
        log.info("Web type into {}: '{}'", description, SecretMasker.mask(text));
        element.fill(text);
        // Tab out as a person does: EBS validates a field, and fills the ones that depend on it, only when it is left.
        if (config.getBoolean("web.auto.tab", true)) {
            element.press("Tab");
        }
        settle();
    }

    /** Presses a key ({@code Tab}, {@code Enter}, {@code Shift+Tab}) on whatever has the focus. */
    public void press(String key) {
        settle();
        log.info("Web key: {}", key);
        page().keyboard().press(key);
        settle();
    }

    /** Types a secret without logging it or taking an audit screenshot. */
    protected void typeSecret(String selector, String secret, String description) {
        SecretMasker.register(secret);
        Locator element = waitVisible(selector);
        try (AuditScreenshotManager.Suppression ignored = AuditScreenshotManager.suppress()) {
            log.info("Web type into {}: <secret>", description);
            element.fill(secret);
        }
        settle();
    }

    /** Picks the option whose visible text is {@code visibleText} in a {@code <select>}. */
    protected void choose(String selector, String visibleText, String description) {
        Locator element = waitVisible(selector);
        AuditScreenshotManager.beforeWebAction("choose " + description);
        element.selectOption(new SelectOption().setLabel(visibleText));
        settle();
    }

    protected List<Locator> findAll(String selector) {
        return page().locator(selector).all();
    }

    /** True when at least one match is currently visible (no waiting). */
    protected boolean anyVisible(String selector) {
        return findAll(selector).stream().anyMatch(Locator::isVisible);
    }

    /**
     * Reads the value shown for a field and records it under {@code name} for the report and later steps. The field is
     * found by the recorded locators when it was recorded, otherwise by its on-screen label (the label's own
     * {@code for} target, the input titled with the label, or the first input or text after the label). Waits
     * for a value because Oracle fills a number such as a requisition number in only after Save returns.
     */
    protected String capture(List<String> recordedLocators, String label, String name) {
        boolean focused = label == null || label.isBlank();
        // The label is the steadier handle: OAF regenerates ids, so recorded id/name locators come after it.
        List<String> candidates = new ArrayList<>();
        if (!focused) {
            candidates.addAll(labelLocators(label));
        }
        candidates.addAll(recordedLocators);
        // The last label locator ("whatever follows the label") can pick a neighbouring field, so the value that is
        // visibly beside the label is tried before it.
        int exact = focused ? 0 : 2;
        String shown = focused ? "the focused field" : "'" + label + "'";
        settle();
        AuditScreenshotManager.beforeWebAction("capture " + shown);
        String value;
        try {
            value = Waits.until("a value in " + shown, timeout.multipliedBy(2), Duration.ofMillis(500),
                    () -> {
                        if (focused) {
                            return readFocusedValue();
                        }
                        String found = readFirstValue(candidates.subList(0, exact));
                        if (found == null) {
                            found = readBeside(page(), label);
                        }
                        return found != null ? found : readFirstValue(candidates.subList(exact, candidates.size()));
                    }).strip();
        } catch (WaitTimeoutException e) {
            throw new IllegalStateException("Could not capture '" + label + "' as '" + name + "': the field was not found "
                    + "on the page or stayed empty. Tried " + candidates.size() + " locators. Page: " + page().title(), e);
        }
        CapturedValues.record(name, focused ? "(focused field)" : label, value, "OAF", page().title());
        return value;
    }

    /** Locators that find a field from its on-screen label, most precise first. */
    static List<String> labelLocators(String label) {
        String q = xpathText(label);
        String q2 = xpathText(label + ":");
        String cell = "//*[self::label or self::span or self::td or self::th][normalize-space(.)=" + q
                + " or normalize-space(.)=" + q2 + "]";
        List<String> out = new ArrayList<>();
        out.add(xpath("//input[@id=" + cell + "/@for]"));
        out.add(xpath("//*[@title=" + q + " or @aria-label=" + q + "][self::input or self::textarea or self::select or self::span]"));
        out.add(xpath(cell + "/following::*[self::input[not(@type='hidden')] or self::textarea or self::select or self::span[normalize-space(.)!='']][1]"));
        return out;
    }

    private static String xpathText(String text) {
        if (!text.contains("'")) {
            return "'" + text + "'";
        }
        return "concat('" + text.replace("'", "', \"'\", '") + "')";
    }

    /**
     * The value shown just right of {@code label} on the same line, or {@code null}. Works from what is on screen, so
     * it does not matter which tags OAF uses for a read-only "Label: value" pair, or whether the label holds a colon,
     * a required-field star or non-breaking spaces.
     */
    static String readBeside(Page page, String label) {
        Object v = page.evaluate(BESIDE_SCRIPT, label);
        return v == null || v.toString().isBlank() ? null : v.toString();
    }

    private static final String BESIDE_SCRIPT = """
            label => {
              const clean = s => (s || '').replace(/\\s+/g, ' ').trim();
              const bare = s => clean(s).replace(/^\\*\\s*/, '').replace(/\\s*:$/, '');
              const want = bare(label);
              const shown = e => e.checkVisibility ? e.checkVisibility({visibilityProperty: true}) : true;
              const box = n => { const r = document.createRange(); r.selectNodeContents(n); return r.getBoundingClientRect(); };
              const texts = [];
              const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
              for (let n = walker.nextNode(); n; n = walker.nextNode()) {
                const e = n.parentElement;
                if (!clean(n.data) || e.closest('script,style,select,textarea') || !shown(e)) continue;
                const r = box(n);
                if (r.width > 0) texts.push({ node: n, el: e, text: clean(n.data), r: r });
              }
              const fields = [...document.querySelectorAll('input:not([type=hidden]),select,textarea')]
                  .filter(shown).map(e => ({ el: e, field: true, r: e.getBoundingClientRect() }));
              for (const t of texts) {
                if (bare(t.text) !== want) continue;
                const line = (t.r.top + t.r.bottom) / 2;
                const next = texts.concat(fields)
                    .filter(c => c !== t && c.r.top < line && c.r.bottom > line
                        && c.r.left >= t.r.right - 2 && c.r.left - t.r.right < 150
                        && (c.field || c.text !== ':'))
                    .sort((a, b) => a.r.left - b.r.left)[0];
                if (!next) continue;
                if (!next.field) return next.text;
                const value = next.el.tagName === 'SELECT'
                    ? (next.el.selectedOptions[0] || {}).text : next.el.value;
                if (clean(value)) return value;
              }
              return null;
            }
            """;

    /** Value of the field that has the keyboard focus (the highlighted field), or {@code null} when it has none or is empty. */
    private String readFocusedValue() {
        Object v = page().evaluate("() => { var e = document.activeElement; if (!e || e === document.body) return null;"
                + " var t = (e.tagName || '').toLowerCase();"
                + " return (t === 'input' || t === 'textarea' || t === 'select') ? e.value : (e.innerText || e.textContent); }");
        return v == null || v.toString().isBlank() ? null : v.toString();
    }

    /** The first non-blank value among the visible matches of the selectors, or {@code null}. */
    private String readFirstValue(List<String> selectors) {
        for (String selector : selectors) {
            for (Locator element : findAll(selector)) {
                try {
                    if (!element.isVisible()) {
                        continue;
                    }
                    String tag = String.valueOf(element.evaluate("e => e.tagName.toLowerCase()"));
                    String text = switch (tag) {
                        case "input", "textarea", "select" -> element.inputValue();
                        default -> element.innerText();
                    };
                    if (text != null && !text.isBlank()) {
                        return text;
                    }
                } catch (RuntimeException e) {
                    log.debug("Capture candidate {} skipped: {}", selector, e.toString());
                }
            }
        }
        return null;
    }

    private static String xpathQuote(String s) {
        return s.contains("'") ? "concat('" + s.replace("'", "',\"'\",'") + "')" : "'" + s + "'";
    }

    /** Visible text of the first visible match, if any (no waiting). */
    protected java.util.Optional<String> firstVisibleText(String selector) {
        return findAll(selector).stream()
                .filter(Locator::isVisible)
                .map(Locator::innerText)
                .filter(t -> !t.isBlank())
                .findFirst();
    }

    private void auditWithHighlight(Locator element, String action) {
        String previous = null;
        try {
            element.scrollIntoViewIfNeeded();
            Object old = element.evaluate(
                    "e => { var o = e.style.outline; e.style.outline = '3px solid #e60000'; return o; }");
            previous = old == null ? "" : old.toString();
        } catch (PlaywrightException e) {
            log.debug("Could not highlight element for audit: {}", e.getMessage());
        }
        AuditScreenshotManager.beforeWebAction(action);
        if (previous != null) {
            try {
                element.evaluate("(e, o) => { e.style.outline = o; }", previous);
            } catch (PlaywrightException e) {
                log.debug("Could not restore element outline: {}", e.getMessage());
            }
        }
    }
}
