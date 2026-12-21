package com.centroid.testautomation.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import com.centroid.testautomation.core.Json;

/**
 * Who created what, and when: the project itself, each recording and each feature (test). Kept in one small
 * {@code project-meta.json} next to the pom so it travels with the project and with exports. Items that were created
 * before this file existed fall back to the file's own creation time and show "unknown" as the author.
 */
public final class ProjectMeta {

    public static final String FILE = "project-meta.json";

    /** Dates are ISO-8601 instants; {@code by} is empty when unknown. */
    public record Stamp(String createdAt, String createdBy, String updatedAt, String updatedBy) {
    }

    private final Path projectDir;
    private final Path file;

    public ProjectMeta(Path projectDir) {
        this.projectDir = projectDir;
        this.file = projectDir.resolve(FILE);
    }

    public static String currentUser() {
        String u = System.getProperty("user.name");
        return u == null || u.isBlank() ? "unknown" : u;
    }

    public static String recordingKey(String slug) {
        return "recording:" + slug;
    }

    public static String featureKey(String name) {
        return "feature:" + name;
    }

    /** Stamps an item as created now by the current user (when it has no entry yet) and as updated now. */
    public synchronized void touch(String key) {
        Map<String, Object> all = load();
        items(all).compute(key, (k, old) -> {
            Map<String, Object> m = old == null ? new LinkedHashMap<>() : copy(old);
            String now = Instant.now().toString();
            if (!m.containsKey("createdAt")) {
                m.put("createdAt", now);
                m.put("createdBy", currentUser());
            }
            m.put("updatedAt", now);
            m.put("updatedBy", currentUser());
            return m;
        });
        save(all);
    }

    /** Stores an entry as it was in an export, remembering that it was imported here. */
    public synchronized void put(String key, Stamp s) {
        Map<String, Object> all = load();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("createdAt", s.createdAt());
        m.put("createdBy", s.createdBy());
        m.put("updatedAt", s.updatedAt());
        m.put("updatedBy", s.updatedBy());
        m.put("importedAt", Instant.now().toString());
        m.put("importedBy", currentUser());
        items(all).put(key, m);
        save(all);
    }

    public synchronized void remove(String key) {
        Map<String, Object> all = load();
        if (items(all).remove(key) != null) {
            save(all);
        }
    }

    public synchronized void rename(String from, String to) {
        Map<String, Object> all = load();
        Object m = items(all).remove(from);
        if (m != null) {
            items(all).put(to, m);
            save(all);
        }
    }

    /** The recorded entry, or null when there is none (callers then use {@link #fallback}). */
    public synchronized Stamp get(String key) {
        Object o = items(load()).get(key);
        if (!(o instanceof Map<?, ?> m)) {
            return null;
        }
        return new Stamp(s(m, "createdAt"), s(m, "createdBy"), s(m, "updatedAt"), s(m, "updatedBy"));
    }

    /** The stored stamp, or one built from the file's timestamps when the item predates the metadata file. */
    public Stamp of(String key, Path itemFile) {
        Stamp s = get(key);
        return s != null ? s : fallback(itemFile);
    }

    public static Stamp fallback(Path itemFile) {
        try {
            BasicFileAttributes a = Files.readAttributes(itemFile, BasicFileAttributes.class);
            return new Stamp(a.creationTime().toInstant().toString(), "", a.lastModifiedTime().toInstant().toString(), "");
        } catch (IOException e) {
            return new Stamp("", "", "", "");
        }
    }

    /** The project's own stamp: written the first time it is asked for, so it is stable from then on. */
    public synchronized Stamp project() {
        Map<String, Object> all = load();
        Object o = all.get("project");
        if (o instanceof Map<?, ?> m && !s(m, "createdAt").isEmpty()) {
            return new Stamp(s(m, "createdAt"), s(m, "createdBy"), s(m, "updatedAt"), s(m, "updatedBy"));
        }
        Stamp f = fallback(projectDir.resolve("pom.xml"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("createdAt", f.createdAt().isEmpty() ? Instant.now().toString() : f.createdAt());
        m.put("createdBy", currentUser());
        all.put("project", m);
        save(all);
        return new Stamp(s(m, "createdAt"), s(m, "createdBy"), "", "");
    }

    // ------------------------------------------------------------------ storage

    @SuppressWarnings("unchecked")
    private Map<String, Object> load() {
        try {
            if (Files.isRegularFile(file)) {
                Object o = new Json().toType(Files.readString(file, StandardCharsets.UTF_8), Object.class);
                if (o instanceof Map<?, ?> m) {
                    return new LinkedHashMap<>((Map<String, Object>) m);
                }
            }
        } catch (RuntimeException | IOException e) {
            // a damaged file must not stop the GUI: start again (the items fall back to file dates)
        }
        return new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> items(Map<String, Object> all) {
        Object o = all.get("items");
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) m);
            all.put("items", copy);
            return copy;
        }
        Map<String, Object> fresh = new LinkedHashMap<>();
        all.put("items", fresh);
        return fresh;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> copy(Object o) {
        return new LinkedHashMap<>((Map<String, Object>) o);
    }

    private static String s(Map<?, ?> m, String k) {
        Object v = m.get(k);
        return v == null ? "" : v.toString();
    }

    private void save(Map<String, Object> all) {
        try {
            Files.writeString(file, new Json().toJson(all), StandardCharsets.UTF_8);
        } catch (IOException e) {
            // metadata is informational: never fail a recording or a promote because it could not be written
        }
    }
}
