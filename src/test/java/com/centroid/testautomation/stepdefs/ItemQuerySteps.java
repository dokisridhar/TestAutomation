package com.centroid.testautomation.stepdefs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.ScenarioContext;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.data.ItemQueryData;
import com.centroid.testautomation.core.data.ItemQueryRun;
import com.centroid.testautomation.core.forms.ItemQueryOutcome;
import com.centroid.testautomation.pages.forms.ebs.MasterItemsPage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

/** Data-driven item lookup in Master Items. Steps only delegate to {@link MasterItemsPage}. */
public class ItemQuerySteps {

    private MasterItemsPage page;
    private String item;
    private ItemQueryRun run;

    private MasterItemsPage page() {
        if (page == null) {
            page = new MasterItemsPage();
        }
        return page;
    }

    @When("the user opens organization {string} in Master Items")
    public void openOrganization(String organization) {
        page().selectOrganization(organization);
    }

    @When("the user queries item {string} in Master Items")
    public void queryItem(String item) {
        this.item = item;
        page().queryItem(item);
    }

    @Then("Master Items should report the item as {string}")
    public void itemOutcome(String expected) {
        ItemQueryOutcome want = ItemQueryOutcome.expected(expected);
        ItemQueryOutcome actual = page().readOutcome(item);
        try {
            assertEquals(want, actual, "Item '" + item + "': expected " + want + " but Forms showed " + actual
                    + " (see the 'Query result' screenshot)");
        } finally {
            page().resetAfterQuery();
        }
    }

    @When("the user queries every item of organization {string} listed in {string} in Master Items")
    public void queryItemsFromFile(String organization, String file) {
        try {
            Path data = ItemQueryData.resolve(Path.of(ConfigManager.getInstance().get("testdata.dir", "src/test/resources/testdata")), file);
            run = page().queryAll(ItemQueryData.forOrganization(ItemQueryData.load(data), organization));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ScenarioContext.sink().ifPresent(sink ->
                sink.attach(run.summary().getBytes(StandardCharsets.UTF_8), "text/plain", "Item query summary (" + file + ")"));
    }

    @Then("every listed item should have the expected result")
    public void everyItemAsExpected() {
        assertTrue(run.failures().isEmpty(), "Some items did not give the expected result:\n" + run.summary());
    }
}
