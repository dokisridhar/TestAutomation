package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.web.DriverManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FeatureSetupTest {

    private static final String FEATURE = "@recorded @flow:base\nFeature: f\n  Scenario: s\n"
            + "    Given the user sets the value \"a\" to \"1\"\n    And the user sets the value \"b\" to \"2\"\n";

    @TempDir
    Path temp;

    @Test
    void cutsAfterTheAskedStepAndRefusesWhatItCannotRun() throws IOException {
        Files.writeString(temp.resolve("x.feature"), FEATURE);
        assertEquals(2, FeatureSetup.steps(FeatureSetup.content(temp, "x.feature")).size());
        assertEquals(1, FeatureSetup.steps(FeatureSetup.content(temp, "x.feature@1")).size());
        assertEquals("base", FeatureSetup.flow(FEATURE));
        assertThrows(IllegalArgumentException.class, () -> FeatureSetup.content(temp, "x.feature@3"));
        assertThrows(IllegalArgumentException.class, () -> FeatureSetup.content(temp, "missing.feature"));
        assertEquals(List.of("x.feature@1", "my_flow"), RecordingRequires.parse("x.feature@1, My Flow"));
    }

    @Test
    void generatedFeatureCopiesTheSetupStepsUnderTheirOwnFlow() throws IOException {
        Files.writeString(temp.resolve("x.feature"), FEATURE);
        String out = RecordingGenerator.setupSteps(temp, "x.feature@1", "mine");
        assertEquals("    Given the steps of flow \"base\" follow\n"
                + "    Given the user sets the value \"a\" to \"1\"\n"
                + "    And the steps of flow \"mine\" follow\n", out);
    }

    @Test
    void runsInThisProcessAndLeavesTheBrowserOpen() throws IOException {
        Files.writeString(temp.resolve("open.feature"), "@selftest\nFeature: f\n  Scenario: s\n"
                + "    Given the user sets the value \"a\" to \"1\"\n");
        System.setProperty("browser.headless", "true");
        try {
            DriverManager.getPage().setContent("<p>still here</p>");
            FeatureSetup.run(temp, "open.feature");
            assertTrue(DriverManager.hasActiveDriver());
            assertEquals("still here", DriverManager.getPage().locator("p").innerText());
        } finally {
            DriverManager.quitDriver();
            System.clearProperty("browser.headless");
        }
    }
}
