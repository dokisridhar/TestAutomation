package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.config.ConfigManager;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;


import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

/** Glue for po_item_search.feature. Steps only delegate to page objects. */
public class PoSteps {

    private final TestContext context;

    public PoSteps(TestContext context) {
        this.context = context;
    }

    @When("selects organization {string}")
    public void selectsOrganization(String orgCode) {
        context.formsNavigator().waitForFormsLaunch(ConfigManager.getInstance().getInt("forms.timeout.seconds", 45));
        context.poItemSearch().selectOrganization(orgCode);
    }

    @When("changes organization to {string}")
    public void changesOrganizationTo(String orgCode) {
        context.poItemSearch().changeOrganization(orgCode);
    }

    @Then("the Item Search results should include {string}")
    public void theItemSearchResultsShouldInclude(String expectedItemsCsv) {
        List<String> expectedItems = Arrays.stream(expectedItemsCsv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        List<String> missing = context.poItemSearch().findMissingItems(expectedItems);
        List<String> found = expectedItems.stream().filter(i -> !missing.contains(i)).toList();
        assertTrue(missing.isEmpty(), "Item Search results are missing " + missing.size() + " of " + expectedItems.size()
                + " expected item(s). NOT FOUND: " + missing + " | FOUND: " + found
                + "\nOCR text read from the results:\n" + context.poItemSearch().lastResultsText());
    }
}
