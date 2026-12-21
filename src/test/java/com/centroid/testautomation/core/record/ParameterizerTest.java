package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

public class ParameterizerTest {

    private static final String FEATURE = String.join("\n",
            "@Smoke",
            "Feature: Search",
            "  Background:",
            "    Given signed in",
            "",
            "  Scenario: Search one item",
            "    When selects organization \"M1\"",
            "    Then the results include \"M1\"",
            "    And the user ends the session",
            "",
            "  @wip",
            "  Scenario: Other",
            "    Given x \"M1\"",
            "");

    @Test
    public void outlineReplacesValueAndAddsExamples() {
        String out = Parameterizer.rewrite(FEATURE, 6, 1, 2, "M1", "org", List.of("D1", "D2"), Parameterizer.Mode.OUTLINE);
        assertTrue(out.contains("  Scenario Outline: Search one item"));
        assertTrue(out.contains("    When selects organization \"<org>\""));
        assertTrue(out.contains("    Then the results include \"<org>\""));
        assertTrue(out.contains("    And the user ends the session\n\n    Examples:\n      | org |\n      | D1 |\n      | D2 |\n"));
        assertTrue(out.contains("  @wip\n  Scenario: Other\n    Given x \"M1\""), "next scenario untouched");
    }

    @Test
    public void sessionRepeatsTheBlockPerItemAndKeepsTheRest() {
        String out = Parameterizer.rewrite(FEATURE, 6, 1, 2, "M1", null, List.of("D1", "D2"), Parameterizer.Mode.SESSION);
        String expected = "  Scenario: Search one item\n"
                + "    # item: D1\n    When selects organization \"D1\"\n    Then the results include \"D1\"\n"
                + "    # item: D2\n    When selects organization \"D2\"\n    Then the results include \"D2\"\n"
                + "    And the user ends the session\n";
        assertTrue(out.contains(expected), out);
        assertEquals(1, out.split("Scenario: Search one item", -1).length - 1);
    }

    @Test
    public void sessionCanPressAKeyBetweenItemsButNotAfterTheLast() {
        String feature = "Feature: f\n\n  Scenario: s\n    When the user selects \"M1\"\n    Then it works\n";
        String out = Parameterizer.rewrite(feature, 3, 1, 2, "M1", null, List.of("D1", "D2", "D3"), Parameterizer.Mode.SESSION, "F11");
        assertEquals(2, out.split("presses \"F11\"", -1).length - 1, out);
        assertTrue(out.indexOf("\"D1\"") < out.indexOf("F11") && out.lastIndexOf("F11") < out.indexOf("\"D3\""), out);
        assertThrows(IllegalArgumentException.class, () -> Parameterizer.rewrite(feature, 3, 1, 2, "M1", "item", List.of("D1"), Parameterizer.Mode.OUTLINE, "F11"));
        assertThrows(IllegalArgumentException.class, () -> Parameterizer.rewrite(feature, 3, 1, 2, "M1", null, List.of("D1"), Parameterizer.Mode.SESSION, "Hyper+Q"));
    }

    @Test
    public void rejectsBadInput() {
        var items = List.of("D1");
        assertThrows(IllegalArgumentException.class, () -> Parameterizer.rewrite(FEATURE, 6, 1, 2, "ZZ", "org", items, Parameterizer.Mode.OUTLINE));
        assertThrows(IllegalArgumentException.class, () -> Parameterizer.rewrite(FEATURE, 6, 1, 9, "M1", "org", items, Parameterizer.Mode.OUTLINE));
        assertThrows(IllegalArgumentException.class, () -> Parameterizer.rewrite(FEATURE, 6, 1, 2, "M1", "Bad Name", items, Parameterizer.Mode.OUTLINE));
        assertThrows(IllegalArgumentException.class, () -> Parameterizer.rewrite(FEATURE, 4, 1, 1, "M1", "org", items, Parameterizer.Mode.OUTLINE));
        String outline = Parameterizer.rewrite(FEATURE, 6, 1, 2, "M1", "org", items, Parameterizer.Mode.OUTLINE);
        assertThrows(IllegalArgumentException.class, () -> Parameterizer.rewrite(outline, 6, 1, 2, "<org>", "org", items, Parameterizer.Mode.OUTLINE));
    }

    @Test
    public void itemsAreTrimmedDedupedAndChecked() {
        assertEquals(List.of("A", "B"), Parameterizer.parseItems(" A \n\nB\nA\n"));
        assertThrows(IllegalArgumentException.class, () -> Parameterizer.parseItems("a|b"));
        assertThrows(IllegalArgumentException.class, () -> Parameterizer.parseItems("say \"hi\""));
        assertThrows(IllegalArgumentException.class, () -> Parameterizer.parseItems("  \n "));
    }

    @Test
    public void applyOnlyWritesTheWorkingCopy() throws IOException {
        Path root = Files.createTempDirectory("param");
        assertThrows(IOException.class, () -> Parameterizer.apply(root, "a.feature", 6, 1, 2, "M1", "org", List.of("D1"), Parameterizer.Mode.OUTLINE));
        Files.createDirectories(root.resolve("recordings/revisions"));
        Files.writeString(root.resolve("recordings/revisions/a.feature"), FEATURE);
        Parameterizer.apply(root, "a.feature", 6, 1, 2, "M1", "org", List.of("D1"), Parameterizer.Mode.OUTLINE);
        assertTrue(Files.readString(root.resolve("recordings/revisions/a.feature")).contains("Scenario Outline"));
    }

    @Test
    void conditionalLoopWrapsEachItemAndKeepsTheBetweenKeyInsideTheGuard() {
        String feature = "Feature: f\n  Scenario: s\n    When the user does \"A\"\n    And the user clicks Find\n    And the user views \"A\"\n";
        String out = Parameterizer.rewrite(feature, 2, 1, 3, "A", null, List.of("I1", "I2"), Parameterizer.Mode.SESSION, "F11", 2);
        org.junit.jupiter.api.Assertions.assertTrue(out.contains("When the user begins item \"I1\""), out);
        org.junit.jupiter.api.Assertions.assertTrue(out.contains("And the user skips the rest of the item if the Forms status bar reports no data or an error"), out);
        int skip = out.indexOf("skips the rest");
        int key = out.indexOf("presses \"F11\"");
        int finish = out.indexOf("finishes the item");
        org.junit.jupiter.api.Assertions.assertTrue(skip < key && key < finish, out);
        org.junit.jupiter.api.Assertions.assertEquals(2, out.split("finishes the item", -1).length - 1);
        org.junit.jupiter.api.Assertions.assertEquals(1, out.split("presses \"F11\"", -1).length - 1);
    }

    @Test
    void addsTheCheckToExistingRecordedItemBlocks() {
        String feature = "Feature: f\n  Scenario: s\n    Given start\n"
                + "    # --- loop body, item A1: starts at Item ---\n    When enter \"A1\"\n    And click Find\n    And click more\n"
                + "    # --- loop body, item B2: starts at Item ---\n    When enter \"B2\"\n    And click Find\n    And click more\n";
        assertEquals(2, Parameterizer.itemBlocks(feature, 2).size());
        assertEquals("A1", Parameterizer.itemBlocks(feature, 2).get(0).item());
        String out = Parameterizer.addChecks(feature, 2, 2);
        assertEquals(2, out.split("begins item", -1).length - 1, out);
        assertEquals(2, out.split("finishes the item", -1).length - 1, out);
        assertTrue(out.indexOf("click Find") < out.indexOf("skips the rest"), out);
        assertTrue(out.indexOf("skips the rest") < out.indexOf("click more"), out);
        assertEquals(2, Parameterizer.addChecks(out, 2, 2).split("begins item", -1).length - 1);
    }

    @Test
    void capturedValueItemsAreWrappedSoEmptySlotsSkip() {
        String feature = "Feature: f\n  Scenario: s\n    When the user enters \"X\" in the \"Q\" field\n    And the user selects \"Go\"";
        String out = Parameterizer.rewrite(feature, 2, 1, 2, "X", "item", List.of("{po[1]}", "{po[2]}"), Parameterizer.Mode.SESSION);
        assertEquals(2, out.split("begins item \"\\{po\\[", -1).length - 1, out);
        assertEquals(2, out.split("finishes the item", -1).length - 1, out);
        org.junit.jupiter.api.Assertions.assertFalse(out.contains("skips the rest of the item"), out);
    }
}
