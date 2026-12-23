package com.centroid.testautomation.core.record;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The setup of a recording: other recordings that are replayed first, in order, so this one can start in the middle
 * of a session (for example {@code web_login} then {@code open_purchasing_menu}, then the Forms work). Stored next to
 * the recording as {@code requires.txt}, one slug per line. Generated features get one "the recorded flow ... has been
 * replayed" step per direct requirement, so a run sets up the same way the recording did.
 */
public final class RecordingRequires {

    public static final String FILE = "requires.txt";

    private RecordingRequires() {
    }

    /** Slugs from a comma, semicolon or newline separated text; blanks and repeats dropped. */
    public static List<String> parse(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text != null) {
            for (String part : text.split("[,;\\n]")) {
                if (!part.isBlank()) {
                    out.add(entry(part.trim()));
                }
            }
        }
        return new ArrayList<>(out);
    }

    /** A recording's slug, or a feature reference kept as typed. */
    private static String entry(String text) {
        return FeatureSetup.isFeature(text) ? text : NameUtil.slug(text);
    }

    public static List<String> load(Path recordingFolder) {
        Path file = recordingFolder.resolve(FILE);
        try {
            return Files.isRegularFile(file) ? parse(Files.readString(file, StandardCharsets.UTF_8)) : List.of();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    public static void save(Path recordingFolder, List<String> slugs) throws IOException {
        Path file = recordingFolder.resolve(FILE);
        if (slugs.isEmpty()) {
            Files.deleteIfExists(file);
            return;
        }
        Files.createDirectories(recordingFolder);
        Files.write(file, slugs, StandardCharsets.UTF_8);
    }

    /**
     * The recordings to replay, in order, for the given direct requirements: each one's own requirements come before
     * it, and a recording is listed once. Fails before anything starts when a recording is missing or a loop exists.
     *
     * @param owner the recording that is being set up (it may not require itself, directly or not); may be blank
     */
    public static List<String> expand(Path recordingsDir, String owner, List<String> direct) {
        Set<String> out = new LinkedHashSet<>();
        List<String> path = new ArrayList<>();
        if (owner != null && !owner.isBlank()) {
            path.add(NameUtil.slug(owner));
        }
        for (String slug : direct) {
            visit(recordingsDir, entry(slug), path, out);
        }
        return new ArrayList<>(out);
    }

    private static void visit(Path dir, String slug, List<String> path, Set<String> out) {
        if (path.contains(slug)) {
            throw new IllegalArgumentException("Setup loop: " + String.join(" > ", path) + " > " + slug);
        }
        if (out.contains(slug)) {
            return;
        }
        if (FeatureSetup.isFeature(slug)) {
            FeatureSetup.content(FeatureSetup.folder(dir), slug); // fails when it cannot be run
            out.add(slug);
            return;
        }
        if (!Files.isRegularFile(dir.resolve(slug).resolve("recording.tsv"))) {
            throw new IllegalArgumentException("No such recording to replay first: '" + slug + "'");
        }
        path.add(slug);
        for (String inner : load(dir.resolve(slug))) {
            visit(dir, inner, path, out);
        }
        path.remove(path.size() - 1);
        out.add(slug);
    }
}
