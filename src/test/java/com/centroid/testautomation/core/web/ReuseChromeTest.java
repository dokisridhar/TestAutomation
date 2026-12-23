package com.centroid.testautomation.core.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.Waits;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReuseChromeTest {

    @TempDir
    Path temp;

    @Test
    void opensABrowserThatIsAttachedToAndNotOpenedTwice() throws Exception {
        String address;
        try (ServerSocket free = new ServerSocket(0)) {
            address = "localhost:" + free.getLocalPort();
        }
        System.setProperty("reuse.oaf.debugger.address", address);
        Process chrome = null;
        try {
            chrome = ReuseChrome.open(temp, "data:text/html,<p>reuse</p>", "--headless=new").orElseThrow();
            Waits.until("the debugging port", Duration.ofSeconds(30), Duration.ofMillis(250), () -> ReuseChrome.isOpen(address));
            assertEquals("-Dreuse.oaf.debugger.address=" + address, ReuseChrome.attachOption().orElseThrow());
            assertTrue(ReuseChrome.open(temp, "about:blank").isEmpty());
            assertEquals("reuse", DriverManager.getPage().locator("p").innerText());
        } finally {
            DriverManager.quitDriver(); // detaches only
            if (chrome != null) {
                chrome.destroy();
                chrome.waitFor();
            }
            System.clearProperty("reuse.oaf.debugger.address");
        }
    }
}
