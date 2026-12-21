package com.centroid.testautomation.core.report;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FailureExplainerTest {

    @Test
    void responsibilityLinkTimeoutSaysWhatIsMissing() {
        String text = "org.openqa.selenium.TimeoutException: Expected condition failed: waiting for element found by "
                + "By.linkText: Inventory, Vision Operations (USA) to be clickable, but the element was not found: "
                + "org.openqa.selenium.NoSuchElementException\n(tried for 15 seconds with 500 milliseconds interval)";
        String s = FailureExplainer.explainText(text);
        assertTrue(s.startsWith("Missing on the page: link 'Inventory, Vision Operations (USA)'"), s);
        assertTrue(s.contains("15s") && s.contains("responsibility"), s);
    }

    @Test
    void playwrightLocatorTimeoutSaysWhatIsMissing() {
        String text = "com.microsoft.playwright.TimeoutError: Timeout 15000ms exceeded.\nCall log:\n"
                + "  - waiting for locator(\"xpath=//a[normalize-space(.)='Inventory, Vision Operations (USA)']\").first() to be visible\n";
        String s = FailureExplainer.explainText(text);
        assertTrue(s.startsWith("Missing on the page: link 'Inventory, Vision Operations (USA)'"), s);
        assertTrue(s.contains("15s") && s.contains("responsibility"), s);
    }

    @Test
    void noValidResponsibilityExceptionIsLedWithMissing() {
        String s = FailureExplainer.explainText("com.centroid.testautomation.core.web.RecordedTargetNotFoundException: "
                + "No valid responsibility or link 'X' for the logged-in user: it is not on the page. More.");
        assertTrue(s.startsWith("Missing on the page: No valid responsibility"), s);
    }

    @Test
    void formsAndAnchorFailuresAreNamed() {
        assertTrue(FailureExplainer.explainText("com.x.FormsElementNotFoundException: anchor po_save").startsWith("Missing in Oracle Forms"));
        assertTrue(FailureExplainer.explainText("com.x.MissingVisualAnchorException: po_save.png").startsWith("Missing anchor image"));
        assertTrue(FailureExplainer.explainText("com.x.FormsApplicationErrorException: FRM-40735").startsWith("Oracle Forms reported an error"));
    }

    @Test
    void stopAssertionAndUnknownAreHandled() {
        assertTrue(FailureExplainer.explainText("com.centroid.testautomation.core.RunStopSignal$StoppedByUserException: x").startsWith("Stopped by the user"));
        assertTrue(FailureExplainer.explain(new AssertionError("expected 1 but was 2")).startsWith("Check failed"));
        assertTrue(FailureExplainer.explain(new IllegalStateException("boom")).startsWith("IllegalStateException: boom"));
        assertTrue(FailureExplainer.explainText("").isEmpty());
    }
}
