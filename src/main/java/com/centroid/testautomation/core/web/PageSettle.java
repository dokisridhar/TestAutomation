package com.centroid.testautomation.core.web;

import com.centroid.testautomation.core.RunStopSignal;
import com.centroid.testautomation.core.config.ConfigManager;

import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Frame;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.Request;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Waits until the page has finished changing: a full load, a refresh or an OAF partial refresh. Playwright only waits
 * for the element it acts on, so a read right after a click could otherwise see a half-drawn page.
 *
 * <p>Settled means that, for the whole quiet period, no page or background (XHR, fetch) request is pending, every
 * frame has loaded and the number of elements and length of text did not change.
 */
public final class PageSettle {

    private static final Logger LOG = LoggerFactory.getLogger(PageSettle.class);
    private static final Set<String> TRACKED = Set.of("document", "xhr", "fetch");
    /** A request open longer than this is a long poll or a download, not the page still being built. */
    private static final long IGNORE_AFTER_NANOS = Duration.ofSeconds(10).toNanos();
    private static final Map<Request, Long> PENDING = new ConcurrentHashMap<>();
    private static final String STATE = "() => document.readyState !== 'complete' ? null"
            + " : document.getElementsByTagName('*').length + ':' + (document.body ? document.body.innerText.length : 0)";

    private PageSettle() {
    }

    /** Starts counting the requests of every page of this browser context. */
    static void track(BrowserContext context) {
        context.onRequest(r -> {
            if (TRACKED.contains(r.resourceType())) {
                PENDING.put(r, System.nanoTime());
            }
        });
        context.onRequestFinished(PENDING::remove);
        context.onRequestFailed(PENDING::remove);
    }

    /** Waits for the page to settle. A page that never does is reported in the log, and the run goes on. */
    public static void await(Page page) {
        ConfigManager config = ConfigManager.getInstance();
        await(page, Duration.ofMillis(config.getInt("web.settle.quiet.millis", 500)),
                Duration.ofSeconds(config.getInt("web.settle.timeout.seconds", 30)));
    }

    static void await(Page page, Duration quiet, Duration limit) {
        long deadline = System.nanoTime() + limit.toNanos();
        long quietSince = System.nanoTime();
        String last = null;
        while (System.nanoTime() < deadline) {
            RunStopSignal.check();
            if (page.isClosed()) {
                return;
            }
            // Playwright's own wait, not Thread.sleep: request events are only delivered while Playwright is called.
            page.waitForTimeout(100);
            String now = state(page);
            long time = System.nanoTime();
            PENDING.values().removeIf(started -> time - started > IGNORE_AFTER_NANOS);
            if (now == null || !now.equals(last) || !PENDING.isEmpty()) {
                last = now;
                quietSince = time;
            } else if (time - quietSince >= quiet.toNanos()) {
                return;
            }
        }
        LOG.warn("The page was still changing after {} seconds; going on", limit.toSeconds());
    }

    /** What the frames show now, or null while any of them is loading. */
    private static String state(Page page) {
        StringBuilder s = new StringBuilder(page.url());
        try {
            for (Frame frame : page.frames()) {
                if (frame.isDetached()) {
                    continue;
                }
                Object one = frame.evaluate(STATE);
                if (one == null) {
                    return null;
                }
                s.append('|').append(one);
            }
        } catch (PlaywrightException e) {
            return null; // navigating: the old document is gone and the new one is not there yet
        }
        return s.toString();
    }
}
