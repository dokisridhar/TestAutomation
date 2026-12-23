package com.centroid.testautomation.core.web;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PageSettleTest {

    @Test
    void waitsForAPartialRefreshToFinish() {
        try (Playwright playwright = Playwright.create()) {
            Browser browser;
            try {
                browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setChannel("chrome"));
            } catch (PlaywrightException e) {
                Assumptions.abort("Chrome is not available: " + e.getMessage());
                return;
            }
            Page page = browser.newPage();
            // content that arrives in pieces for about a second, as a slow region does
            page.setContent("<div id='r'></div><script>var n = 0; var t = setInterval(function () {"
                    + " document.getElementById('r').innerHTML += '<p>row</p>'; if (++n === 5) clearInterval(t); }, 200);</script>");
            PageSettle.await(page, Duration.ofMillis(500), Duration.ofSeconds(10));
            assertEquals(5, page.locator("p").count());
            browser.close();
        }
    }
}
