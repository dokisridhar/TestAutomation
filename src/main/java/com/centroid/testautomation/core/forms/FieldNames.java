package com.centroid.testautomation.core.forms;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Screen prompts that are not the field's name. Forms paints prompts on the canvas, so the header that reads "PO, Rev"
 * holds a field called "Purchase Order Number". Each confirmed pair is kept in a project file (names only, no values),
 * as {@code window|prompt=name}; the window is {@code *} or the title without its " - ..." suffix.
 */
public final class FieldNames {

    private static final Logger LOG = LoggerFactory.getLogger(FieldNames.class);

    public static final String FILE = "src/test/resources/forms/field-names.properties";

    private FieldNames() {
    }

    public static String baseWindow(String title) {
        String t = title == null ? "" : title.trim();
        int dash = t.indexOf(" - ");
        return dash > 0 ? t.substring(0, dash).trim() : t;
    }

    private static String key(String window, String prompt) {
        return (window + "|" + FormsSnapshot.baseLabel(prompt)).toLowerCase(java.util.Locale.ROOT);
    }

    /** The name Forms knows for a prompt, this window's own entry first, then the one for every window. */
    public static Optional<String> lookup(Path project, String window, String prompt) {
        Properties p = load(project.resolve(FILE));
        String own = key(baseWindow(window), prompt);
        String any = key("*", prompt);
        String found = null;
        for (String k : p.stringPropertyNames()) {
            String lower = k.toLowerCase(java.util.Locale.ROOT);
            if (lower.equals(own)) {
                return Optional.of(p.getProperty(k));
            }
            if (lower.equals(any)) {
                found = p.getProperty(k);
            }
        }
        return Optional.ofNullable(found);
    }

    /** The label to look for: the learned name of a prompt, else the label itself. */
    public static String of(String window, String label) {
        return lookup(Path.of(""), window, label).orElse(label);
    }

    public static synchronized void save(Path project, String window, String prompt, String name) throws IOException {
        if (prompt == null || prompt.isBlank() || name == null || name.isBlank()) {
            throw new IllegalArgumentException("A screen prompt and a field name are both needed");
        }
        Path file = project.resolve(FILE);
        Properties p = load(file);
        p.setProperty(baseWindow(window) + "|" + FormsSnapshot.baseLabel(prompt), name.trim());
        Files.createDirectories(file.getParent());
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            p.store(out, "Screen prompt to Forms field name: window|prompt=name");
        }
    }

    private static Properties load(Path file) {
        Properties p = new Properties();
        if (Files.isRegularFile(file)) {
            try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                p.load(in);
            } catch (IOException | IllegalArgumentException e) {
                LOG.warn("Could not read {}: {}", file, e.getMessage());
            }
        }
        return p;
    }
}
