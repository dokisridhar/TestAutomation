package com.centroid.testautomation.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Every step phrase has a ready-made sample in the GUI (AGENTS.md: recording, phrases and playback stay in sync). */
class StepSyncTest {

    private static final Pattern PHRASE = Pattern.compile("@(?:Given|When|Then|And)\\(\"((?:[^\"\\\\]|\\\\.)*)\"\\)");
    /** Self-test and diagnostic steps: nobody writes them into a business test. */
    private static final Set<String> NO_SAMPLE = Set.of(
            "the Forms client environment is profiled",
            "the Forms keyboard shortcuts are compared with the settings",
            "the offline OAF mock login page is open",
            "the user logs in with the self-test account",
            "requests the {string} form without launching it",
            "the Oracle Forms launch file should be downloaded",
            "every click should be captured in the audit trail");

    @Test
    void everyStepPhraseHasASample() throws IOException {
        String html = Files.readString(Path.of("src/main/resources/ui/index.html"));
        String samples = html.substring(html.indexOf("const press = k =>"), html.indexOf("function loadSamples"))
                .replaceAll("press\\('([^']*)'\\)", "'in Forms the user presses \"$1\"'");
        List<String> missing = new ArrayList<>();
        int phrases = 0;
        try (Stream<Path> files = Files.walk(Path.of("src/test/java/com/centroid/testautomation/stepdefs"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher m = PHRASE.matcher(Files.readString(file));
                while (m.find()) {
                    String phrase = m.group(1).replace("\\\\", "\\").replace("\\\"", "\"");
                    phrases++;
                    if (!NO_SAMPLE.contains(phrase) && !sampled(phrase, samples)) {
                        missing.add(phrase);
                    }
                }
            }
        }
        org.junit.jupiter.api.Assertions.assertTrue(phrases > 60, "step definitions found: " + phrases);
        assertEquals(List.of(), missing, "add a sample for these steps to SAMPLES in index.html");
    }

    /** The fixed words of the phrase appear, in order, within one quoted sample line. */
    private static boolean sampled(String phrase, String samples) {
        String regex = phrase.startsWith("^")
                ? phrase.substring(1, phrase.length() - 1).replaceAll("\\((?:[^()]|\\([^()]*\\))*\\)\\??", "\u0000")
                        .replace("\\\"", "\"")
                : phrase.replaceAll("\\{(string|int|word)}", "\u0000");
        StringBuilder line = new StringBuilder();
        for (String words : regex.split("\u0000", -1)) {
            line.append(line.isEmpty() ? "" : "[^\\n]*?").append(Pattern.quote(words.trim()));
        }
        return Pattern.compile(line.toString()).matcher(samples).find();
    }
}
