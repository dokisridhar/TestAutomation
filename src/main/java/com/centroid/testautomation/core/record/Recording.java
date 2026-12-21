package com.centroid.testautomation.core.record;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** A saved recording: tab-separated lines under a version header. Secret values are already masked when saved. */
public final class Recording {

    private static final String HEADER = "#ebs-recording v1";

    private final String name;
    private final List<RecordedEvent> events;

    public Recording(String name, List<RecordedEvent> events) {
        this.name = name;
        this.events = List.copyOf(events);
    }

    public String name() {
        return name;
    }

    public List<RecordedEvent> events() {
        return events;
    }

    public void save(Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.write(file, List.of(HEADER), StandardCharsets.UTF_8);
        append(file, events);
    }

    /**
     * Appends events to a recording file (creating it with its header if needed). The recorder calls this while it
     * records, so a crash loses at most the last poll. Secrets never reach the disk: a masked event keeps only a star.
     */
    public static void append(Path file, List<RecordedEvent> events) throws IOException {
        if (!Files.exists(file)) {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.write(file, List.of(HEADER), StandardCharsets.UTF_8);
        }
        if (events.isEmpty()) {
            return;
        }
        List<String> lines = new ArrayList<>();
        for (RecordedEvent e : events) {
            String value = e.isSecret() && !e.value().isEmpty() ? "*" : e.value();
            lines.add(String.join("\t", Long.toString(e.ts()), clean(e.source()), clean(e.type()), clean(e.kind()),
                    clean(e.window()), clean(e.label()), clean(value), clean(e.locator()),
                    e.isSecret() ? "" : clean(e.shot())));
        }
        Files.write(file, lines, StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
    }

    public static Recording load(String name, Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        if (lines.isEmpty() || !HEADER.equals(lines.get(0))) {
            throw new IOException("Not an ebs recording (missing '" + HEADER + "' header): " + file);
        }
        List<RecordedEvent> events = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] c = line.split("\t", -1);
            if (c.length < 8) {
                continue;
            }
            try {
                events.add(new RecordedEvent(Long.parseLong(c[0]), c[1], c[2], c[3], c[4], c[5], c[6], c[7], c.length > 8 ? c[8] : ""));
            } catch (NumberFormatException e) {
                // skip a damaged line
            }
        }
        return new Recording(name, events);
    }

    /** Events in time order (the order {@link RecordingAnalyzer} works in, so step spans index into this list). */
    public static List<RecordedEvent> sorted(List<RecordedEvent> events) {
        List<RecordedEvent> out = new ArrayList<>(events);
        out.sort(java.util.Comparator.comparingLong(RecordedEvent::ts));
        return out;
    }

    /**
     * Replaces events {@code first..last} (inclusive, indexes into {@link #sorted}) with newly recorded ones. The new
     * events are moved to sit right after the event before the range, and later events are moved on if they would
     * otherwise overlap, so time order (which the analyzer relies on) is kept. An empty replacement deletes the range.
     */
    public static List<RecordedEvent> replaceRange(List<RecordedEvent> existing, int first, int last,
                                                   List<RecordedEvent> replacement) {
        List<RecordedEvent> all = sorted(existing);
        if (first < 0 || last < first || last >= all.size()) {
            throw new IllegalArgumentException("Event range " + first + ".." + last + " is outside the recording (0.."
                    + (all.size() - 1) + ")");
        }
        List<RecordedEvent> out = new ArrayList<>(all.subList(0, first));
        List<RecordedEvent> tail = all.subList(last + 1, all.size());
        long lastTs = first > 0 ? all.get(first - 1).ts() : 0;
        List<RecordedEvent> fresh = sorted(replacement);
        if (!fresh.isEmpty()) {
            long delta = first > 0 ? lastTs + 1000 - fresh.get(0).ts() : 0;
            for (RecordedEvent e : fresh) {
                out.add(e.withTs(e.ts() + delta));
            }
            lastTs = out.get(out.size() - 1).ts();
        }
        long shift = tail.isEmpty() ? 0 : Math.max(0, lastTs + 1000 - tail.get(0).ts());
        for (RecordedEvent e : tail) {
            out.add(shift == 0 ? e : e.withTs(e.ts() + shift));
        }
        return out;
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }
}
