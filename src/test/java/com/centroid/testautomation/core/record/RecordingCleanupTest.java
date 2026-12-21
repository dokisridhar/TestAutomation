package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

public class RecordingCleanupTest {

    @TempDir Path tmp;

    private static final String FEATURES = "src/test/resources/features/";
    private static final String WEB = "src/main/java/com/centroid/testautomation/pages/web/";
    private static final String FORMS = "src/main/java/com/centroid/testautomation/pages/forms/";
    private static final String STEPS = "src/test/java/com/centroid/testautomation/stepdefs/";

    private Path write(String rel, String text) throws IOException {
        Path p = tmp.toFile().toPath().resolve(rel);
        Files.createDirectories(p.getParent());
        return Files.writeString(p, text);
    }

    private Path trash() {
        return tmp.toFile().toPath().resolve(".ta-profile/trash/x");
    }

    private void generated() throws IOException {
        write(FEATURES + "recorded_flow_one.feature", "@recorded @wip @EBS\nFeature: flow_one\n\n  Scenario: flow_one\n    Given a step in the flow_one flow\n");
        write(WEB + "FlowOneWebPage.java", "/** DRAFT generated from the 'flow_one' recording. */\nclass FlowOneWebPage {}\n");
        write(FORMS + "FlowOneFormsPage.java", "/** DRAFT generated from the 'flow_one' recording. */\nclass FlowOneFormsPage {}\n");
        write(STEPS + "FlowOneSteps.java", "/** DRAFT glue generated from the 'flow_one' recording. */\nclass FlowOneSteps { FlowOneWebPage w; FlowOneFormsPage f; }\n");
    }

    @Test
    public void removesEverythingPromotedFromTheRecordingAndKeepsACopy() throws IOException {
        generated();
        var r = RecordingCleanup.removePromoted(tmp.toFile().toPath(), "flow_one", trash());
        assertEquals4(r.removed().size());
        assertFalse(Files.exists(tmp.toFile().toPath().resolve(FEATURES + "recorded_flow_one.feature")));
        assertFalse(Files.exists(tmp.toFile().toPath().resolve(STEPS + "FlowOneSteps.java")));
        assertTrue(Files.exists(trash().resolve("promoted/" + STEPS + "FlowOneSteps.java")));
        assertTrue(r.kept().isEmpty());
    }

    private static void assertEquals4(int n) {
        org.junit.jupiter.api.Assertions.assertEquals(4, n);
    }

    @Test
    public void sharedFeatureKeepsItsOtherScenarios() throws IOException {
        generated();
        Files.delete(tmp.toFile().toPath().resolve(FEATURES + "recorded_flow_one.feature"));
        Path shared = write(FEATURES + "shared.feature", "@Smoke\nFeature: shared\n\n  Scenario: hand written\n    Given something\n\n"
                + "  @recorded @wip\n  Scenario: flow_one\n    Given a step in the flow_one flow\n");
        RecordingCleanup.removePromoted(tmp.toFile().toPath(), "flow_one", trash());
        String text = Files.readString(shared);
        assertTrue(text.contains("Scenario: hand written"));
        assertFalse(text.contains("flow_one"));
        assertFalse(Files.exists(tmp.toFile().toPath().resolve(STEPS + "FlowOneSteps.java")));
    }

    @Test
    public void classesStillUsedElsewhereAndHandWrittenFilesStay() throws IOException {
        generated();
        write("src/main/java/com/centroid/testautomation/pages/other/Other.java", "class Other { FlowOneWebPage w; }\n");
        write(FORMS + "FlowOneFormsPage.java", "class FlowOneFormsPage {} // hand written, no marker\n");
        var r = RecordingCleanup.removePromoted(tmp.toFile().toPath(), "flow_one", trash());
        assertTrue(Files.exists(tmp.toFile().toPath().resolve(WEB + "FlowOneWebPage.java")));
        assertTrue(Files.exists(tmp.toFile().toPath().resolve(FORMS + "FlowOneFormsPage.java")));
        assertTrue(r.kept().stream().anyMatch(k -> k.contains("FlowOneWebPage") && k.contains("Other.java")));
    }

    @Test
    public void stepsStayWhileAnotherFeatureStillUsesTheFlow() throws IOException {
        generated();
        write(FEATURES + "other.feature", "Feature: other\n  Scenario: o\n    Given a step in the flow_one flow\n");
        RecordingCleanup.removePromoted(tmp.toFile().toPath(), "flow_one", trash());
        assertTrue(Files.exists(tmp.toFile().toPath().resolve(STEPS + "FlowOneSteps.java")));
        assertTrue(Files.exists(tmp.toFile().toPath().resolve(WEB + "FlowOneWebPage.java")));
    }

    @Test
    public void legacyStepsStayWhileAnotherFeatureStillTagsTheFlow() throws IOException {
        generated();
        write(FEATURES + "other.feature", "@flow:flow_one\nFeature: other\n  Scenario: o\n    Given a step\n");
        RecordingCleanup.removePromoted(tmp.toFile().toPath(), "flow_one", trash());
        assertTrue(Files.exists(tmp.toFile().toPath().resolve(STEPS + "FlowOneSteps.java")));
    }
}
