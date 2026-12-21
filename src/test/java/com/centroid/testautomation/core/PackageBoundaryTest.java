package com.centroid.testautomation.core;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/** Enforces AGENTS.md rule 2: web and Forms tiers never import each other's libraries. */
public class PackageBoundaryTest {

    private static final Path MAIN = Path.of("src/main/java/com/centroid/testautomation");

    @Test
    public void webTierDoesNotImportSikuliOrAppium() throws IOException {
        assertNoImports("pages/web", "org.sikuli", "org.openqa.selenium.WebDriver");
        assertNoImports("core/web", "org.sikuli", "org.openqa.selenium.WebDriver");
    }

    @Test
    public void formsTierDoesNotImportSeleniumOrAppium() throws IOException {
        assertNoImports("pages/forms", "org.openqa.selenium", "com.microsoft.playwright");
        assertNoImports("core/forms", "org.openqa.selenium", "com.microsoft.playwright");
    }

    @Test
    public void guiAndToolingStayOutOfTheDesktopTier() throws IOException {
        assertNoImports("ui", "org.sikuli", "com.microsoft.playwright", "com.centroid.testautomation.pages");
        assertNoImports("core/run", "org.sikuli", "com.microsoft.playwright");
        assertNoImports("core/record", "org.sikuli");
        assertNoImports("core/learn", "org.sikuli", "org.openqa", "com.microsoft.playwright");
    }

    private static void assertNoImports(String dir, String... forbidden) throws IOException {
        Path root = MAIN.resolve(dir);
        if (!Files.isDirectory(root)) {
            return;
        }
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                for (String line : Files.readAllLines(f)) {
                    for (String prefix : forbidden) {
                        if (line.startsWith("import " + prefix) || line.startsWith("import static " + prefix)) {
                            violations.add(f + ": " + line);
                        }
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(), "Tier boundary violations: " + violations);
    }
}
