package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.web.DriverManager;

import com.microsoft.playwright.Page;

import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

/** The selectors the recording generator writes into page objects must resolve in a real browser. */
class GeneratedLocatorsBrowserTest {

    @TempDir
    static Path temp;

    @BeforeAll
    static void props() {
        System.setProperty("browser.headless", "true");
        System.setProperty("browser.profile.dir", temp.resolve("profile").toString());
        System.setProperty("downloads.dir", temp.resolve("downloads").toString());
        System.setProperty("audit.before.click", "false");
    }

    @AfterAll
    static void stop() {
        DriverManager.quitDriver();
        System.clearProperty("browser.headless");
        System.clearProperty("browser.profile.dir");
        System.clearProperty("downloads.dir");
        System.clearProperty("audit.before.click");
    }

    @Test
    void generatedClickAndFieldSelectorsFindTheirElements() {
        Page page = DriverManager.getPage();
        page.setContent("<a id='N27:Go' name='go' href='#'>Go, Now (USA)</a>"
                + "<label for='u'>User Name</label><input id='u' name='usernameField'>"
                + "<select id='s' name='s'><option>One</option></select>");

        Action click = new Action(Action.Type.SELECT, "OAF", "P", "Go, Now (USA)", "", "id:N27:Go;name:go;link:Go, Now (USA);text:Go, Now (USA)", false);
        Action field = new Action(Action.Type.ENTER, "OAF", "P", "User Name", "", "id:u;name:usernameField", false);
        Action select = new Action(Action.Type.CHOOSE, "OAF", "P", "Pick", "", "id:s;name:s", false);

        assertAllResolve(page, RecordingGenerator.clickLocators(click), 3);
        assertAllResolve(page, RecordingGenerator.fieldLocators(field), 3);
        assertAllResolve(page, RecordingGenerator.fieldLocators(select), 2);
        assertEquals("Go, Now (USA)", page.locator(unquote(RecordingGenerator.clickLocators(click).get(0))).innerText());
    }

    /** Selectors come out as Java string literals, so the quotes are removed before handing them to Playwright. */
    private static void assertAllResolve(Page page, List<String> literals, int expectedCount) {
        long found = literals.stream().map(GeneratedLocatorsBrowserTest::unquote)
                .filter(sel -> page.locator(sel).count() == 1).count();
        assertTrue(found >= expectedCount, literals.toString());
    }

    private static String unquote(String literal) {
        return literal.substring(1, literal.length() - 1).replace("\\\"", "\"");
    }
}
