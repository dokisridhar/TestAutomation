package com.centroid.testautomation.core.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.record.RecordedEvent;
import com.centroid.testautomation.pages.web.CreatePrAndAutocreatePoWebPage;
import com.centroid.testautomation.pages.web.RecordedWebFlow;
import com.centroid.testautomation.pages.web.ViewItemDetailsWebPage;
import com.centroid.testautomation.pages.web.ViewItemTransactionsWebPage;
import com.centroid.testautomation.pages.web.ebs.CreatePurchaseRequisitionWebPage;
import com.centroid.testautomation.pages.web.ebs.OafLoginPage;

import com.microsoft.playwright.Page;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Drives a real (headless) Chrome through the Playwright web tier against local HTML: the recorded page objects'
 * locators, the OAF recorder script, the download hand-off and the error path.
 */
class PlaywrightWebTierTest {

    private static final String HOME = """
            <html><head><title>Oracle Applications Home Page</title></head><body>
            <ul>
              <li><a href="#" onclick="document.title='clicked:Purchasing';return false">Purchasing, Vision Operations (USA)</a></li>
              <li><a href="#" onclick="document.title='clicked:Items';return false">Items</a></li>
              <li><a href="#" onclick="document.title='clicked:Master Items';return false">Master Items</a></li>
              <li><a href="#" onclick="document.title='clicked:Inventory';return false">Inventory, Vision Operations (USA)</a></li>
              <li><a href="#" onclick="document.title='clicked:Transactions';return false">Transactions</a></li>
              <li><a href="#" onclick="document.title='clicked:Material Transactions';return false">Material Transactions</a></li>
              <li><a href="#" onclick="document.title='clicked:Requisitions';return false">Requisitions</a></li>
              <li><a id="dl" href="data:application/x-java-jnlp-file;base64,PGpubHAgc3BlYz0iMS4wKyI+PC9qbmxwPg==" download="launch.jnlp">Launch</a></li>
            </ul>
            <label for="u">User Name</label><input id="u" name="usernameField" type="text">
            <label for="p">Password</label><input id="p" name="passwordField" type="password">
            <select id="s" aria-label="Pick"><option>One</option><option>Two</option></select>
            </body></html>
            """;

    @TempDir
    static Path temp;

    private static Path home;

    @BeforeAll
    static void startBrowser() throws Exception {
        System.setProperty("browser.headless", "true");
        System.setProperty("downloads.dir", temp.resolve("downloads").toString());
        System.setProperty("browser.profile.dir", temp.resolve("profile").toString());
        System.setProperty("audit.before.click", "false");
        System.setProperty("web.timeout.seconds", "3");
        System.setProperty("reuse.oaf.debugger.address", "");
        home = temp.resolve("home.html");
        Files.writeString(home, HOME, StandardCharsets.UTF_8);
    }

    @AfterAll
    static void stopBrowser() {
        DriverManager.quitDriver();
        for (String key : List.of("browser.headless", "downloads.dir", "browser.profile.dir", "audit.before.click",
                "reuse.oaf.debugger.address", "web.timeout.seconds")) {
            System.clearProperty(key);
        }
    }

    private static Page open() {
        Page page = DriverManager.getPage();
        page.navigate(home.toUri().toString());
        return page;
    }

    @Test
    void recordedPagesFindAndClickTheirRecordedLinks() {
        Page page = open();
        check(page, new ViewItemDetailsWebPage(), "Purchasing, Vision Operations (USA)", "clicked:Purchasing");
        check(page, new ViewItemDetailsWebPage(), "Items", "clicked:Items");
        check(page, new ViewItemDetailsWebPage(), "Master Items", "clicked:Master Items");
        check(page, new ViewItemTransactionsWebPage(), "Inventory, Vision Operations (USA)", "clicked:Inventory");
        check(page, new ViewItemTransactionsWebPage(), "Transactions", "clicked:Transactions");
        check(page, new ViewItemTransactionsWebPage(), "Material Transactions", "clicked:Material Transactions");
        check(page, new CreatePurchaseRequisitionWebPage(), "Requisitions", "clicked:Requisitions");
    }

    private static void check(Page page, RecordedWebFlow flow, String label, String expectedTitle) {
        flow.select(label);
        assertEquals(expectedTitle, page.title());
    }

    @Test
    void missingResponsibilityStopsWithTheNoValidResponsibilityMessage() {
        Page page = DriverManager.getPage();
        page.setContent("<html><body><a href='#'>Something else</a></body></html>");
        RecordedTargetNotFoundException e = assertThrows(RecordedTargetNotFoundException.class,
                () -> new ViewItemDetailsWebPage().select("Purchasing, Vision Operations (USA)"));
        assertTrue(e.getMessage().contains("No valid responsibility or link 'Purchasing, Vision Operations (USA)'"), e.getMessage());
        assertTrue(e.getMessage().contains("Something else"), e.getMessage());
    }


    private static final String TREE = """
            <html><body><div id="box" style="height:120px;overflow-y:auto;width:300px">
            <div style="padding-left:10px"><a href="#" onclick="document.title='clicked:Purchasing';return false">Purchasing, Vision Operations (USA)</a></div>
            <div id="kids" style="display:none">
              <div style="padding-left:40px"><a href="#" onclick="document.title='clicked:Catalog';return false">Supplier Item Catalog</a></div>
              <div style="padding-left:44px"><a href="#" onclick="document.title='clicked:FolderReq';return false">Requisitions</a></div>
              <div id="sub" style="display:none">
                <div style="padding-left:70px"><a href="#" onclick="document.title='clicked:FunctionReq';return false">Requisitions</a></div>
                <div style="padding-left:70px"><a href="#" onclick="document.title='clicked:Summary';return false">Requisition Summary</a></div>
              </div>
            </div>
            <div style="padding-left:10px"><a href="#">Receivables</a></div>
            <div style="height:400px"></div>
            </div>
            <script>document.querySelector('a').addEventListener('click', function () {
              var k = document.getElementById('kids'); k.style.display = k.style.display === 'none' ? 'block' : 'none'; });
            document.querySelectorAll('#kids > div a')[1].addEventListener('click', function () {
              var k = document.getElementById('sub'); k.style.display = 'block'; });</script>
            </body></html>
            """;

    @Test
    void menuTreePathsTellEqualNamesApartAndDoNotCollapseAnOpenFolder() {
        Page page = DriverManager.getPage();
        page.setContent(TREE);
        String sep = TreePath.SEP;
        String purchasing = "Purchasing, Vision Operations (USA)";
        RecordedWebFlow flow = new CreatePrAndAutocreatePoWebPage();
        // recorder side: the function link is named by both folders above it
        page.evaluate(TreePath.DEFS);
        flow.select(purchasing);                       // opens the tree
        assertTrue(page.locator("#kids").isVisible());
        flow.select(purchasing + sep + "Requisitions");
        assertEquals("clicked:FolderReq", page.title());
        Object chain = page.evaluate("() => window.__ebsTree.chain(document.querySelectorAll('#sub a')[0]).join('|')");
        assertEquals(purchasing + "|Requisitions", chain);
        flow.select(purchasing + sep + "Requisitions"); // open now: left alone, not collapsed or re-clicked
        assertEquals("clicked:FolderReq", page.title());

        flow.select(purchasing + sep + "Requisitions" + sep + "Requisitions");
        assertEquals("clicked:FunctionReq", page.title());
    }

    @Test
    void oafMenuPathLocatorFindsTheNestedLink() {
        Page page = open();
        assertEquals(1, page.locator(OafLoginPage.menuPath(List.of("Purchasing, Vision Operations (USA)", "Items"))).count());
    }

    @Test
    void recorderCapturesClicksAndMasksPasswords() {
        Page page = open();
        OafRecorder recorder = new OafRecorder(DriverManager::getPage);
        assertTrue(recorder.poll().isEmpty());
        page.locator("#u").fill("alice");
        page.locator("#p").fill("hunter2");
        page.locator("#p").blur();
        page.locator("text=Items").first().click();
        List<RecordedEvent> events = recorder.poll();
        assertFalse(events.isEmpty(), "the recorder script captured nothing");
        assertTrue(events.stream().anyMatch(ev -> "CLICK".equals(ev.type())), events.toString());
        String all = events.toString();
        assertFalse(all.contains("hunter2"), "a password reached Java: " + all);
        assertFalse(recorder.stopRequested());
        page.keyboard().press("Control+Shift+S");
        recorder.poll();
        assertTrue(recorder.stopRequested());
    }

    @Test
    void downloadedJnlpLandsInTheDownloadsFolder() {
        Page page = open();
        Instant since = Instant.now();
        DriverManager.purgeJnlpDownloads();
        page.locator("#dl").click();
        Path jnlp = DriverManager.waitForJnlpDownload(since, Duration.ofSeconds(20));
        assertTrue(jnlp.getFileName().toString().endsWith(".jnlp"));
        assertTrue(jnlp.toFile().length() > 0);
    }
}
