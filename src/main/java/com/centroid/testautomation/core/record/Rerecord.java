package com.centroid.testautomation.core.record;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Re-record one part of a saved recording. Steps are numbered from 1 as the GUI shows them (see
 * {@link RecordingAnalyzer#steps}). The old range is replaced by the newly recorded events; everything else stays.
 * The previous {@code recording.tsv} is kept as {@code recording.tsv.bak-<time>} so a bad take can be undone.
 */
public final class Rerecord {

    private static final Pattern RANGE = Pattern.compile("(\\d{1,5})(?:-(\\d{1,5}))?");

    private Rerecord() {
    }

    /** @param from first step, 1-based; @param to last step, inclusive */
    public record Range(int from, int to) {
        @Override
        public String toString() {
            return from == to ? Integer.toString(from) : from + "-" + to;
        }
    }

    /** Parses {@code "4"} or {@code "4-7"}. */
    public static Range parse(String text) {
        Matcher m = RANGE.matcher(text == null ? "" : text.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("Steps must look like 4 or 4-7, not '" + text + "'");
        }
        int from = Integer.parseInt(m.group(1));
        int to = m.group(2) == null ? from : Integer.parseInt(m.group(2));
        if (from < 1 || to < from) {
            throw new IllegalArgumentException("Steps must start at 1 and not run backwards: " + text);
        }
        return new Range(from, to);
    }

    /** The raw-event span {first, last} (indexes into {@link Recording#sorted}) covered by the steps in the range. */
    public static int[] eventSpan(List<RecordedEvent> events, Range range) {
        List<RecordingAnalyzer.Step> steps = RecordingAnalyzer.steps(events);
        if (range.to() > steps.size()) {
            throw new IllegalArgumentException("The recording has " + steps.size() + " steps; there is no step " + range.to());
        }
        return new int[] {steps.get(range.from() - 1).first(), steps.get(range.to() - 1).last()};
    }

    /** Splices the new events over the range. Pure; see {@link Recording#replaceRange}. */
    public static List<RecordedEvent> apply(List<RecordedEvent> existing, Range range, List<RecordedEvent> replacement) {
        int[] span = eventSpan(existing, range);
        return Recording.replaceRange(existing, span[0], span[1], replacement);
    }

    private static final Pattern BACKUP = Pattern.compile("recording\\.tsv\\.bak-\\d{8}-\\d{6}(?:-\\d+)?");

    /** Backs up {@code file} next to itself (never overwriting an earlier backup) and returns the backup path. */
    public static Path backup(Path file) throws IOException {
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path bak = file.resolveSibling(file.getFileName() + ".bak-" + stamp);
        for (int n = 2; Files.exists(bak); n++) {
            bak = file.resolveSibling(file.getFileName() + ".bak-" + stamp + "-" + n);
        }
        Files.write(bak, Files.readAllBytes(file));
        return bak;
    }

    /** Backup file names of a recording folder, newest first. */
    public static List<String> listBackups(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (var files = Files.list(folder)) {
            return files.map(p -> p.getFileName().toString()).filter(n -> BACKUP.matcher(n).matches())
                    .sorted(java.util.Comparator.reverseOrder()).toList();
        }
    }

    /**
     * Puts a backup back as the recording. The version being replaced is backed up first, so a restore can itself be
     * undone. Only names returned by {@link #listBackups} are accepted.
     */
    public static void restore(Path folder, String backupName) throws IOException {
        if (!BACKUP.matcher(backupName == null ? "" : backupName).matches()) {
            throw new IllegalArgumentException("Not a backup of this recording: " + backupName);
        }
        Path source = folder.resolve(backupName);
        Path file = folder.resolve("recording.tsv");
        if (!Files.isRegularFile(source)) {
            throw new IllegalArgumentException("No such backup: " + backupName);
        }
        Recording.load("check", source); // refuse a damaged backup before touching the current file
        if (Files.isRegularFile(file)) {
            backup(file);
        }
        Files.write(file, Files.readAllBytes(source));
    }

    /** Writes the spliced recording (after backing up the old one). */
    public static void save(String name, Path file, List<RecordedEvent> merged) throws IOException {
        backup(file);
        new Recording(name, merged).save(file);
    }

    /** One-line text for a step, shown in the GUI step list. Secret values are never shown. */
    public static String describe(Action a) {
        if (a.isForms() && RecordingGenerator.isLauncherWindow(a.window())) {
            return switch (a.type()) {
                case SELECT -> "Accept Java Web Start prompt: " + (a.label().isBlank() ? "button" : a.label());
                case PRESS -> "Java Web Start prompt: press " + a.value();
                default -> describeGeneric(a);
            };
        }
        return describeGeneric(a);
    }

    private static String describeGeneric(Action a) {
        String what = switch (a.type()) {
            case LOGIN -> "Log in";
            case SELECT -> "Click";
            case ENTER -> "Enter";
            case CHOOSE -> "Choose";
            case PRESS -> "Press";
            case OPEN_FORMS -> "Wait for the Forms window (Java prompts accepted)";
            case LOGIC -> a.value();
            case GRID -> switch (a.label()) {
                case GridSteps.ALL -> "Select all lines";
                case GridSteps.TICK -> "Tick line " + a.value();
                case GridSteps.UNTICK -> "Untick line " + a.value();
                case GridSteps.NEW -> "Start a new line at " + a.value();
                default -> "Last line entered";
            };
            case CAPTURE -> "Capture " + (a.label().isBlank() ? "the focused field" : "the " + a.label() + " field") + " as {" + a.value() + "}";
            case TOOL -> "Press the toolbar button";
            case ENTRY -> "Open the list entry";
            case TREE -> Character.toUpperCase(a.value().charAt(0)) + a.value().substring(1) + " the tree entry";
            case CELL -> "open".equals(a.value()) ? "Open the grid cell" : "Select the grid cell";
            case MENU -> "Choose Forms menu " + a.label() + " (key or menu clicks, chosen by OS)";
            case UNMATCHED -> "Click an unnamed Forms control by position";
            case SCROLL -> "Scroll the Forms grid";
            case POINTER -> "Double-click, right-click or drag in Forms by position";
        };
        String target = a.type() == Action.Type.GRID || a.type() == Action.Type.LOGIN || a.type() == Action.Type.CAPTURE || a.type() == Action.Type.LOGIC ? "" : !a.label().isBlank() ? a.label() : "";
        String value = a.type() == Action.Type.GRID || a.type() == Action.Type.LOGIN || a.type() == Action.Type.CAPTURE || a.type() == Action.Type.LOGIC ? "" : a.secret() ? "(secret)" : a.value();
        return (what + " " + target + (value.isBlank() ? "" : " = " + value)).trim()
                + (a.window().isBlank() ? "" : "   [" + a.window() + "]");
    }
}
