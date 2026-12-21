package com.centroid.testautomation.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FlowResultTest {

    private static final String JSON = """
            [{"uri":"classpath:features/demo.feature","elements":[
              {"type":"background","line":3,"steps":[{"result":{"status":"passed"}}]},
              {"type":"scenario","line":6,"steps":[
                {"result":{"status":"passed"}},
                {"result":{"status":"passed"},"embeddings":[{"mime_type":"application/x-ebs-step","data":"{\\"flag\\":\\"warning\\"}"}]},
                {"result":{"status":"skipped"},"embeddings":[{"mime_type":"application/x-ebs-step","data":"{\\"skipped\\":true}"}]},
                {"result":{"status":"failed"}}]}]}]
            """;

    @Test
    void mapsEachStepToItsStatusBackgroundFirst(@TempDir Path dir) throws Exception {
        Path json = dir.resolve("merged.json");
        Files.writeString(json, JSON);
        Map<String, Object> r = FlowResult.forScenario(json, "demo.feature", 6);
        assertTrue((Boolean) r.get("found"));
        assertEquals(List.of("passed", "passed", "warning", "notrun", "failed"), r.get("steps"));
    }

    @Test
    void reportsNotFoundForAnotherScenarioOrMissingFile(@TempDir Path dir) throws Exception {
        Path json = dir.resolve("merged.json");
        Files.writeString(json, JSON);
        assertFalse((Boolean) FlowResult.forScenario(json, "demo.feature", 99).get("found"));
        assertFalse((Boolean) FlowResult.forScenario(dir.resolve("none.json"), "demo.feature", 6).get("found"));
    }
}
