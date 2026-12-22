package com.centroid.testautomation.core.record;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Safe "copy, fix, promote as a new version" workflow for an existing feature file.
 *
 * <p>{@link #start} copies {@code features/po_item_search.feature} to {@code recordings/revisions/po_item_search.feature}
 * (derived, git-ignored). Edit that copy, and re-record the broken part with the recorder if needed. {@link #promote}
 * then writes it as the next version ({@code po_item_search_v2.feature}) without overwriting anything, and can retire
 * the previous version to {@code .ta-profile/trash/} so the scenarios do not run twice.
 */
public final class Revisions {

    private static final String FEATURE_DIR = "src/test/resources/features";
    private static final String REVISION_DIR = "recordings/revisions";
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]+\\.feature");
    private static final Pattern VERSIONED = Pattern.compile("(.+?)(?:_v(\\d+))?\\.feature");

    private Revisions() {
    }

    /** @return the working copy path relative to the project root */
    public static String start(Path root, String feature) throws IOException {
        check(feature);
        Path source = root.resolve(FEATURE_DIR).resolve(feature).normalize();
        if (!Files.isRegularFile(source)) {
            throw new IOException("No such feature: " + feature);
        }
        Path target = root.resolve(REVISION_DIR).resolve(feature).normalize();
        if (Files.exists(target)) {
            throw new IOException("A revision of " + feature + " is already in progress: " + root.relativize(target));
        }
        Files.createDirectories(target.getParent());
        Files.copy(source, target);
        return root.relativize(target).toString();
    }

    public static List<String> list(Path root) throws IOException {
        Path dir = root.resolve(REVISION_DIR);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> NAME.matcher(n).matches()).sorted().toList();
        }
    }

    /** Working copies whose content differs from the live feature (edits saved, promotion pending). */
    public static List<String> changed(Path root) throws IOException {
        List<String> out = new ArrayList<>();
        for (String n : list(root)) {
            Path live = root.resolve(FEATURE_DIR).resolve(n).normalize();
            Path copy = root.resolve(REVISION_DIR).resolve(n).normalize();
            if (!Files.isRegularFile(live) || !Files.readString(live, StandardCharsets.UTF_8).equals(Files.readString(copy, StandardCharsets.UTF_8))) {
                out.add(n);
            }
        }
        return out;
    }

    /** Name of the next version for a feature file: {@code a.feature} -> {@code a_v2.feature}. */
    public static String nextVersionName(Path featuresDir, String feature) throws IOException {
        Matcher m = VERSIONED.matcher(feature);
        if (!m.matches()) {
            throw new IOException("Not a feature file name: " + feature);
        }
        String base = m.group(1);
        int highest = 1;
        if (Files.isDirectory(featuresDir)) {
            try (Stream<Path> s = Files.list(featuresDir)) {
                for (String n : s.map(p -> p.getFileName().toString()).toList()) {
                    Matcher v = VERSIONED.matcher(n);
                    if (v.matches() && v.group(1).equals(base)) {
                        highest = Math.max(highest, v.group(2) == null ? 1 : Integer.parseInt(v.group(2)));
                    }
                }
            }
        }
        return base + "_v" + (highest + 1) + ".feature";
    }

    /**
     * Writes the revision as the next version and removes the working copy.
     *
     * @param retire move the version the revision was copied from to {@code .ta-profile/trash/}
     * @return {@code [newVersionRelativePath, retiredPathOrEmpty]}
     */
    public static List<String> promote(Path root, String feature, boolean retire) throws IOException {
        check(feature);
        Path revision = root.resolve(REVISION_DIR).resolve(feature).normalize();
        if (!Files.isRegularFile(revision)) {
            throw new IOException("No revision in progress for " + feature);
        }
        String text = Files.readString(revision, StandardCharsets.UTF_8);
        if (text.lines().noneMatch(l -> l.trim().startsWith("Feature:"))
                || text.lines().noneMatch(l -> l.trim().startsWith("Scenario"))) {
            throw new IOException("The revision needs a Feature: line and at least one Scenario");
        }
        Path featuresDir = root.resolve(FEATURE_DIR);
        String newName = nextVersionName(featuresDir, feature);
        Path target = featuresDir.resolve(newName);
        Files.writeString(target, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        String retired = "";
        Path old = featuresDir.resolve(feature);
        if (retire && Files.isRegularFile(old)) {
            Path trash = root.resolve(".ta-profile/trash");
            Files.createDirectories(trash);
            Path dest = trash.resolve(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-" + feature);
            Files.move(old, dest, StandardCopyOption.ATOMIC_MOVE);
            retired = root.relativize(dest).toString();
        }
        Files.delete(revision);
        List<String> out = new ArrayList<>();
        out.add(root.relativize(target).toString());
        out.add(retired);
        return out;
    }

    private static final Pattern STEP = Pattern.compile("\\s*(Given|When|Then|And|But|\\*)\\s+\\S.*");

    /** Lines of the working copy, each flagged when it is a step line that may be edited. */
    public static List<java.util.Map<String, Object>> lines(Path root, String feature) throws IOException {
        List<String> all = Files.readAllLines(revisionFile(root, feature), StandardCharsets.UTF_8);
        List<java.util.Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            out.add(java.util.Map.of("n", i + 1, "text", all.get(i), "step", STEP.matcher(all.get(i)).matches()));
        }
        return out;
    }

    /**
     * Edits one step of the working copy. {@code line} is 1-based and must be a step line.
     *
     * @param op {@code replace} (new step text, keyword included), {@code delete}, {@code duplicate-above}, {@code duplicate-below} (a copy of the step line), or {@code insert} (a new step
     *           line after {@code line}, same indentation)
     */
    public static void editStep(Path root, String feature, int line, String op, String text) throws IOException {
        Path file = revisionFile(root, feature);
        List<String> all = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        if (line < 1 || line > all.size() || !STEP.matcher(all.get(line - 1)).matches()) {
            throw new IOException("Line " + line + " is not a step (the file changed? reload the editor)");
        }
        String old = all.get(line - 1);
        String indent = old.substring(0, old.length() - old.stripLeading().length());
        String clean = text == null ? "" : text.strip();
        switch (op == null ? "" : op) {
            case "delete" -> all.remove(line - 1);
            case "duplicate-above" -> all.add(line - 1, old);
            case "duplicate-below" -> all.add(line, old);
            case "replace", "insert" -> {
                if (!STEP.matcher(clean).matches() || clean.contains("\n") || clean.contains("\r")) {
                    throw new IOException("A step is one line starting with Given, When, Then, And or But");
                }
                if ("replace".equals(op)) {
                    all.set(line - 1, indent + clean);
                } else {
                    all.add(line, indent + clean);
                }
            }
            default -> throw new IOException("Unknown edit: " + op);
        }
        Files.write(file, all, StandardCharsets.UTF_8);
    }

    /**
     * Line-by-line comparison of the working copy against the live feature, so the user can see what a promotion
     * would release. Each entry has {@code type} ({@code same}, {@code added}, {@code removed}, {@code changed}),
     * {@code n} (1-based line in the working copy, 0 for removed), {@code oldN} (1-based line in the live feature,
     * 0 for added), {@code text} (working copy) and {@code old} (live text, for removed and changed).
     */
    public static List<java.util.Map<String, Object>> diff(Path root, String feature) throws IOException {
        List<String> now = Files.readAllLines(revisionFile(root, feature), StandardCharsets.UTF_8);
        Path live = root.resolve(FEATURE_DIR).resolve(feature).normalize();
        List<String> before = Files.isRegularFile(live) ? Files.readAllLines(live, StandardCharsets.UTF_8) : List.of();
        return diffLines(before, now);
    }

    static List<java.util.Map<String, Object>> diffLines(List<String> before, List<String> now) {
        int a = before.size(), b = now.size();
        int[][] lcs = new int[a + 1][b + 1];
        for (int i = a - 1; i >= 0; i--) {
            for (int j = b - 1; j >= 0; j--) {
                lcs[i][j] = before.get(i).equals(now.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        List<java.util.Map<String, Object>> out = new ArrayList<>();
        List<Integer> gone = new ArrayList<>(), added = new ArrayList<>();
        int i = 0, j = 0;
        while (i < a || j < b) {
            if (i < a && j < b && before.get(i).equals(now.get(j))) {
                flush(out, before, now, gone, added);
                out.add(entry("same", j + 1, i + 1, now.get(j), before.get(i)));
                i++;
                j++;
            } else if (j < b && (i == a || lcs[i][j + 1] >= lcs[i + 1][j])) {
                added.add(j++);
            } else {
                gone.add(i++);
            }
        }
        flush(out, before, now, gone, added);
        return out;
    }

    /** Pairs removed and added lines in the same gap as "changed" (in order); the rest stay removed or added. */
    private static void flush(List<java.util.Map<String, Object>> out, List<String> before, List<String> now, List<Integer> gone, List<Integer> added) {
        int pairs = Math.min(gone.size(), added.size());
        for (int k = 0; k < pairs; k++) {
            out.add(entry("changed", added.get(k) + 1, gone.get(k) + 1, now.get(added.get(k)), before.get(gone.get(k))));
        }
        for (int k = pairs; k < gone.size(); k++) {
            out.add(entry("removed", 0, gone.get(k) + 1, "", before.get(gone.get(k))));
        }
        for (int k = pairs; k < added.size(); k++) {
            out.add(entry("added", added.get(k) + 1, 0, now.get(added.get(k)), ""));
        }
        gone.clear();
        added.clear();
    }

    private static java.util.Map<String, Object> entry(String type, int n, int oldN, String text, String old) {
        return java.util.Map.of("type", type, "n", n, "oldN", oldN, "text", text, "old", old);
    }

    private static Path revisionFile(Path root, String feature) throws IOException {
        check(feature);
        Path p = root.resolve(REVISION_DIR).resolve(feature).normalize();
        if (!Files.isRegularFile(p)) {
            throw new IOException("No revision in progress for " + feature);
        }
        return p;
    }

    /** Throws away the working copy; the live feature is untouched. */
    public static void discard(Path root, String feature) throws IOException {
        check(feature);
        Files.deleteIfExists(root.resolve(REVISION_DIR).resolve(feature).normalize());
    }

    private static void check(String feature) throws IOException {
        if (feature == null || !NAME.matcher(feature).matches() || feature.contains("..")) {
            throw new IOException("Not a feature file name: " + feature);
        }
    }
}
