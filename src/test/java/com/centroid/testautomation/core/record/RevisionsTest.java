package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

public class RevisionsTest {

    private static Path project() throws IOException {
        Path root = Files.createTempDirectory("rev");
        Path f = root.resolve("src/test/resources/features");
        Files.createDirectories(f);
        Files.writeString(f.resolve("po.feature"), "Feature: PO\n  Scenario: a\n    Given x\n");
        return root;
    }

    @Test
    public void diffShowsChangedAddedAndRemovedLines() throws IOException {
        Path root = project();
        Revisions.start(root, "po.feature");
        assertTrue(Revisions.diff(root, "po.feature").stream().allMatch(e -> "same".equals(e.get("type"))));
        Revisions.editStep(root, "po.feature", 3, "replace", "When y");
        Revisions.editStep(root, "po.feature", 3, "insert", "Then z");
        List<java.util.Map<String, Object>> d = Revisions.diff(root, "po.feature");
        assertEquals(List.of("same", "same", "changed", "added"), d.stream().map(e -> e.get("type")).toList());
        assertEquals("Given x", d.get(2).get("old").toString().trim());
        Revisions.editStep(root, "po.feature", 4, "delete", "");
        Revisions.editStep(root, "po.feature", 3, "delete", "");
        d = Revisions.diff(root, "po.feature");
        assertEquals(List.of("same", "same", "removed"), d.stream().map(e -> e.get("type")).toList());
    }

    @Test
    public void editsOneStepOfTheWorkingCopy() throws IOException {
        Path root = project();
        String copy = Revisions.start(root, "po.feature");
        Revisions.editStep(root, "po.feature", 3, "replace", "When y");
        Revisions.editStep(root, "po.feature", 3, "insert", "Then z");
        assertEquals("Feature: PO\n  Scenario: a\n    When y\n    Then z\n", Files.readString(root.resolve(copy)));
        assertThrows(IOException.class, () -> Revisions.editStep(root, "po.feature", 2, "delete", ""));
        assertThrows(IOException.class, () -> Revisions.editStep(root, "po.feature", 3, "replace", "not a step"));
        Revisions.editStep(root, "po.feature", 4, "delete", "");
        assertEquals(3, Revisions.lines(root, "po.feature").size());
        assertEquals("Feature: PO\n  Scenario: a\n    When y\n", Files.readString(root.resolve(copy)));
        assertEquals("Given x", Files.readString(root.resolve("src/test/resources/features/po.feature")).lines().skip(2).findFirst().get().trim());
    }

    @Test
    public void copyEditPromoteCreatesV2AndRetiresV1() throws IOException {
        Path root = project();
        String copy = Revisions.start(root, "po.feature");
        assertEquals(List.of("po.feature"), Revisions.list(root));
        Files.writeString(root.resolve(copy), "Feature: PO\n  Scenario: a fixed\n    Given y\n");
        List<String> out = Revisions.promote(root, "po.feature", true);
        assertTrue(out.get(0).endsWith("po_v2.feature"));
        assertFalse(out.get(1).isEmpty());
        assertFalse(Files.exists(root.resolve("src/test/resources/features/po.feature")));
        assertTrue(Files.readString(root.resolve(out.get(0))).contains("fixed"));
        assertTrue(Revisions.list(root).isEmpty());
    }

    @Test
    public void versionNumberIncrementsFromV2() throws IOException {
        Path root = project();
        Path dir = root.resolve("src/test/resources/features");
        Files.writeString(dir.resolve("po_v2.feature"), "Feature: PO\n  Scenario: b\n");
        assertEquals("po_v3.feature", Revisions.nextVersionName(dir, "po_v2.feature"));
        assertEquals("po_v3.feature", Revisions.nextVersionName(dir, "po.feature"));
    }

    @Test
    public void refusesBadNamesDuplicatesAndEmptyRevisions() throws IOException {
        Path root = project();
        assertThrows(IOException.class, () -> Revisions.start(root, "../x.feature"));
        assertThrows(IOException.class, () -> Revisions.start(root, "missing.feature"));
        String copy = Revisions.start(root, "po.feature");
        assertThrows(IOException.class, () -> Revisions.start(root, "po.feature"));
        Files.writeString(root.resolve(copy), "nothing useful");
        assertThrows(IOException.class, () -> Revisions.promote(root, "po.feature", false));
        Revisions.discard(root, "po.feature");
        assertTrue(Files.exists(root.resolve("src/test/resources/features/po.feature")));
    }

    @Test
    void disabledStepAndItsTableComeBackUnchanged() throws Exception {
        Path root = java.nio.file.Files.createTempDirectory("rev");
        Path dir = java.nio.file.Files.createDirectories(root.resolve("src/test/resources/features"));
        String text = "Feature: f\n  Scenario: s\n    Given x\n      | a |\n    And y\n      \"\"\"\n      And not a step\n\n      \"\"\"\n    Then z\n";
        java.nio.file.Files.writeString(dir.resolve("d.feature"), text);
        Path copy = root.resolve(Revisions.start(root, "d.feature"));
        Revisions.toggleSteps(root, "d.feature", java.util.List.of(3, 5), false);
        assertTrue(java.nio.file.Files.readAllLines(copy).subList(2, 9).stream().allMatch(l -> l.trim().startsWith("# disabled:")));
        Revisions.editStep(root, "d.feature", 3, "enable", "");
        Revisions.editStep(root, "d.feature", 5, "enable", "");
        org.junit.jupiter.api.Assertions.assertEquals(text, java.nio.file.Files.readString(copy).replace("\r\n", "\n"));
        Revisions.editStep(root, "d.feature", 5, "disable", "");
        Revisions.editStep(root, "d.feature", 5, "delete", "");
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("Feature: f", "  Scenario: s", "    Given x", "      | a |", "    Then z"),
                java.nio.file.Files.readAllLines(copy));
    }
}
