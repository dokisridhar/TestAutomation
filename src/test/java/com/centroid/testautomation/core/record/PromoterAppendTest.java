package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

public class PromoterAppendTest {

    @TempDir Path folder;

    private static GeneratedFiles draft(String scenario) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("src/test/resources/features/recorded_x.feature",
                "@recorded @wip\nFeature: X\n  DRAFT\n\n  Scenario: " + scenario + "\n    Given a step\n");
        files.put("src/test/java/com/centroid/testautomation/stepdefs/XSteps.java", "class XSteps {}\n");
        return new GeneratedFiles("x", files);
    }

    private Path project() throws IOException {
        Path root = folder.toFile().toPath();
        Path f = root.resolve("src/test/resources/features/po.feature");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "Feature: PO\n\n  Scenario: Existing\n    Given old\n");
        return root;
    }

    @Test
    public void appendsTaggedScenarioAndWritesSupportFiles() throws Exception {
        Path root = project();
        var written = Promoter.appendToFeature(draft("New one"), root, "po.feature");
        String text = Files.readString(root.resolve("src/test/resources/features/po.feature"));
        assertTrue(text.contains("Scenario: Existing"));
        assertTrue(text.contains("  @recorded @wip @flow:x\n  Scenario: New one\n    Given a step"));
        assertFalse(text.contains("DRAFT"));
        assertEquals(2, written.size());
        assertTrue(Files.exists(root.resolve("src/test/java/com/centroid/testautomation/stepdefs/XSteps.java")));
    }

    @Test
    public void rejectsDuplicateNameBadFileAndWritesNothing() throws Exception {
        Path root = project();
        assertThrows(IOException.class, () -> Promoter.appendToFeature(draft("Existing"), root, "po.feature"));
        assertThrows(IOException.class, () -> Promoter.appendToFeature(draft("N"), root, "../po.feature"));
        assertThrows(IOException.class, () -> Promoter.appendToFeature(draft("N"), root, "missing.feature"));
        assertFalse(Files.exists(root.resolve("src/test/java/com/centroid/testautomation/stepdefs/XSteps.java")));
    }
}
