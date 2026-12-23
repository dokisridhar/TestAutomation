package com.centroid.testautomation.core.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.Test;

class ReadBesideTest {

    private static final String HTML = """
            <table>
              <tr><td align="right">Item Instance:</td><td><b>37406</b></td></tr>
              <tr><td align="right"><div>Item</div></td><td>: AS54888</td></tr>
              <tr><td><label>Item&nbsp;Description</label>: </td><td><font>Sentinel Standard Desktop</font></td></tr>
              <tr><td>*Quantity</td><td><input value="1"></td></tr>
              <tr><td>Revision</td><td style="width:500px"></td><td>New Version Label</td></tr>
            </table>
            """;

    @Test
    void readsTheValueShownBesideALabel() {
        try (Playwright playwright = Playwright.create();
                Browser browser = playwright.chromium()
                        .launch(new BrowserType.LaunchOptions().setChannel("chrome").setHeadless(true))) {
            Page page = browser.newPage();
            page.setContent(HTML);
            assertEquals("37406", BaseWebPage.readBeside(page, "Item Instance"));
            assertEquals("Sentinel Standard Desktop", BaseWebPage.readBeside(page, "Item Description"));
            assertEquals("1", BaseWebPage.readBeside(page, "Quantity"));
            assertNull(BaseWebPage.readBeside(page, "Revision"));
        }
    }
}
