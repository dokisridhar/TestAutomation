package com.centroid.testautomation.core.record;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A project feature used as the setup of a recording, written {@code name.feature} or {@code name.feature@N} (only the
 * first N steps). It is run by Cucumber inside the recorder's own process, so the browser and the Forms applet it
 * leaves open are the ones recorded. Only a feature with a single plain scenario is accepted.
 */
public final class FeatureSetup {

    /** System property: the scenario hooks leave the browser, Forms and captured values as they are. */
    public static final String KEEP_SESSION = "ta.keep.session";

    private static final Pattern ENTRY = Pattern.compile("([A-Za-z0-9_.-]+\\.feature)(?:@(\\d{1,5}))?");
    private static final Pattern STEP = Pattern.compile("\\s*(Given|When|Then|And|But|\\*)\\s.*");

    private FeatureSetup() {
    }

    public static boolean isFeature(String entry) {
        return entry != null && ENTRY.matcher(entry).matches();
    }

    /** The features folder that sits beside the recordings folder of a project. */
    public static Path folder(Path recordingsDir) {
        return recordingsDir.resolveSibling("src/test/resources/features");
    }

    /**
     * The feature's text, cut after step N when the entry asks for that.
     *
     * @throws IllegalArgumentException when the file is missing, is not a single scenario, or has fewer than N steps
     */
    public static String content(Path features, String entry) {
        Matcher m = ENTRY.matcher(entry);
        if (!m.matches()) {
            throw new IllegalArgumentException("Not a feature: '" + entry + "'");
        }
        Path file = features.resolve(m.group(1));
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("No such feature to run first: '" + m.group(1) + "'");
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
        long scenarios = lines.stream().map(String::strip).filter(l -> l.startsWith("Scenario:") || l.startsWith("Example:")).count();
        if (scenarios != 1 || lines.stream().map(String::strip).anyMatch(l -> l.startsWith("Scenario Outline") || l.startsWith("Scenario Template"))) {
            throw new IllegalArgumentException("'" + m.group(1) + "' must have exactly one plain scenario to be run first");
        }
        if (m.group(2) == null) {
            return String.join("\n", lines) + "\n";
        }
        int wanted = Integer.parseInt(m.group(2));
        int total = steps(String.join("\n", lines)).size();
        if (wanted < 1 || wanted > total) {
            throw new IllegalArgumentException("'" + m.group(1) + "' has " + total + " steps; cannot stop after step " + wanted);
        }
        List<String> out = new ArrayList<>();
        int n = 0;
        for (String line : lines) {
            if (STEP.matcher(line).matches() && ++n > wanted) {
                break;
            }
            out.add(line);
        }
        return String.join("\n", out) + "\n";
    }

    /** The step lines, background first, each with the data table that follows it. */
    public static List<String> steps(String content) {
        List<String> out = new ArrayList<>();
        for (String line : content.split("\n")) {
            if (STEP.matcher(line).matches()) {
                out.add(line.strip());
            } else if (!out.isEmpty() && line.strip().startsWith("|")) {
                out.set(out.size() - 1, out.get(out.size() - 1) + "\n      " + line.strip());
            }
        }
        return out;
    }

    /** The {@code @flow:} name of the feature, or an empty string. */
    public static String flow(String content) {
        Matcher m = Pattern.compile("(?m)^\\s*@.*?@flow:(\\S+)|^\\s*@flow:(\\S+)").matcher(content);
        return !m.find() ? "" : m.group(1) != null ? m.group(1) : m.group(2);
    }

    /** Runs the feature in this process and leaves the session open. */
    public static void run(Path features, String entry) throws IOException {
        Path copy = Path.of("target", "setup", entry.replaceAll("@.*", ""));
        Files.createDirectories(copy.getParent());
        Files.writeString(copy, content(features, entry));
        System.setProperty(KEEP_SESSION, "true");
        System.setProperty("reuse.oaf.session", "true");
        System.setProperty("reuse.forms.session", "true");
        System.setProperty("playback.indicator.enabled", "false");
        String[] args = {"--glue", "com.centroid.testautomation.stepdefs",
                "--plugin", "com.centroid.testautomation.runners.StepProgressPlugin", copy.toString()};
        Object status;
        try {
            // Cucumber and the step definitions are on the test classpath, which this main source cannot compile against
            status = Class.forName("io.cucumber.core.cli.Main").getMethod("run", String[].class, ClassLoader.class)
                    .invoke(null, args, Thread.currentThread().getContextClassLoader());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot run the feature '" + entry + "': " + e, e);
        } finally {
            System.clearProperty(KEEP_SESSION);
        }
        if (((Number) status).intValue() != 0) {
            throw new IllegalStateException("The feature '" + entry + "' failed, so recording did not start. "
                    + "The failing step is in the log above.");
        }
    }
}
