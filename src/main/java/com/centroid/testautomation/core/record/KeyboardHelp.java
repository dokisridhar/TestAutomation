package com.centroid.testautomation.core.record;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsKey;
import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.centroid.testautomation.core.forms.KeyNames;
import com.centroid.testautomation.core.learn.Learned;

/**
 * Compares the instance's own key list (Help &gt; Keyboard Help, Ctrl+K) with the configured {@code forms.key.*}
 * settings. Differences are only written to a file; a person accepts them in the GUI.
 */
public final class KeyboardHelp {

    private static final Logger LOG = LoggerFactory.getLogger(KeyboardHelp.class);
    private static final Pattern STROKE = Pattern.compile("(?i)((shift|ctrl|alt)\\+)*(f\\d{1,2}|[a-z0-9]|tab|enter|return|esc|up|down|left|right|pageup|pagedown|home|end|insert|delete)");

    private KeyboardHelp() {
    }

    /** {@code read}: functions found in the window; {@code differences}: setting name to the stroke the instance lists. */
    public record Comparison(int read, Map<String, String> differences) {
    }

    public static Path differencesFile() {
        return Learned.profileDir().resolve("forms-keys-differences.properties");
    }

    /** @param rows the text of each row of the Keys window, function then key */
    static Comparison compare(List<String> rows) {
        List<FormsKey> functions = Arrays.stream(FormsKey.values()).filter(k -> k.function().isPresent())
                .sorted(Comparator.comparingInt((FormsKey k) -> k.function().get().length()).reversed()).toList();
        Map<String, String> differences = new LinkedHashMap<>();
        int read = 0;
        for (String row : rows) {
            for (FormsKey k : functions) {
                Matcher m = Pattern.compile("(?i)^\\s*(?:function:\\s*)?" + Pattern.quote(k.function().get())
                        + "\\s+(?:key:\\s*)?(\\S+)\\s*$").matcher(row);
                if (m.matches() && STROKE.matcher(m.group(1)).matches()) {
                    read++;
                    if (!sameAsConfigured(k, m.group(1))) {
                        differences.put(setting(k), m.group(1));
                    }
                    break;
                }
            }
        }
        return new Comparison(read, differences);
    }

    /** The differences still open: those not yet accepted into the settings. */
    public static Map<String, String> pending() {
        Map<String, String> open = new LinkedHashMap<>();
        Path file = differencesFile();
        if (!Files.isRegularFile(file)) {
            return open;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                for (FormsKey k : FormsKey.values()) {
                    if (eq > 0 && setting(k).equals(line.substring(0, eq)) && !sameAsConfigured(k, line.substring(eq + 1))) {
                        open.put(setting(k), line.substring(eq + 1));
                    }
                }
            }
        } catch (IOException e) {
            LOG.warn("Cannot read {}: {}", file, e.getMessage());
        }
        return open;
    }

    /**
     * Opens Show Keys in the applet that is running, reads it through the agent, closes it and records the differences.
     * A list that cannot be read is reported as such; it never counts as "no differences" and the file is left alone.
     */
    public static Comparison check() {
        ReplayFormsFlow forms = new ReplayFormsFlow();
        forms.press("Show Keys");
        Waits.pause(Duration.ofSeconds(2));
        List<FormsSnapshot.Element> window = FormsAgentClient.getInstance().snapshot()
                .map(s -> s.elements().stream().filter(e -> "Keys".equalsIgnoreCase(e.window().trim())).toList())
                .orElse(List.of());
        if (window.isEmpty()) {
            LOG.warn("Keyboard check: no 'Keys' window was seen after Show Keys, so nothing was compared.");
            return new Comparison(0, Map.of());
        }
        List<String> rows = new ArrayList<>();
        window.forEach(e -> rows.add("ROW".equals(e.kind()) ? e.label() : e.label() + " " + e.text()));
        Comparison result = compare(rows);
        forms.select("Keys", "OK");
        if (result.read() == 0) {
            LOG.warn("Keyboard check: the Keys window is open but the agent could not read its list. Component classes seen: {}",
                    window.stream().map(FormsSnapshot.Element::type).distinct().toList());
            return result;
        }
        save(result.differences());
        LOG.info("Keyboard check: {} functions read, {} differ from the settings {}", result.read(),
                result.differences().size(), result.differences());
        return result;
    }

    private static void save(Map<String, String> differences) {
        Path file = differencesFile();
        try {
            if (differences.isEmpty()) {
                Files.deleteIfExists(file);
                return;
            }
            Files.createDirectories(file.getParent());
            Files.write(file, differences.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList(),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.warn("Cannot write {}: {}", file, e.getMessage());
        }
    }

    private static String setting(FormsKey k) {
        return "forms.key." + k.name().toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean sameAsConfigured(FormsKey k, String stroke) {
        KeyNames.Parsed listed = KeyNames.parse(stroke);
        String mine = k.modifier() == null ? "" : k.modifier();
        return listed.key().equalsIgnoreCase(k.key())
                && java.util.Set.of(listed.modifier().split("\\+")).equals(java.util.Set.of(mine.split("\\+")));
    }
}
