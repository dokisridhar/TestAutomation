package com.centroid.testautomation.core.learn;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.centroid.testautomation.core.learn.LearnedEntry.State;

/**
 * Persistent knowledge the framework discovers about the client and the UI (AGENTS.md rule 12).
 *
 * <p>Entries are keyed by {@code fingerprint|category|key}. A different fingerprint (new JRE, new Forms
 * version...) simply never matches old entries, so they are set aside rather than deleted. Writes are atomic
 * (temp file + move). Never store secrets or field values here.
 */
public final class LearningStore {

    private static final Logger LOG = LoggerFactory.getLogger(LearningStore.class);

    private final Path file;
    private final String fingerprint;
    private final TreeMap<String, LearnedEntry> entries = new TreeMap<>();

    public LearningStore(Path file, String fingerprint) {
        this.file = file;
        this.fingerprint = fingerprint;
        load();
    }

    private String k(String category, String key) {
        return fingerprint + "|" + category + "|" + key;
    }

    public synchronized Optional<LearnedEntry> get(String category, String key) {
        return Optional.ofNullable(entries.get(k(category, key)));
    }

    /** Usable value: present and not suspect. */
    public synchronized Optional<String> usable(String category, String key) {
        return get(category, key).filter(e -> e.state() != State.SUSPECT).map(LearnedEntry::value);
    }

    /**
     * Records a value. Rules: a confirmed entry is never replaced by a heuristic one; a different value
     * replaces a suspect or heuristic one; the same value keeps its state and bumps hits.
     *
     * @return true if the store changed in a way that can alter behaviour (new or changed value/state)
     */
    public synchronized boolean record(String category, String key, String value, State state) {
        String id = k(category, key);
        String today = LocalDate.now().toString();
        LearnedEntry old = entries.get(id);
        if (old == null) {
            entries.put(id, new LearnedEntry(value, state, 1, today, today));
            save();
            return true;
        }
        if (old.state() == State.CONFIRMED && state != State.CONFIRMED && !old.value().equals(value)) {
            return false;
        }
        boolean same = old.value().equals(value);
        State next = same && old.state() == State.CONFIRMED ? State.CONFIRMED
                : same && state == State.HEURISTIC && old.state() != State.SUSPECT ? old.state() : state;
        boolean changed = !same || next != old.state();
        entries.put(id, new LearnedEntry(value, next, old.hits() + 1, old.firstSeen(), today));
        save();
        return changed;
    }

    /** A learned value led to a successful interaction. */
    public synchronized void confirm(String category, String key) {
        get(category, key).ifPresent(e -> record(category, key, e.value(), State.CONFIRMED));
    }

    /** A learned value led to a failure; the next run must try something else. */
    public synchronized void markSuspect(String category, String key) {
        get(category, key).ifPresent(e -> {
            if (e.state() != State.SUSPECT) {
                entries.put(k(category, key),
                        new LearnedEntry(e.value(), State.SUSPECT, e.hits(), e.firstSeen(), LocalDate.now().toString()));
                save();
            }
        });
    }

    public synchronized int size() {
        return entries.size();
    }

    /** One entry of the current fingerprint, for display (GUI) and reporting. */
    public record View(String category, String key, LearnedEntry entry) {
    }

    /** Entries that belong to the current fingerprint, sorted by category then key. */
    public synchronized java.util.List<View> view() {
        String prefix = fingerprint + "|";
        java.util.List<View> out = new java.util.ArrayList<>();
        entries.forEach((name, e) -> {
            if (name.startsWith(prefix)) {
                String rest = name.substring(prefix.length());
                int bar = rest.indexOf('|');
                if (bar > 0) {
                    out.add(new View(rest.substring(0, bar), rest.substring(bar + 1), e));
                }
            }
        });
        return out;
    }

    /** Removes one learned entry so the framework relearns it on the next run. */
    public synchronized boolean forget(String category, String key) {
        boolean removed = entries.remove(k(category, key)) != null;
        if (removed) {
            save();
        }
        return removed;
    }

    public String fingerprint() {
        return fingerprint;
    }

    private void load() {
        if (!Files.isRegularFile(file)) {
            return;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        } catch (IOException e) {
            LOG.warn("Cannot read learning store {}: {} (starting empty)", file, e.getMessage());
            return;
        }
        for (String name : p.stringPropertyNames()) {
            try {
                entries.put(name, LearnedEntry.decode(p.getProperty(name)));
            } catch (RuntimeException e) {
                LOG.warn("Skipping unreadable learned entry '{}': {}", name, e.getMessage());
            }
        }
    }

    private void save() {
        Properties p = new Properties();
        entries.forEach((name, e) -> p.setProperty(name, e.encode()));
        try {
            Path dir = file.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "learned", ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp)) {
                p.store(out, "Auto-discovered knowledge - do not edit, do not commit");
            }
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOG.warn("Cannot save learning store {}: {}", file, e.getMessage());
        }
    }
}
