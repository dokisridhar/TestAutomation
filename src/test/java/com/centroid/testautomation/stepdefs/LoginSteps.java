package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.config.ConfigManager;

import static org.junit.jupiter.api.Assertions.assertTrue;


import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

/** Glue for ebs_login.feature. Steps only delegate to page objects - no locators, images or waits here. */
public class LoginSteps {

    private final TestContext context;

    public LoginSteps(TestContext context) {
        this.context = context;
    }

    @Given("^the user navigates to the (.+) login page$")
    public void theUserNavigatesToTheLoginPage(String application) {
        context.login().openLoginPage();
    }

    @When("the user logs in with valid credentials")
    public void theUserLogsInWithValidCredentials() {
        ConfigManager config = ConfigManager.getInstance();
        context.login().login(config.getRequired("app.username"), config.getRequired("app.password"));
    }

    @Then("^the (.+) Home Page should be displayed$")
    public void theHomePageShouldBeDisplayed(String application) {
        boolean displayed = context.login().isHomePageDisplayed();
        assertTrue(displayed, application + " Home Page was not displayed"
                + context.login().loginErrorMessage().map(m -> " - login error: " + m).orElse(""));
    }

    @When("the user selects the responsibility {string}")
    public void theUserSelectsTheResponsibility(String responsibility) {
        context.oaf().selectResponsibility(responsibility);
    }

    @When("launches the {string} form")
    public void launchesTheForm(String functionPath) {
        context.setLastJnlp(context.oaf().launchFunction(functionPath));
    }

    @Then("the Oracle Forms Navigator window should be active")
    public void theOracleFormsNavigatorWindowShouldBeActive() {
        context.awaitFormsWindow(ConfigManager.getInstance().getInt("forms.timeout.seconds", 45));
        assertTrue(context.formsNavigator().isNavigatorActive(), "Oracle Forms Navigator is not active");
    }
}
