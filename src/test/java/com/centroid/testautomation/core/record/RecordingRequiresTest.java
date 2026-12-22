package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordingRequiresTest {

    @TempDir
    Path dir;

    private void recording(String slug, String... requires) throws IOException {
        Files.createDirectories(dir.resolve(slug));
        new Recording(slug, List.of()).save(dir.resolve(slug).resolve("recording.tsv"));
        RecordingRequires.save(dir.resolve(slug), List.of(requires));
    }

    @Test
    void parsesSlugsDroppingBlanksAndRepeats() {
        assertEquals(List.of("web_login", "open_menu"), RecordingRequires.parse(" Web Login, open_menu;;web_login\n"));
    }

    @Test
    void expandsNestedSetupFirstAndOnce() throws IOException {
        recording("login");
        recording("menu", "login");
        recording("applet", "login", "menu");
        assertEquals(List.of("login", "menu"), RecordingRequires.expand(dir, "applet", RecordingRequires.load(dir.resolve("applet"))));
    }

    @Test
    void savedFileRoundTripsAndEmptyRemovesIt() throws IOException {
        recording("login");
        recording("menu", "login");
        assertEquals(List.of("login"), RecordingRequires.load(dir.resolve("menu")));
        RecordingRequires.save(dir.resolve("menu"), List.of());
        assertEquals(List.of(), RecordingRequires.load(dir.resolve("menu")));
    }

    @Test
    void rejectsMissingRecordingAndLoops() throws IOException {
        recording("a", "b");
        recording("b", "a");
        assertThrows(IllegalArgumentException.class, () -> RecordingRequires.expand(dir, "c", List.of("nope")));
        assertThrows(IllegalArgumentException.class, () -> RecordingRequires.expand(dir, "a", List.of("b")));
        assertThrows(IllegalArgumentException.class, () -> RecordingRequires.expand(dir, "z", List.of("a")));
    }

    @Test
    void generatedFeatureReplaysSetupFirst() {
        String f = RecordingGenerator.generate(new Recording("applet_work", List.of()), List.of("web_login", "open_menu"))
                .files().values().iterator().next();
        assertEquals(true, f.contains("Given the recorded flow \"web_login\" has been replayed\n    And the recorded flow \"open_menu\" has been replayed"), f);
    }
}
