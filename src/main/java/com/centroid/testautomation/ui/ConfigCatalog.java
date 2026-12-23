package com.centroid.testautomation.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Lists every setting in the committed {@code config.properties} with its group, description and default, so the GUI
 * can show and edit them. Edits are stored as overrides in the git-ignored {@code config.local.properties} (AGENTS.md rule 8).
 * Secrets are never listed or accepted here: the password has its own write-only field.
 */
public final class ConfigCatalog {

    private static final Pattern SECRET_KEY = Pattern.compile("(?i).*(password|secret|token|credential).*");
    private static final Pattern KEY_LINE = Pattern.compile("^([A-Za-z0-9_.\\-]+)\\s*[=:](.*)$");

    public record Entry(String key, String group, String description, String defaultValue) {
    }

    private final Path baseFile;

    public ConfigCatalog(Path baseFile) {
        this.baseFile = baseFile;
    }

    /** Keyboard settings differ per application, so the GUI stores them as {@code app.<id>.<key>}. */
    public static boolean isPerApp(String key) {
        return key.startsWith("forms.keys.") || key.startsWith("forms.key.") || key.equals("forms.menu.shortcuts");
    }

    public static boolean isSecret(String key) {
        return SECRET_KEY.matcher(key).matches();
    }

    /** Settings in file order. The group is the last {@code # ---- Name ----} heading; the description is the comment lines above the key. */
    public List<Entry> entries() throws IOException {
        List<Entry> result = new ArrayList<>();
        if (!Files.isRegularFile(baseFile)) {
            return result;
        }
        String group = "General";
        List<String> comment = new ArrayList<>();
        for (String raw : Files.readAllLines(baseFile, StandardCharsets.UTF_8)) {
            String line = raw.trim();
            if (line.isEmpty()) {
                comment.clear();
            } else if (line.startsWith("#")) {
                String text = line.replaceFirst("^#+\\s?", "");
                if (text.startsWith("----") && text.endsWith("----")) {
                    group = text.replaceAll("^-+\\s*|\\s*-+$", "");
                    comment.clear();
                } else if (!text.startsWith("====")) {
                    comment.add(text);
                }
            } else {
                var m = KEY_LINE.matcher(line);
                if (m.matches() && !isSecret(m.group(1))) {
                    result.add(new Entry(m.group(1), group, String.join(" ", comment).trim(), m.group(2).trim()));
                }
                comment.clear();
            }
        }
        return result;
    }

    /** Keys the GUI may write: every listed setting. Anything else is rejected, so the GUI cannot invent keys. */
    public Map<String, Entry> byKey() throws IOException {
        Map<String, Entry> map = new LinkedHashMap<>();
        for (Entry e : entries()) {
            map.put(e.key(), e);
        }
        return map;
    }
}
