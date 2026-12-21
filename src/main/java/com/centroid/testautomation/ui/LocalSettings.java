package com.centroid.testautomation.ui;

import com.centroid.testautomation.core.config.AppProfile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.io.StringReader;

/**
 * Reads and writes the person's own connection settings in the git-ignored {@code config.local.properties}.
 * The password is write-only: it can be set but is never read back or shown (AGENTS.md rule 8).
 */
public final class LocalSettings {

    public static final String APP = "app.id";

    private final Path file;

    public LocalSettings(Path file) {
        this.file = file;
    }

    public record View(String url, String username, boolean passwordSet) {
    }

    /** Per-application key, for example {@code app.fusion.base.url}. */
    static String key(String appId, String name) {
        return "app." + appId + "." + name;
    }

    /** The application chosen in {@code config.local.properties}; {@code ebs} when none was chosen. */
    public String selectedApp() throws IOException {
        return load().getProperty(APP, AppProfile.DEFAULT_ID).trim();
    }

    /** Remembers the chosen application. The id must belong to a known profile. */
    public void selectApp(String appId) throws IOException {
        if (!AppProfile.available().contains(appId)) {
            throw new IllegalArgumentException("Unknown application '" + appId + "'. Available: " + AppProfile.available());
        }
        write(List.<String[]>of(new String[] {APP, appId}), List.of());
    }

    /** The settings of one application. Only {@code ebs} also reads the legacy {@code ebs.*} keys. */
    public View view(String appId) throws IOException {
        Properties p = load();
        boolean legacy = AppProfile.DEFAULT_ID.equals(appId);
        return new View(value(p, appId, "base.url", legacy), value(p, appId, "username", legacy),
                !value(p, appId, "password", legacy).isBlank());
    }

    private static String value(Properties p, String appId, String name, boolean legacy) {
        String v = p.getProperty(key(appId, name));
        if ((v == null || v.isBlank()) && legacy) {
            v = p.getProperty("ebs." + name);
        }
        return v == null ? "" : v;
    }

    /** Null or blank values leave the existing setting alone. Values with line breaks are rejected. */
    public void update(String appId, String url, String username, String password) throws IOException {
        if (!AppProfile.isValidId(appId)) {
            throw new IllegalArgumentException("Invalid application id");
        }
        List<String[]> changes = new ArrayList<>();
        add(changes, key(appId, "base.url"), url);
        add(changes, key(appId, "username"), username);
        add(changes, key(appId, "password"), password);
        List<String> obsolete = new ArrayList<>();
        if (AppProfile.DEFAULT_ID.equals(appId)) { // migrate legacy ebs.* lines to the per-application keys
            for (String name : List.of("base.url", "username", "password")) {
                obsolete.add("ebs." + name);
            }
        }
        write(changes, obsolete);
    }

    // ---- Named connections (menu "Connections") -------------------------------------------------------------
    // Stored as conn.<id>.name / .type / .base.url / .username / .password plus conn.active. Activating a connection
    // copies it into the per-application keys (app.id, app.<type>.*) that the framework and the test processes read,
    // so no other code needs to know that connections exist.

    public static final String ACTIVE = "conn.active";
    private static final String IMPORTED = "conn.imported";

    public record Connection(String id, String name, String type, String url, String username, boolean passwordSet,
                             boolean active) {
    }

    /** All saved connections. On first use, connections already configured per application are imported. */
    public synchronized List<Connection> connections() throws IOException {
        Properties first = load();
        if (!first.containsKey(IMPORTED)) { // once only, so a deleted connection does not come back
            importExisting(first);
        }
        final Properties p = load();
        String active = p.getProperty(ACTIVE, "").trim();
        List<Connection> out = new ArrayList<>();
        p.stringPropertyNames().stream().filter(k -> k.startsWith("conn.") && k.endsWith(".type")).sorted().forEach(k -> {
            String id = k.substring("conn.".length(), k.length() - ".type".length());
            out.add(new Connection(id, p.getProperty("conn." + id + ".name", id), p.getProperty(k).trim(),
                    p.getProperty("conn." + id + ".base.url", ""), p.getProperty("conn." + id + ".username", ""),
                    !p.getProperty("conn." + id + ".password", "").isBlank(), id.equals(active)));
        });
        return out;
    }

    private void importExisting(Properties p) throws IOException {
        java.util.Map<String, String> add = new java.util.LinkedHashMap<>();
        String selected = p.getProperty(APP, AppProfile.DEFAULT_ID).trim();
        for (String type : AppProfile.available()) {
            boolean legacy = AppProfile.DEFAULT_ID.equals(type);
            String url = value(p, type, "base.url", legacy);
            if (url.isBlank()) {
                continue;
            }
            add.put("conn." + type + ".type", type);
            add.put("conn." + type + ".name", AppProfile.load(type).displayName());
            add.put("conn." + type + ".base.url", url);
            add.put("conn." + type + ".username", value(p, type, "username", legacy));
            String pw = value(p, type, "password", legacy);
            if (!pw.isBlank()) {
                add.put("conn." + type + ".password", pw);
            }
            if (type.equals(selected)) {
                add.put(ACTIVE, type);
            }
        }
        add.put(IMPORTED, "true");
        setOverrides(add);
    }

    /** Creates or updates a connection. Blank url/username/password keep the stored value; the id is derived from the name for new ones. */
    public synchronized String saveConnection(String id, String name, String type, String url, String username, String password) throws IOException {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Give the connection a name");
        }
        if (type == null || !AppProfile.available().contains(type)) {
            throw new IllegalArgumentException("Unknown application type '" + type + "'. Available: " + AppProfile.available());
        }
        connections(); // makes sure existing settings were imported first
        String cid = id == null ? "" : id.trim();
        if (cid.isEmpty()) {
            String base = name.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
            if (base.isEmpty() || !Character.isLetter(base.charAt(0))) {
                base = "c-" + base;
            }
            base = base.length() > 30 ? base.substring(0, 30) : base;
            java.util.Set<String> taken = new java.util.HashSet<>();
            connections().forEach(c -> taken.add(c.id()));
            cid = base;
            for (int i = 2; taken.contains(cid); i++) {
                cid = base + "-" + i;
            }
        } else if (!AppProfile.isValidId(cid)) {
            throw new IllegalArgumentException("Invalid connection id");
        }
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("conn." + cid + ".name", name.trim());
        m.put("conn." + cid + ".type", type);
        if (url != null && !url.isBlank()) {
            m.put("conn." + cid + ".base.url", url.trim());
        }
        if (username != null && !username.isBlank()) {
            m.put("conn." + cid + ".username", username.trim());
        }
        if (password != null && !password.isBlank()) {
            m.put("conn." + cid + ".password", password);
        }
        setOverrides(m);
        return cid;
    }

    public synchronized void deleteConnection(String id) throws IOException {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        for (String n : List.of("name", "type", "base.url", "username", "password")) {
            m.put("conn." + id + "." + n, null);
        }
        if (id.equals(load().getProperty(ACTIVE, "").trim())) {
            m.put(ACTIVE, null);
        }
        setOverrides(m);
    }

    /** Makes a connection the one the framework uses: sets the application type and its address and credentials. */
    public synchronized Connection activate(String id) throws IOException {
        Connection c = connections().stream().filter(x -> x.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown connection '" + id + "'"));
        Properties p = load();
        String pw = p.getProperty("conn." + id + ".password", "");
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put(APP, c.type());
        m.put(key(c.type(), "base.url"), c.url());
        m.put(key(c.type(), "username"), c.username());
        m.put(key(c.type(), "password"), pw.isBlank() ? null : pw); // never leave another connection's password behind
        m.put(ACTIVE, id);
        setOverrides(m);
        return new Connection(c.id(), c.name(), c.type(), c.url(), c.username(), c.passwordSet(), true);
    }

    /** The id of the active connection, or empty when none was chosen. */
    public String activeConnection() throws IOException {
        return load().getProperty(ACTIVE, "").trim();
    }

    /** The raw overrides in the local file, secrets left out. */
    public java.util.Map<String, String> overrides() throws IOException {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        Properties p = load();
        for (String name : p.stringPropertyNames()) {
            if (!ConfigCatalog.isSecret(name)) {
                out.put(name, p.getProperty(name));
            }
        }
        return out;
    }

    /**
     * Sets or removes overrides. A null value removes the override (the default applies again); an empty value is
     * stored as an empty setting. Keys must already be validated against {@link ConfigCatalog}.
     */
    public void setOverrides(java.util.Map<String, String> values) throws IOException {
        List<String> lines = Files.isRegularFile(file) ? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8)) : new ArrayList<>();
        for (var e : values.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (v != null && (v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0)) {
                throw new IllegalArgumentException("Value for " + k + " must be a single line");
            }
            lines.removeIf(l -> {
                String t = l.trim();
                return !t.startsWith("#") && (t.startsWith(k + "=") || t.startsWith(k + " ") || t.startsWith(k + ":"));
            });
            if (v != null) {
                lines.add(k + "=" + escape(v.trim()));
            }
        }
        Path tmp = Files.createTempFile(file.toAbsolutePath().getParent(), "local", ".tmp");
        Files.write(tmp, lines, StandardCharsets.UTF_8);
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private void write(List<String[]> changes, List<String> obsoleteKeys) throws IOException {
        if (changes.isEmpty()) {
            return;
        }
        List<String> lines = Files.isRegularFile(file) ? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8)) : new ArrayList<>();
        for (String[] change : changes) {
            String replacement = change[0] + "=" + escape(change[1]);
            boolean replaced = false;
            for (int i = 0; i < lines.size(); i++) {
                String t = lines.get(i).trim();
                if (!t.startsWith("#") && (t.startsWith(change[0] + "=") || t.startsWith(change[0] + " "))) {
                    lines.set(i, replacement);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                lines.add(replacement);
            }
        }
        for (String[] change : changes) { // drop a legacy line once its replacement has been written
            String legacy = change[0].startsWith("app.ebs.") ? "ebs." + change[0].substring("app.ebs.".length()) : null;
            if (legacy != null && obsoleteKeys.contains(legacy)) {
                lines.removeIf(l -> !l.trim().startsWith("#") && (l.trim().startsWith(legacy + "=") || l.trim().startsWith(legacy + " ")));
            }
        }
        Path tmp = Files.createTempFile(file.toAbsolutePath().getParent(), "local", ".tmp");
        Files.write(tmp, lines, StandardCharsets.UTF_8);
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static void add(List<String[]> changes, String key, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("Value for " + key + " must be a single line");
        }
        changes.add(new String[] {key, value.trim()});
    }

    /** Properties-file escaping for the value part (backslashes, and leading spaces). */
    private static String escape(String v) {
        return v.replace("\\", "\\\\");
    }

    private Properties load() throws IOException {
        Properties p = new Properties();
        if (Files.isRegularFile(file)) {
            p.load(new StringReader(Files.readString(file, StandardCharsets.UTF_8)));
        }
        return p;
    }
}
