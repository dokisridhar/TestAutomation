package com.centroid.testautomation.core.learn;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Append-only list of the learned changes made during one attempt ({@code category|key=value}, never secrets).
 * The test JVM writes it, the run orchestrator reads it after the attempt to decide whether a rerun can help.
 */
public final class ChangeJournal {

    private static final Logger LOG = LoggerFactory.getLogger(ChangeJournal.class);

    private final Path file;

    public ChangeJournal(Path file) {
        this.file = file;
    }

    public synchronized void note(String changeId) {
        if (changeId == null || changeId.isBlank()) {
            return;
        }
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, changeId.replace('\n', ' ') + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            LOG.warn("Cannot write change journal {}: {}", file, e.getMessage());
        }
    }

    /** Distinct change ids in the order they were learned; empty when the file does not exist. */
    public synchronized Set<String> read() {
        Set<String> out = new LinkedHashSet<>();
        if (Files.isRegularFile(file)) {
            try {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                lines.stream().map(String::trim).filter(l -> !l.isEmpty()).forEach(out::add);
            } catch (IOException e) {
                LOG.warn("Cannot read change journal {}: {}", file, e.getMessage());
            }
        }
        return out;
    }

    public synchronized void clear() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.warn("Cannot clear change journal {}: {}", file, e.getMessage());
        }
    }
}
