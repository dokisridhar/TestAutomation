package com.centroid.testautomation.core.record;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Removes what was promoted from a recording (feature or scenario, page objects, steps) so no orphans stay behind.
 *
 * <p>Only files this recording generated are candidates: they must carry the generator's
 * {@code '<slug>' recording} header, and nothing is touched in a hand-written file except removing that one
 * {@code @recorded} scenario. Anything still used elsewhere is kept: a feature file that has other scenarios, a page
 * object another class references, a legacy per-recording steps class whose flow another feature still uses. Everything removed or changed
 * is copied to the trash folder first, so it can be restored.
 */
public final class RecordingCleanup {

    private static final String FEATURES = "src/test/resources/features";
    private static final String WEB_DIR = "src/main/java/com/centroid/testautomation/pages/web/";
    private static final String FORMS_DIR = "src/main/java/com/centroid/testautomation/pages/forms/";
    private static final String STEPS_DIR = "src/test/java/com/centroid/testautomation/stepdefs/";

    private RecordingCleanup() {
    }

    /** @param removed relative paths removed or edited; @param kept "path - reason" for what was left alone */
    public record Result(List<String> removed, List<String> kept) {
    }

    public static Result removePromoted(Path root, String slug, Path trashFolder) throws IOException {
        Path base = root.toAbsolutePath().normalize();
        String cls = NameUtil.className(slug);
        List<String> removed = new ArrayList<>();
        List<String> kept = new ArrayList<>();
        String legacyFlow = " in the " + slug + " flow"; // older drafts put the flow name in every step
        java.util.regex.Pattern flowTag = java.util.regex.Pattern.compile("@flow:" + java.util.regex.Pattern.quote(slug) + "(?![A-Za-z0-9_])");

        // 1. features: drop this recording's @recorded scenario; delete the file when nothing else is left in it
        Map<Path, String> newFeatureText = new HashMap<>(); // null value = file deleted
        Path featureDir = base.resolve(FEATURES);
        if (Files.isDirectory(featureDir)) {
            try (Stream<Path> s = Files.list(featureDir)) {
                for (Path f : s.filter(p -> p.getFileName().toString().endsWith(".feature")).sorted().toList()) {
                    String text = Files.readString(f, StandardCharsets.UTF_8);
                    String edited = withoutScenario(text, slug);
                    if (edited.equals(text)) {
                        continue;
                    }
                    boolean empty = edited.lines().noneMatch(l -> l.trim().startsWith("Scenario"));
                    String name = f.getFileName().toString();
                    if (empty && name.equals("recorded_" + slug + ".feature")) {
                        newFeatureText.put(f, null);
                    } else {
                        newFeatureText.put(f, edited);
                        if (empty) {
                            kept.add(rel(base, f) + " - kept (it has no scenarios left, remove it from the Features list if unwanted)");
                        }
                    }
                }
            }
        }
        boolean flowStillUsed = false;
        if (Files.isDirectory(featureDir)) {
            try (Stream<Path> s = Files.list(featureDir)) {
                for (Path f : s.filter(p -> p.getFileName().toString().endsWith(".feature")).toList()) {
                    String text = newFeatureText.containsKey(f) ? newFeatureText.get(f) : Files.readString(f, StandardCharsets.UTF_8);
                    if (text != null && (text.contains(legacyFlow) || flowTag.matcher(text).find())) {
                        flowStillUsed = true;
                    }
                }
            }
        }

        // 2. generated Java files: ours (header names the slug) and not used by anything that stays
        Path steps = base.resolve(STEPS_DIR + cls + "Steps.java");
        Path web = base.resolve(WEB_DIR + cls + "WebPage.java");
        Path forms = base.resolve(FORMS_DIR + cls + "FormsPage.java");
        Set<Path> gone = new HashSet<>();
        if (isGenerated(steps, slug)) {
            if (flowStillUsed) {
                kept.add(rel(base, steps) + " - kept (another feature still uses its steps)");
            } else {
                gone.add(steps);
            }
        }
        for (Path page : List.of(web, forms)) {
            if (!isGenerated(page, slug)) {
                continue;
            }
            String simple = page.getFileName().toString().replace(".java", "");
            Path user = referencedBy(base, simple, page, gone);
            if (user != null) {
                kept.add(rel(base, page) + " - kept (used by " + rel(base, user) + ")");
            } else {
                gone.add(page);
            }
        }

        // 3. apply, after copying every original to the trash
        Path saved = trashFolder.resolve("promoted");
        for (Map.Entry<Path, String> e : newFeatureText.entrySet()) {
            backup(base, e.getKey(), saved);
            if (e.getValue() == null) {
                Files.delete(e.getKey());
            } else {
                Files.writeString(e.getKey(), e.getValue(), StandardCharsets.UTF_8);
            }
            removed.add(rel(base, e.getKey()) + (e.getValue() == null ? "" : " (scenario removed)"));
        }
        for (Path p : gone) {
            backup(base, p, saved);
            Files.delete(p);
            removed.add(rel(base, p));
        }
        return new Result(removed, kept);
    }

    /** The text without this recording's {@code @recorded} scenario (tag lines, comments and steps of that scenario). */
    static String withoutScenario(String text, String slug) {
        List<String> lines = text.lines().toList();
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < lines.size()) {
            int tagStart = i;
            while (tagStart < lines.size() && lines.get(tagStart).trim().startsWith("@")) {
                tagStart++;
            }
            boolean recordedTags = tagStart > i && lines.subList(i, tagStart).stream().anyMatch(l -> l.contains("@recorded"));
            if (tagStart < lines.size() && lines.get(tagStart).trim().startsWith("Scenario:")
                    && NameUtil.slug(lines.get(tagStart).trim().substring("Scenario:".length()).trim()).equals(slug)
                    && (recordedTags || tagStart == i && isFeatureTagged(lines))) {
                int end = tagStart + 1;
                while (end < lines.size() && !lines.get(end).trim().startsWith("@")
                        && !lines.get(end).trim().startsWith("Scenario")) {
                    end++;
                }
                i = end;
                while (!out.isEmpty() && out.get(out.size() - 1).isBlank() && i < lines.size()) {
                    out.remove(out.size() - 1);
                }
                if (i < lines.size() && !out.isEmpty()) {
                    out.add("");
                }
                continue;
            }
            out.add(lines.get(i));
            i++;
        }
        String joined = String.join("\n", out);
        return text.endsWith("\n") && !joined.endsWith("\n") ? joined + "\n" : joined;
    }

    /** A generated draft tags the whole feature {@code @recorded} on its first line instead of the scenario. */
    private static boolean isFeatureTagged(List<String> lines) {
        return lines.stream().filter(l -> !l.isBlank()).findFirst().map(l -> l.trim().startsWith("@recorded")).orElse(false);
    }

    private static boolean isGenerated(Path file, String slug) throws IOException {
        return Files.isRegularFile(file) && Files.readString(file, StandardCharsets.UTF_8).contains("'" + slug + "' recording");
    }

    /** A Java or feature file outside {@code self} and {@code gone} that mentions the class name, else null. */
    private static Path referencedBy(Path base, String simpleName, Path self, Set<Path> gone) throws IOException {
        for (String dir : List.of("src/main/java", "src/test/java")) {
            Path d = base.resolve(dir);
            if (!Files.isDirectory(d)) {
                continue;
            }
            try (Stream<Path> s = Files.walk(d)) {
                for (Path p : s.filter(x -> x.toString().endsWith(".java")).toList()) {
                    if (p.equals(self) || gone.contains(p)) {
                        continue;
                    }
                    if (Files.readString(p, StandardCharsets.UTF_8).contains(simpleName)) {
                        return p;
                    }
                }
            }
        }
        return null;
    }

    private static void backup(Path base, Path file, Path savedRoot) throws IOException {
        Path target = savedRoot.resolve(base.relativize(file).toString());
        Files.createDirectories(target.getParent());
        Files.copy(file, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static String rel(Path base, Path p) {
        return base.relativize(p).toString();
    }
}
