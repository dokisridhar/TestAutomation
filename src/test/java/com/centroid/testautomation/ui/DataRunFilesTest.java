package com.centroid.testautomation.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataRunFilesTest {

    private static final String FEATURE = "data_run_pr.feature";

    @Test
    @SuppressWarnings("unchecked")
    void suggestsColumnsThenWritesTheMultiLineFeatureAndRemembersTheMapping(@TempDir Path root) throws IOException {
        Path features = Files.createDirectories(root.resolve("src/test/resources/features"));
        Files.copy(Path.of("src/test/resources/testdata/fixtures/data_run_pr.feature"), features.resolve(FEATURE));
        int line = Files.readAllLines(features.resolve(FEATURE)).indexOf("  Scenario: create_new_pr_and_po_flow") + 1;
        DataRunFiles files = new DataRunFiles(root);

        Map<String, Object> seen = files.inspect(FEATURE, line, "lines.csv",
                "Item,Qty,Supplier,Supplier Site\nA,1,S,T\nB,2,S,T\n".getBytes(StandardCharsets.UTF_8));
        Map<String, String> mapping = (Map<String, String>) seen.get("mapping");
        assertEquals(List.of("Item", "Qty", "Supplier", "Supplier Site"), List.copyOf(mapping.values()).stream().sorted().toList());
        assertEquals("Supplier Site", mapping.get("Site | Requisitions - [New]"));

        String target = files.prepare(FEATURE, line, (String) seen.get("upload"), mapping, 0, 0, "",
                com.centroid.testautomation.core.data.DataRun.Navigation.RECORDED, Map.of());
        assertTrue(Files.readString(root.resolve(target)).contains("enters \"B\" in the \"Item\""));
        assertTrue(Files.isRegularFile(root.resolve("src/test/resources/testdata/mappings")
                .resolve(FEATURE.replace(".feature", "") + "-" + line + ".json")));

        Path kept = files.saveSuccess("uat", false);
        assertTrue(Files.isRegularFile(kept.resolve("upload.csv")));
        assertTrue(Files.isRegularFile(kept.resolve("data_run_pr_data.feature")));
        assertTrue(Files.readString(kept.resolve("details.json")).contains("uat"));
        assertEquals(root.relativize(kept).toString(), files.inspect(FEATURE, line, "lines.csv",
                "Item,Qty,Supplier,Supplier Site\nA,1,S,T\n".getBytes(StandardCharsets.UTF_8)).get("lastSuccess"));
    }
}
