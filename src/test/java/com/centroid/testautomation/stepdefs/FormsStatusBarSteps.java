package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.forms.FormsStatusBar;
import com.centroid.testautomation.core.forms.ItemGuard;
import com.centroid.testautomation.core.forms.FormsStatusWarnings;
import com.centroid.testautomation.core.forms.StatusBarMessage;

import java.util.Optional;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

/**
 * Generic Forms status bar steps for any flow. The status bar is also checked automatically after every Forms step
 * (see Hooks), as a warning only; these steps are for a deliberate check at a specific point.
 */
public class FormsStatusBarSteps {

    /** Warning only: reports whatever the status bar shows and carries on. */
    @Then("the Forms status bar is checked")
    public void checked() {
        FormsStatusWarnings.check("the Forms status bar is checked");
    }

    /**
     * Stops the scenario here when the status bar shows an error (FRM-, APP-, ORA-) or "no records". Unlike the automatic
     * check, which reports and carries on, this fails the step, so the steps after it do not run. Use it right after a
     * value that must be accepted, e.g. an item entered in a list of values.
     */
    @Then("the Forms status bar should show no error")
    public void shouldShowNoError() {
        if (ItemGuard.skipping()) {
            return;
        }
        Optional<StatusBarMessage> now = FormsStatusBar.read();
        if (now.isEmpty()) {
            return;
        }
        StatusBarMessage message = now.get();
        if (message.severity(FormsStatusWarnings.infoCodes()) != StatusBarMessage.Severity.INFO) {
            throw new AssertionError("The Forms status bar shows a problem, so the steps after this one were not run: "
                    + message.describe());
        }
    }

    /** Asserts a message is showing; use it when the message is the expected result (e.g. "FRM-40350"). */
    @Then("the Forms status bar should show {string}")
    public void shouldShow(String expectedText) {
        if (ItemGuard.skipping()) {
            return;
        }
        String expected = com.centroid.testautomation.core.CapturedValues.resolve(expectedText);
        Optional<StatusBarMessage> now = FormsStatusBar.read();
        String seen = now.map(StatusBarMessage::describe).orElse("(nothing readable)");
        if (!seen.toLowerCase().contains(expected.toLowerCase())) {
            throw new AssertionError("Forms status bar should show '" + expected + "' but shows: " + seen);
        }
    }

    // ---- conditional loop: begin ... checkpoint ... finish (written by Revise > Parameterize) ----

    @When("the user begins item {string}")
    public void beginItem(String item) {
        var resolved = com.centroid.testautomation.core.CapturedValues.tryResolve(item);
        ItemGuard.begin(resolved.orElse(item));
        if (resolved.isEmpty() || resolved.get().isBlank()) {
            ItemGuard.skipNotPresent("no captured value for " + item);
        }
    }

    /** No data or an error in the status bar skips the rest of this item (every Forms action becomes a no-op). */
    @When("the user skips the rest of the item if the Forms status bar reports no data or an error")
    public void checkpoint() {
        ItemGuard.checkpoint();
    }

    @When("the user finishes the item")
    public void finishItem() {
        ItemGuard.finish();
    }
}
