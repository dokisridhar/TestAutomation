package com.centroid.testautomation.core.forms;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Converts a key as people (and the Forms recorder) write it, e.g. {@code Ctrl+S} or {@code Page Down}, into key and modifier. */
public final class KeyNames {

    /** @param key SikuliX key name or single character; @param modifier {@code CTRL}, {@code SHIFT+ALT} ... or empty */
    public record Parsed(String key, String modifier) {
    }

    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("tab", "TAB"), Map.entry("enter", "ENTER"), Map.entry("escape", "ESC"), Map.entry("esc", "ESC"),
            Map.entry("return", "ENTER"), Map.entry("pagedown", "PAGE_DOWN"), Map.entry("pageup", "PAGE_UP"),
            Map.entry("page down", "PAGE_DOWN"), Map.entry("page up", "PAGE_UP"), Map.entry("up", "UP"),
            Map.entry("down", "DOWN"), Map.entry("left", "LEFT"), Map.entry("right", "RIGHT"),
            Map.entry("home", "HOME"), Map.entry("end", "END"), Map.entry("insert", "INSERT"),
            Map.entry("delete", "DELETE"), Map.entry("backspace", "BACKSPACE"), Map.entry("space", " "));

    /** macOS shows keys as symbols (older recordings contain them): translated to the names above. */
    private static final Map<String, String> SYMBOLS = Map.ofEntries(
            Map.entry("\u232B", "backspace"), Map.entry("\u2326", "delete"), Map.entry("\u23CE", "enter"),
            Map.entry("\u21A9", "enter"), Map.entry("\u2305", "enter"), Map.entry("\u21B5", "enter"),
            Map.entry("\u21E5", "tab"), Map.entry("\u238B", "escape"), Map.entry("\u2191", "up"),
            Map.entry("\u2193", "down"), Map.entry("\u2190", "left"), Map.entry("\u2192", "right"),
            Map.entry("\u21DE", "page up"), Map.entry("\u21DF", "page down"), Map.entry("\u2196", "home"),
            Map.entry("\u2198", "end"));

    private KeyNames() {
    }

    static boolean isKeyName(String text) {
        String lower = text.trim().toLowerCase(Locale.ROOT);
        return lower.length() == 1 || NAMES.containsKey(lower) || lower.matches("f([1-9]|1[0-2])");
    }

    /** A key stroke, or an Oracle function name such as {@code Insert Record} or {@code new record}. */
    public static Parsed parse(String text) {
        java.util.Optional<FormsKey> function = text == null ? java.util.Optional.empty() : FormsKey.named(text);
        if (function.isPresent()) {
            FormsKey f = function.get();
            return new Parsed(f.key(), f.modifier() == null ? "" : f.modifier());
        }
        return parseStroke(text);
    }

    /** A key stroke only, such as {@code Ctrl+S}. */
    static Parsed parseStroke(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Key name must not be empty");
        }
        String trimmed = text.trim().replace("\u2303", "Ctrl+").replace("\u2325", "Alt+").replace("\u21E7", "Shift+")
                .replace("\u2318", "Cmd+");
        for (Map.Entry<String, String> s : SYMBOLS.entrySet()) {
            if (trimmed.endsWith(s.getKey())) {
                trimmed = trimmed.substring(0, trimmed.length() - s.getKey().length()) + s.getValue();
            }
        }
        String[] parts = trimmed.split("\\+", -1);
        List<String> modifiers = new ArrayList<>();
        for (int i = 0; i < parts.length - 1; i++) {
            String m = parts[i].trim().toLowerCase(Locale.ROOT);
            switch (m) {
                case "ctrl", "control" -> modifiers.add("CTRL");
                case "alt" -> modifiers.add("ALT");
                case "shift" -> modifiers.add("SHIFT");
                case "meta", "cmd" -> modifiers.add("CMD");
                default -> throw new IllegalArgumentException("Unknown modifier '" + parts[i] + "' in '" + text + "'");
            }
        }
        String last = parts[parts.length - 1].trim();
        if (last.isEmpty()) {
            // "Ctrl++" style: the key is '+'
            last = "+";
        }
        String lower = last.toLowerCase(Locale.ROOT);
        String key = NAMES.get(lower);
        if (key == null) {
            key = lower.matches("f([1-9]|1[0-2])") ? lower.toUpperCase(Locale.ROOT)
                    : last.length() == 1 ? lower : last.toUpperCase(Locale.ROOT).replace(' ', '_');
        }
        return new Parsed(key, String.join("+", modifiers));
    }
}
