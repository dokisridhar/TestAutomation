package com.centroid.testautomation.ui;

import com.centroid.testautomation.core.record.NameUtil;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import com.centroid.testautomation.core.Json;

/**
 * Export and import of recordings, features (tests) and whole projects as one zip file.
 *
 * <p>A zip holds data only: {@code recordings/<name>/} (recording, screenshots), {@code features/*.feature}, the
 * Forms anchor images, and {@code manifest.json} with the author and dates. Settings, connections and passwords
 * ({@code config.local.properties}), the trash and the learned knowledge are never exported. Import checks every entry
 * name, so a zip cannot write outside the three folders it is allowed to fill, and it never replaces anything unless
 * asked (the old item then goes to the trash folder).
 */
public final class ProjectArchive {

    static final long MAX_UNPACKED = 1L << 30; // 1 GiB, against zip bombs
    private static final Pattern FEATURE = Pattern.compile("[A-Za-z0-9_.-]+\\.feature");
    private static final Pattern PLAIN = Pattern.compile("[A-Za-z0-9_. -]+");

    public record Result(List<String> imported, List<String> skipped) {
    }

    private final Path projectDir;
    private final ProjectMeta meta;

    public ProjectArchive(Path projectDir, ProjectMeta meta) {
        this.projectDir = projectDir;
        this.meta = meta;
    }

    private Path recordings() {
        return projectDir.resolve("recordings");
    }

    private Path features() {
        return projectDir.resolve("src/test/resources/features");
    }

    private Path anchors() {
        return projectDir.resolve("src/test/resources/images/forms");
    }

    // ------------------------------------------------------------------ export

    public void exportRecording(String slug, OutputStream out) throws IOException {
        String name = NameUtil.slug(slug);
        if (!Files.isRegularFile(recordings().resolve(name).resolve("recording.tsv"))) {
            throw new IllegalArgumentException("No such recording: " + slug);
        }
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            addRecording(zip, name);
            manifest(zip, "recording", List.of(ProjectMeta.recordingKey(name)));
        }
    }

    public void exportFeature(String file, OutputStream out) throws IOException {
        if (file == null || !FEATURE.matcher(file).matches() || !Files.isRegularFile(features().resolve(file))) {
            throw new IllegalArgumentException("No such feature: " + file);
        }
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            addFile(zip, "features/" + file, features().resolve(file));
            manifest(zip, "feature", List.of(ProjectMeta.featureKey(file)));
        }
    }

    public void exportProject(OutputStream out) throws IOException {
        List<String> keys = new ArrayList<>();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (RecordingCatalog.Entry r : RecordingCatalog.list(recordings())) {
                addRecording(zip, r.slug());
                keys.add(ProjectMeta.recordingKey(r.slug()));
            }
            if (Files.isDirectory(features())) {
                try (Stream<Path> s = Files.list(features())) {
                    for (Path f : (Iterable<Path>) s.filter(p -> FEATURE.matcher(p.getFileName().toString()).matches()).sorted()::iterator) {
                        addFile(zip, "features/" + f.getFileName(), f);
                        keys.add(ProjectMeta.featureKey(f.getFileName().toString()));
                    }
                }
            }
            if (Files.isDirectory(anchors())) {
                try (Stream<Path> s = Files.walk(anchors())) {
                    for (Path f : (Iterable<Path>) s.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".png")).sorted()::iterator) {
                        addFile(zip, "anchors/" + anchors().relativize(f).toString().replace('\\', '/'), f);
                    }
                }
            }
            manifest(zip, "project", keys);
        }
    }

    private void addRecording(ZipOutputStream zip, String slug) throws IOException {
        Path dir = recordings().resolve(slug);
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path f : (Iterable<Path>) s.filter(Files::isRegularFile).sorted()::iterator) {
                String rel = dir.relativize(f).toString().replace('\\', '/');
                if (rel.contains(".bak-") || rel.startsWith("draft/") || rel.startsWith("replaced-")) {
                    continue; // working copies and backups stay where they are
                }
                addFile(zip, "recordings/" + slug + "/" + rel, f);
            }
        }
    }

    private static void addFile(ZipOutputStream zip, String name, Path file) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        Files.copy(file, zip);
        zip.closeEntry();
    }

    private void manifest(ZipOutputStream zip, String kind, List<String> keys) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("format", 1);
        m.put("kind", kind);
        m.put("exportedAt", Instant.now().toString());
        m.put("exportedBy", ProjectMeta.currentUser());
        ProjectMeta.Stamp project = meta.project();
        m.put("project", Map.of("createdAt", project.createdAt(), "createdBy", project.createdBy()));
        Map<String, Object> items = new LinkedHashMap<>();
        for (String key : keys) {
            ProjectMeta.Stamp s = meta.get(key);
            if (s != null) {
                items.put(key, Map.of("createdAt", s.createdAt(), "createdBy", s.createdBy(),
                        "updatedAt", s.updatedAt(), "updatedBy", s.updatedBy()));
            }
        }
        m.put("items", items);
        zip.putNextEntry(new ZipEntry("manifest.json"));
        zip.write(new Json().toJson(m).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    // ------------------------------------------------------------------ import

    /** @param overwrite replace items that already exist (the old ones go to the trash) instead of skipping them */
    @SuppressWarnings("unchecked")
    public Result importZip(InputStream in, boolean overwrite) throws IOException {
        Path stage = Files.createTempDirectory("ta-import-");
        try {
            Map<String, Object> items = unpack(in, stage);
            List<String> imported = new ArrayList<>();
            List<String> skipped = new ArrayList<>();
            Path stagedRec = stage.resolve("recordings");
            if (Files.isDirectory(stagedRec)) {
                try (Stream<Path> s = Files.list(stagedRec)) {
                    for (Path d : (Iterable<Path>) s.filter(Files::isDirectory).sorted()::iterator) {
                        String slug = d.getFileName().toString();
                        if (!Files.isRegularFile(d.resolve("recording.tsv"))) {
                            skipped.add("recording " + slug + " (no recording.tsv)");
                        } else if (place(d, recordings().resolve(slug), overwrite, "recording-" + slug)) {
                            stamp(items, ProjectMeta.recordingKey(slug));
                            imported.add("recording " + slug);
                        } else {
                            skipped.add("recording " + slug + " (already exists)");
                        }
                    }
                }
            }
            Path stagedFeat = stage.resolve("features");
            if (Files.isDirectory(stagedFeat)) {
                try (Stream<Path> s = Files.list(stagedFeat)) {
                    for (Path f : (Iterable<Path>) s.sorted()::iterator) {
                        String name = f.getFileName().toString();
                        if (place(f, features().resolve(name), overwrite, name)) {
                            stamp(items, ProjectMeta.featureKey(name));
                            imported.add("test " + name);
                        } else {
                            skipped.add("test " + name + " (already exists)");
                        }
                    }
                }
            }
            Path stagedAnchors = stage.resolve("anchors");
            if (Files.isDirectory(stagedAnchors)) {
                int copied = 0;
                try (Stream<Path> s = Files.walk(stagedAnchors)) {
                    for (Path f : (Iterable<Path>) s.filter(Files::isRegularFile)::iterator) {
                        Path target = anchors().resolve(stagedAnchors.relativize(f).toString());
                        if (Files.exists(target) && !overwrite) {
                            continue;
                        }
                        Files.createDirectories(target.getParent());
                        Files.copy(f, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        copied++;
                    }
                }
                if (copied > 0) {
                    imported.add(copied + " Forms anchor image(s)");
                }
            }
            if (imported.isEmpty() && skipped.isEmpty()) {
                throw new IllegalArgumentException("The zip has no recordings or tests in it");
            }
            return new Result(imported, skipped);
        } finally {
            deleteTree(stage);
        }
    }

    /** Unpacks into the staging folder, accepting only the known folders, plain names and a size limit. Returns manifest items. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> unpack(InputStream in, Path stage) throws IOException {
        Map<String, Object> items = Map.of();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(in)) {
            for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                if (e.isDirectory()) {
                    continue;
                }
                String name = e.getName().replace('\\', '/');
                if (name.equals("manifest.json")) {
                    byte[] raw = zip.readNBytes(1 << 20);
                    Object o = new Json().toType(new String(raw, StandardCharsets.UTF_8), Object.class);
                    if (o instanceof Map<?, ?> m && m.get("items") instanceof Map<?, ?> it) {
                        items = (Map<String, Object>) it;
                    }
                    continue;
                }
                if (!allowed(name)) {
                    throw new IllegalArgumentException("Not a project export: unexpected entry '" + name + "'");
                }
                Path target = stage.resolve(name).normalize();
                if (!target.startsWith(stage)) {
                    throw new IllegalArgumentException("Unsafe path in zip: " + name);
                }
                Files.createDirectories(target.getParent());
                try (OutputStream out = Files.newOutputStream(target)) {
                    byte[] buf = new byte[16384];
                    for (int n; (n = zip.read(buf)) > 0; ) {
                        total += n;
                        if (total > MAX_UNPACKED) {
                            throw new IllegalArgumentException("The zip unpacks to more than 1 GB; refusing it");
                        }
                        out.write(buf, 0, n);
                    }
                }
            }
        }
        return items;
    }

    static boolean allowed(String name) {
        String[] p = name.split("/");
        for (String part : p) {
            if (part.isEmpty() || part.equals(".") || part.equals("..") || !PLAIN.matcher(part).matches()) {
                return false;
            }
        }
        String file = p[p.length - 1];
        return switch (p[0]) {
            case "recordings" -> p.length >= 3 && NameUtil.slug(p[1]).equals(p[1])
                    && (p.length == 3 ? file.equals("recording.tsv") : p.length == 4 && p[2].equals("shots") && file.endsWith(".png"));
            case "features" -> p.length == 2 && FEATURE.matcher(file).matches();
            case "anchors" -> p.length >= 2 && file.endsWith(".png");
            default -> false;
        };
    }

    private boolean place(Path from, Path to, boolean overwrite, String trashName) throws IOException {
        if (Files.exists(to)) {
            if (!overwrite) {
                return false;
            }
            Path trash = projectDir.resolve(".ta-profile/trash");
            Files.createDirectories(trash);
            Files.move(to, trash.resolve(java.time.LocalDateTime.now().format(
                    java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-replaced-" + trashName));
        }
        Files.createDirectories(to.getParent());
        Files.move(from, to);
        return true;
    }

    @SuppressWarnings("unchecked")
    private void stamp(Map<String, Object> items, String key) {
        Object o = items.get(key);
        if (o instanceof Map<?, ?> m) {
            meta.put(key, new ProjectMeta.Stamp(str(m, "createdAt"), str(m, "createdBy"), str(m, "updatedAt"), str(m, "updatedBy")));
        } else {
            meta.put(key, new ProjectMeta.Stamp(Instant.now().toString(), "", Instant.now().toString(), ""));
        }
    }

    private static String str(Map<?, ?> m, String k) {
        Object v = m.get(k);
        return v == null ? "" : v.toString();
    }

    private static void deleteTree(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) s.sorted(java.util.Comparator.reverseOrder())::iterator) {
                Files.deleteIfExists(p);
            }
        }
    }
}
