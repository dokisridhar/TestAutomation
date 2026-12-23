package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.CapturedValues;
import com.centroid.testautomation.core.WaitTimeoutException;
import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.forms.FormsStatusBar;
import com.centroid.testautomation.core.forms.ItemGuard;
import com.centroid.testautomation.core.forms.StatusBarMessage;
import com.centroid.testautomation.core.web.DriverManager;
import com.centroid.testautomation.core.web.PageMessage;
import com.centroid.testautomation.core.web.PageSettle;

import java.time.Duration;
import java.util.Optional;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

/**
 * If / exit logic on captured values. A status bar or page message can be captured into variables, and a condition
 * on any variable then skips the rest of a loop item or stops the scenario.
 *
 * <p>Capturing {@code msg} also sets {@code msg.severity}, {@code msg.code} (and {@code msg.record} for Forms).
 * Severity is NONE, INFO, NO_DATA or ERROR for Forms; NONE, ERROR, WARNING, CONFIRMATION or INFORMATION for OAF.
 */
public class ConditionSteps {

    @When("the user captures the Forms status bar message as {string}")
    public void captureStatusBar(String name) {
        if (ItemGuard.skipping()) {
            return;
        }
        Optional<StatusBarMessage> m = FormsStatusBar.read();
        String severity = m.map(x -> x.severity().name()).orElse("NONE");
        CapturedValues.record(name, "Forms status bar", m.map(StatusBarMessage::describe).orElse(""), "STATUS_BAR", "");
        CapturedValues.record(name + ".severity", "Forms status bar", severity, "STATUS_BAR", "");
        CapturedValues.record(name + ".code", "Forms status bar", m.map(StatusBarMessage::code).orElse(""), "STATUS_BAR", "");
        CapturedValues.record(name + ".record", "Forms status bar", m.map(StatusBarMessage::record).orElse(""), "STATUS_BAR", "");
    }

    @When("the user captures the page message as {string}")
    public void capturePageMessage(String name) {
        if (ItemGuard.skipping()) {
            return;
        }
        Optional<PageMessage> m = PageMessage.read();
        CapturedValues.record(name, "page message", m.map(PageMessage::text).orElse(""), "PAGE_MESSAGE", "");
        CapturedValues.record(name + ".severity", "page message", m.map(PageMessage::severity).orElse("NONE"), "PAGE_MESSAGE", "");
        CapturedValues.record(name + ".code", "page message", m.map(PageMessage::code).orElse(""), "PAGE_MESSAGE", "");
    }

    /** Hides the values captured under this name in the report, the log and the GUI. Put it before the capture. */
    @When("the user marks {string} as secret")
    public void markSecret(String name) {
        CapturedValues.markSecret(name);
    }

    /** Stops the scenario here when the page shows an Error box or an APP-/ORA- message (the web twin of the status bar check). */
    @Then("the page should show no error")
    public void pageShowsNoError() {
        if (ItemGuard.skipping()) {
            return;
        }
        Optional<PageMessage> m = PageMessage.read();
        if (m.isPresent() && "ERROR".equals(m.get().severity())) {
            throw new AssertionError("The page shows an error, so the steps after this one were not run: "
                    + (m.get().code().isEmpty() ? "" : m.get().code() + " ") + m.get().text());
        }
    }

    @Then("the page should show {string}")
    public void pageShows(String expected) {
        if (ItemGuard.skipping()) {
            return;
        }
        String want = CapturedValues.resolve(expected);
        // Polls: a click returns before a slow JSP page has drawn, so one look right after it can see a blank page.
        Duration limit = Duration.ofSeconds(ConfigManager.getInstance().getInt("web.timeout.seconds", 15) * 2L);
        PageSettle.await(DriverManager.getPage());
        try {
            Waits.until("the page to show '" + want + "'", limit, Duration.ofMillis(500), () -> {
                Object text = DriverManager.getPage().evaluate("() => document.body ? document.body.innerText : ''");
                return text != null && text.toString().toLowerCase().contains(want.toLowerCase());
            });
        } catch (WaitTimeoutException e) {
            throw new AssertionError("The page should show '" + want + "' but it does not (waited "
                    + limit.toSeconds() + " seconds)");
        }
    }

    /**
     * {@code the user skips the rest of the item if "{x.severity}" equals "ERROR"} or
     * {@code the user stops the scenario if "{po}" is empty}. A variable that was never captured counts as empty.
     */
    @When("^the user (skips the rest of the item|skips the rest|stops the scenario|stops) if \"([^\"]*)\" (is empty|is not empty|equals|does not equal|contains|does not contain)(?: \"([^\"]*)\")?$")
    public void condition(String action, String subject, String op, String operand) {
        if (ItemGuard.skipping()) {
            return;
        }
        String left = CapturedValues.tryResolve(subject).orElse("");
        String right = operand == null ? "" : CapturedValues.tryResolve(operand).orElse("");
        boolean hit = switch (op) {
            case "is empty" -> left.isBlank();
            case "is not empty" -> !left.isBlank();
            case "equals" -> left.equalsIgnoreCase(right);
            case "does not equal" -> !left.equalsIgnoreCase(right);
            case "contains" -> left.toLowerCase().contains(right.toLowerCase());
            default -> !left.toLowerCase().contains(right.toLowerCase());
        };
        if (!hit) {
            return;
        }
        String why = "'" + subject + "' (" + left + ") " + op + (operand == null ? "" : " '" + operand + "'");
        if (action.startsWith("stops")) {
            throw new org.opentest4j.TestAbortedException("Scenario stopped: " + why);
        }
        if (!ItemGuard.active()) {
            throw new IllegalStateException("'skips the rest of the item' must be inside an item: put 'the user begins item ...' before it and 'the user finishes the item' after.");
        }
        ItemGuard.skipNotPresent("condition met: " + why);
    }
}
