package com.centroid.testautomation.core.record;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RevisionsMoveTest {

    @TempDir
    Path root;

    private Path write(String... lines) throws IOException {
        Path file = root.resolve("recordings/revisions/a.feature");
        Files.createDirectories(file.getParent());
        Files.write(file, List.of(lines));
        return file;
    }

    @Test
    void movesAStepWithItsTableAndLeavesCommentsInPlace() throws IOException {
        Path file = write("Scenario: s", "  Given one", "  # note", "  And two", "    | x |", "  And three");
        Revisions.editStep(root, "a.feature", 4, "move-up", "");
        assertEquals(List.of("Scenario: s", "  And two", "    | x |", "  # note", "  Given one", "  And three"), Files.readAllLines(file));
        Revisions.editStep(root, "a.feature", 2, "move-down", "");
        assertEquals(List.of("Scenario: s", "  Given one", "  # note", "  And two", "    | x |", "  And three"), Files.readAllLines(file));
    }

    @Test
    void doesNotMoveOutOfTheScenario() throws IOException {
        write("Scenario: s", "  Given one", "Scenario: t", "  Given two");
        assertThrows(IOException.class, () -> Revisions.editStep(root, "a.feature", 2, "move-down", ""));
        assertThrows(IOException.class, () -> Revisions.editStep(root, "a.feature", 4, "move-up", ""));
    }

    @Test
    void deletesTheSelectedStepsTogether() throws IOException {
        Path file = write("Scenario: s", "  Given one", "  And two", "    | x |", "  And three");
        Revisions.deleteSteps(root, "a.feature", List.of(2, 3));
        assertEquals(List.of("Scenario: s", "  And three"), Files.readAllLines(file));
    }
}
