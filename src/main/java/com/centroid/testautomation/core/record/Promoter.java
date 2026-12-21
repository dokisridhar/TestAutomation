package com.centroid.testautomation.core.record;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Writes generated drafts to disk. Never overwrites an existing file and never writes outside the target root. */
public final class Promoter {

    private Promoter() {
    }

    /** @return the relative paths written; throws if any target already exists (nothing is written in that case) */
    public static List<String> write(GeneratedFiles generated, Path root) throws IOException {
        Path base = root.toAbsolutePath().normalize();
        List<Path> targets = new ArrayList<>();
        for (String relative : generated.files().keySet()) {
            Path target = base.resolve(relative).normalize();
            if (!target.startsWith(base)) {
                throw new IOException("Refusing to write outside " + base + ": " + relative);
            }
            if (Files.exists(target) && isOwnJavaFile(target, generated.slug())) {
                backUp(base, target); // regenerated from the same recording: replace it, the old copy goes to the trash
            } else if (Files.exists(target)) {
                throw new IOException("Already exists, not overwritten: " + relative
                        + ". Delete or rename it first, or record under another name.");
            }
            targets.add(target);
        }
        List<String> written = new ArrayList<>();
        for (Map.Entry<String, String> e : generated.files().entrySet()) {
            Path target = base.resolve(e.getKey()).normalize();
            Files.createDirectories(target.getParent());
            Files.writeString(target, e.getValue(), StandardCharsets.UTF_8);
            written.add(e.getKey());
        }
        return written;
    }

    /** A Java file this same recording generated earlier (its header names the slug); safe to regenerate. */
    private static boolean isOwnJavaFile(Path file, String slug) throws IOException {
        return file.toString().endsWith(".java") && Files.isRegularFile(file)
                && Files.readString(file, StandardCharsets.UTF_8).contains("'" + slug + "' recording");
    }

    private static void backUp(Path base, Path file) throws IOException {
        Path trash = base.resolve(".ta-profile/trash/replaced-" + System.currentTimeMillis()).resolve(base.relativize(file));
        Files.createDirectories(trash.getParent());
        Files.copy(file, trash);
    }

    private static final String FEATURE_DIR = "src/test/resources/features/";

    /**
     * Adds the recorded scenario (tagged {@code @recorded @wip}) to an existing feature file and writes the generated
     * page objects and steps. Nothing is written if any of them already exists or the scenario name is already taken.
     *
     * @param featureFile file name inside {@code src/test/resources/features/}
     * @return the relative paths written or changed
     */
    public static List<String> appendToFeature(GeneratedFiles generated, Path root, String featureFile) throws IOException {
        if (featureFile == null || !featureFile.matches("[A-Za-z0-9_.-]+\\.feature") || featureFile.contains("..")) {
            throw new IOException("Invalid feature file name: " + featureFile);
        }
        Path base = root.toAbsolutePath().normalize();
        String featureRel = FEATURE_DIR + featureFile;
        Path feature = base.resolve(featureRel).normalize();
        if (!feature.startsWith(base) || !Files.isRegularFile(feature)) {
            throw new IOException("No such feature: " + featureFile);
        }
        String draftKey = generated.files().keySet().stream()
                .filter(k -> k.startsWith(FEATURE_DIR) && k.endsWith(".feature")).findFirst()
                .orElseThrow(() -> new IOException("The draft has no feature"));
        String draft = generated.files().get(draftKey);
        int at = draft.indexOf("  Scenario:");
        if (at < 0) {
            throw new IOException("The draft has no scenario");
        }
        String scenario = draft.substring(at);
        String scenarioName = scenario.lines().findFirst().orElse("").trim();
        String existing = Files.readString(feature, StandardCharsets.UTF_8);
        if (existing.lines().anyMatch(l -> l.trim().equals(scenarioName))) {
            throw new IOException("Feature " + featureFile + " already has \"" + scenarioName
                    + "\". Rename the recording first.");
        }
        Map<String, String> others = new java.util.LinkedHashMap<>(generated.files());
        others.remove(draftKey);
        List<String> written = others.isEmpty() ? new ArrayList<>()
                : new ArrayList<>(write(new GeneratedFiles(generated.slug(), others), root));
        String sep = existing.endsWith("\n") ? "\n" : "\n\n";
        Files.writeString(feature, existing + sep + "  @recorded @wip @flow:" + generated.slug() + "\n" + scenario, StandardCharsets.UTF_8);
        written.add(featureRel + " (scenario added)");
        return written;
    }
}
