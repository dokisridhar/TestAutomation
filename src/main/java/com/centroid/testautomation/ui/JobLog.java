package com.centroid.testautomation.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Bounded, numbered log lines of the current job so the page can ask "everything after line N". With a file, the
 * lines also survive a restart of the GUI: they are appended as they arrive and reloaded at start-up.
 */
public final class JobLog {

    private final int capacity;
    private final Path file;
    private final Deque<String> lines = new ArrayDeque<>();
    private long nextSeq;

    public JobLog(int capacity) {
        this(capacity, null);
    }

    public JobLog(int capacity, Path file) {
        this.capacity = capacity;
        this.file = file;
        reload();
    }

    public synchronized void add(String line) {
        String single = line.replace('\r', ' ').replace('\n', ' ');
        if (lines.size() == capacity) {
            lines.removeFirst();
        }
        lines.addLast(single);
        nextSeq++;
        write(single + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public synchronized void clear() {
        lines.clear();
        nextSeq = 0;
        write("", StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    /** Sequence number to pass next time; lines older than the buffer are simply gone. */
    public synchronized long nextSeq() {
        return nextSeq;
    }

    public synchronized List<String> since(long seq) {
        long firstSeq = nextSeq - lines.size();
        long skip = Math.max(0, seq - firstSeq);
        List<String> out = new ArrayList<>();
        long i = 0;
        for (String l : lines) {
            if (i++ >= skip) {
                out.add(l);
            }
        }
        return out;
    }

    private void reload() {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            for (String l : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (lines.size() == capacity) {
                    lines.removeFirst();
                }
                lines.addLast(l);
                nextSeq++;
            }
        } catch (IOException e) {
            lines.clear();
            nextSeq = 0;
        }
    }

    private void write(String text, StandardOpenOption... options) {
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8, options);
        } catch (IOException e) {
            // the in-memory log still works; persistence is a convenience
        }
    }
}
