package com.centroid.testautomation.core.report;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Keeps a copy of every generated HTML report (index.html, report.css, images/) in a timestamped folder so older
 * runs stay viewable after the next run overwrites {@code target/cucumber-html-reports}. Derived data: lives in the
 * git-ignored {@code .ta-profile/report-history/} and is pruned to the newest {@code keep} entries.
 */
public final class ReportHistory {

    public static final Pattern ID = Pattern.compile("\\d{8}-\\d{6}(-\\d+)?");
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** One archived run. {@code label} is free text (e.g. the tags that were run) and may be empty. */
    public record Entry(String id, boolean passed, String label, String tests) {
    }

    /** Written next to index.html by the report generator: the feature/scenario names of the run. */
    public static final String TESTS_FILE = "tests.txt";

    private ReportHistory() {
    }

    /** Copies the report into {@code historyDir/<timestamp>/} and prunes old entries. Returns the new id. */
    public static String archive(Path reportDir, Path historyDir, boolean passed, String label, int keep) {
        try {
            if (!Files.isRegularFile(reportDir.resolve("index.html"))) {
                return null;
            }
            Files.createDirectories(historyDir);
            String base = LocalDateTime.now().format(FMT);
            String id = base;
            for (int n = 2; Files.exists(historyDir.resolve(id)); n++) {
                id = base + "-" + n;
            }
            Path target = Files.createDirectory(historyDir.resolve(id));
            copyTree(reportDir, target);
            String tests = "";
            if (Files.isRegularFile(reportDir.resolve(TESTS_FILE))) {
                tests = Files.readString(reportDir.resolve(TESTS_FILE), StandardCharsets.UTF_8).replaceAll("[\\r\\n]+", " ").trim();
            }
            String meta = "passed=" + passed + "\nlabel=" + (label == null ? "" : label.replaceAll("[\\r\\n]+", " ")) + "\ntests=" + tests + "\n";
            Files.writeString(target.resolve("meta.properties"), meta, StandardCharsets.UTF_8);
            prune(historyDir, keep);
            return id;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not archive the report to " + historyDir, e);
        }
    }

    /** Archived runs, newest first. */
    public static List<Entry> list(Path historyDir) {
        List<Entry> out = new ArrayList<>();
        for (String id : ids(historyDir)) {
            boolean passed = false;
            String label = "";
            String tests = "";
            try {
                for (String line : Files.readAllLines(historyDir.resolve(id).resolve("meta.properties"), StandardCharsets.UTF_8)) {
                    if (line.startsWith("passed=")) {
                        passed = Boolean.parseBoolean(line.substring(7).trim());
                    } else if (line.startsWith("label=")) {
                        label = line.substring(6).trim();
                    } else if (line.startsWith("tests=")) {
                        tests = line.substring(6).trim();
                    }
                }
            } catch (IOException ignored) {
                // an entry without metadata is still viewable
            }
            out.add(new Entry(id, passed, label, tests));
        }
        return out;
    }

    /**
     * Moves every archived run except the newest {@code keep} into one zip in {@code archiveDir} and removes them from
     * the history. Returns the number of runs archived (0 when there was nothing old enough).
     */
    public static int archiveOld(Path historyDir, Path archiveDir, int keep) {
        List<String> ids = ids(historyDir);
        if (ids.size() <= keep) {
            return 0;
        }
        List<String> old = ids.subList(Math.max(keep, 0), ids.size());
        try {
            Files.createDirectories(archiveDir);
            String base = "reports-" + LocalDateTime.now().format(FMT);
            Path zip = archiveDir.resolve(base + ".zip");
            for (int n = 2; Files.exists(zip); n++) {
                zip = archiveDir.resolve(base + "-" + n + ".zip");
            }
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
                for (String id : old) {
                    Path dir = historyDir.resolve(id);
                    try (Stream<Path> walk = Files.walk(dir)) {
                        for (Path p : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                            out.putNextEntry(new ZipEntry(id + "/" + dir.relativize(p).toString().replace('\\', '/')));
                            Files.copy(p, out);
                            out.closeEntry();
                        }
                    }
                }
            }
            for (String id : old) {
                deleteTree(historyDir.resolve(id));
            }
            return old.size();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not archive old reports to " + archiveDir, e);
        }
    }

    private static List<String> ids(Path historyDir) {
        if (!Files.isDirectory(historyDir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(historyDir)) {
            return s.filter(Files::isDirectory).map(p -> p.getFileName().toString())
                    .filter(n -> ID.matcher(n).matches())
                    .sorted(Comparator.reverseOrder()).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static void prune(Path historyDir, int keep) throws IOException {
        if (keep <= 0) {
            return;
        }
        List<String> ids = ids(historyDir);
        for (int i = keep; i < ids.size(); i++) {
            deleteTree(historyDir.resolve(ids.get(i)));
        }
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                Path dest = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(dest);
                } else {
                    Files.copy(p, dest);
                }
            }
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                Files.deleteIfExists(p);
            }
        }
    }
}
