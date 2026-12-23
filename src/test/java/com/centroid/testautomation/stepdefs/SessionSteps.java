package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.config.ConfigManager;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

/**
 * Reusable session building blocks shared by every business feature.
 *
 * <ul>
 *   <li>Stage 1 (open): {@code Given the user is signed in to EBS ... and has opened ...} - login, responsibility, function.</li>
 *   <li>Stage 2 (work): written per feature in its own step class.</li>
 *   <li>Stage 3 (close): {@code Then the user ends the EBS session} - close Forms if open, then log out of OAF.</li>
 * </ul>
 *
 * Steps only delegate to page objects; the Forms-vs-OAF decision comes from the step wording, not from guessing.
 */
public class SessionSteps {

    private final TestContext context;

    public SessionSteps(TestContext context) {
        this.context = context;
    }

    // ---- Stage 1: open ---------------------------------------------------------------------------------------

    @Given("the user is signed in to EBS with responsibility {string} and has opened the Forms function {string}")
    public void signedInAndOpenedFormsFunction(String responsibility, String functionPath) {
        signIn(responsibility);
        context.setLastJnlp(context.oaf().launchFunction(functionPath));
        context.markFormsOpened();
        context.awaitFormsWindow(ConfigManager.getInstance().getInt("forms.timeout.seconds", 45));
        assertTrue(context.formsNavigator().isNavigatorActive(), "Oracle Forms window is not active after opening '" + functionPath + "'");
    }

    @Given("the user is signed in to EBS with responsibility {string} and has opened the OAF function {string}")
    public void signedInAndOpenedOafFunction(String responsibility, String functionPath) {
        signIn(responsibility);
        context.oaf().openOafFunction(functionPath);
    }

    private void signIn(String responsibility) {
        ConfigManager config = ConfigManager.getInstance();
        context.oaf().openLoginPage();
        context.oaf().login(config.getRequired("app.username"), config.getRequired("app.password"));
        assertTrue(context.oaf().isHomePageDisplayed(), "Oracle EBS Home Page was not displayed"
                + context.oaf().loginErrorMessage().map(m -> " - login error: " + m).orElse(""));
        context.oaf().selectResponsibility(responsibility);
    }

    // ---- Stage 3: close --------------------------------------------------------------------------------------

    @Then("the user ends the EBS session")
    public void theUserEndsTheEbsSession() {
        if (context.formsWereOpened()) {
            var navigator = context.formsNavigator();
            // the applet may have been opened by another page object: find its window before closing it
            navigator.waitForFormsLaunch(com.centroid.testautomation.core.config.ConfigManager.getInstance()
                    .getInt("forms.timeout.seconds", 45));
            navigator.exitApplication();
        }
        context.oaf().logout();
        assertTrue(context.oaf().isLoggedOut(), "OAF session was not ended (login page not shown)");
    }
}
