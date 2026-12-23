package com.centroid.testautomation.core.record;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Writes a feature file without a recording, and lists the steps that can be put in one. */
public final class NewFeature {

    /** Start value for a test that begins on the Forms window already open. */
    public static final String FORMS_OPEN = "forms";
    /** Start value for a test that begins by signing in. */
    public static final String LOGIN = "login";

    /** Start value for a test with no steps yet. */
    public static final String BLANK = "";

    private static final String FEATURE_DIR = "src/test/resources/features";
    private static final String STEP_DIR = "src/test/java/com/centroid/testautomation/stepdefs";
    private static final Pattern ANNOTATION = Pattern.compile("@(?:io\\.cucumber\\.java\\.en\\.)?(?:Given|When|Then)\\(\"((?:[^\"\\\\]|\\\\.)*)\"\\)");

    private NewFeature() {
    }

    /**
     * @param start {@link #BLANK}, {@link #LOGIN}, {@link #FORMS_OPEN}, or the file name of a feature to copy
     * @param flow  optional recording whose page objects the steps use; ignored when a feature is copied
     * @return the new file name; its {@code @tag} is the name without {@code .feature}
     */
    public static String create(Path root, String name, String start, String flow, String appTag) throws IOException {
        String title = name == null ? "" : name.strip();
        String slug = title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
        if (slug.isEmpty() || title.contains("\n") || title.contains("\r")) {
            throw new IOException("Give the test a one-line name with letters or digits");
        }
        Path dir = root.resolve(FEATURE_DIR);
        Path target = dir.resolve(slug + ".feature");
        if (Files.exists(target)) {
            throw new IOException("A feature named " + slug + ".feature already exists");
        }
        String from = start == null ? BLANK : start;
        String text = BLANK.equals(from) || LOGIN.equals(from) || FORMS_OPEN.equals(from)
                ? skeleton(title, slug, from, flow, appTag)
                : copy(dir, from, title, slug);
        Files.createDirectories(dir);
        Files.writeString(target, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        return slug + ".feature";
    }

    private static String skeleton(String title, String slug, String start, String flow, String appTag) throws IOException {
        boolean named = flow != null && !flow.isBlank();
        if (named && !flow.matches("[A-Za-z0-9_]+")) {
            throw new IOException("Not a recording name: " + flow);
        }
        String steps = switch (start) {
            case LOGIN -> "    Given the user navigates to the Oracle EBS login page\n"
                    + "    When the user logs in with valid credentials\n"
                    + "    Then the Oracle EBS Home Page should be displayed\n";
            case FORMS_OPEN -> "    Given the Oracle Forms window should be open\n";
            default -> "";
        };
        return "@wip " + appTag + " @" + slug + (named ? " @flow:" + flow : "") + "\nFeature: " + title
                + "\n\n  Scenario: " + title + "\n" + steps;
    }

    private static String copy(Path dir, String source, String title, String slug) throws IOException {
        if (source == null || !source.matches("[A-Za-z0-9_.-]+\\.feature") || !Files.isRegularFile(dir.resolve(source))) {
            throw new IOException("No such feature: " + source);
        }
        List<String> lines = new ArrayList<>(Files.readAllLines(dir.resolve(source), StandardCharsets.UTF_8));
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).strip().startsWith("Feature:")) {
                lines.set(i, "Feature: " + title);
                lines.add(i, "@" + slug);
                return String.join("\n", lines) + "\n";
            }
        }
        throw new IOException(source + " has no Feature: line");
    }

    /** Step wordings defined in the project, with their {@code {string}} and {@code {int}} blanks. */
    public static List<String> steps(Path root) throws IOException {
        Path dir = root.resolve(STEP_DIR);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                Matcher m = ANNOTATION.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (m.find()) {
                    String step = m.group(1).replaceAll("\\\\(.)", "$1");
                    if (!step.startsWith("^")) { // regular expressions have no simple blanks to fill in
                        out.add(step);
                    }
                }
            }
        }
        return out.stream().distinct().sorted().toList();
    }
}
