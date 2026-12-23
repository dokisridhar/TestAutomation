package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NewFeatureTest {

    @TempDir
    Path root;

    private String read(String file) throws IOException {
        return Files.readString(root.resolve("src/test/resources/features").resolve(file));
    }

    @Test
    void createsAndCopiesWithoutOverwriting() throws IOException {
        String file = NewFeature.create(root, "Return check!", NewFeature.FORMS_OPEN, "my_flow", "@EBS");
        assertEquals("return_check.feature", file);
        assertTrue(read(file).startsWith("@wip @EBS @return_check @flow:my_flow\nFeature: Return check!"));
        String copy = NewFeature.create(root, "Second", file, null, "@EBS");
        assertTrue(read(copy).contains("@second\nFeature: Second"));
        assertThrows(IOException.class, () -> NewFeature.create(root, "Second", file, null, "@EBS"));
        String blank = NewFeature.create(root, "Blank", NewFeature.BLANK, "", "@EBS");
        assertEquals("@wip @EBS @blank\nFeature: Blank\n\n  Scenario: Blank\n", read(blank));
        Revisions.start(root, blank);
        Revisions.editStep(root, blank, 4, "insert", "Given x");
        assertTrue(Files.readString(root.resolve("recordings/revisions").resolve(blank)).endsWith("Scenario: Blank\n    Given x\n"));
        assertThrows(IOException.class, () -> NewFeature.create(root, "Bad", "../x.feature", null, "@EBS"));
    }

    @Test
    void listsTheProjectStepsWithoutRegularExpressions() throws IOException {
        var steps = NewFeature.steps(Path.of("").toAbsolutePath());
        assertTrue(steps.contains("in Forms the user closes the {string} window"));
        assertTrue(steps.stream().noneMatch(s -> s.startsWith("^")));
    }
}
