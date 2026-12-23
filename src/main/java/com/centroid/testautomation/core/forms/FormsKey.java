package com.centroid.testautomation.core.forms;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;

/**
 * Standard Oracle EBS Forms keyboard shortcuts (default EBS key mapping; press Ctrl+K in Forms to confirm
 * your instance's mapping). Prefer these over clicking images whenever a keyboard path exists.
 */
public enum FormsKey {
    NEXT_FIELD("TAB", null, "Next Field"),
    PREVIOUS_FIELD("TAB", "SHIFT", "Previous Field"),
    NEXT_RECORD("DOWN", null, "Next Record"),
    PREVIOUS_RECORD("UP", null, "Previous Record"),
    SCROLL_DOWN("PAGE_DOWN", null, "Scroll Down"),
    SCROLL_UP("PAGE_UP", null, "Scroll Up"),
    SAVE("s", "CTRL", "Commit"),
    LIST_OF_VALUES("l", "CTRL", "List of Values"),
    ENTER_QUERY("F11", null, "Enter Query"),
    EXECUTE_QUERY("F11", "CTRL", "Execute Query"),
    COUNT_QUERY("F12", null, "Count Query"),
    CLOSE_WINDOW("F4", null, "Exit"),
    CLEAR_FIELD("F5", null, "Clear Field"),
    CLEAR_RECORD("F6", null, "Clear Record"),
    CLEAR_BLOCK("F7", null, "Clear Block"),
    CLEAR_FORM("F8", null, "Clear Form"),
    INSERT_RECORD("DOWN", "CTRL", "Insert Record"),
    DELETE_RECORD("UP", "CTRL", "Delete Record"),
    DUPLICATE_FIELD("F5", "SHIFT", "Duplicate Field"),
    DUPLICATE_RECORD("F6", "SHIFT", "Duplicate Record"),
    UPDATE_RECORD("u", "CTRL", "Update Record"),
    NEXT_BLOCK("PAGE_DOWN", "SHIFT", "Next Block"),
    PREVIOUS_BLOCK("PAGE_UP", "SHIFT", "Previous Block"),
    NEXT_PRIMARY_KEY("F7", "SHIFT", "Next Primary Key"),
    NEXT_SET_OF_RECORDS("F8", "SHIFT", "Next Set of Records"),
    BLOCK_MENU("b", "CTRL", "Block Menu"),
    LIST_TAB_PAGES("F2", null, "List Tab Pages"),
    EDIT("e", "CTRL", "Edit"),
    DISPLAY_ERROR("e", "SHIFT+CTRL", "Display Error"),
    PRINT("p", "CTRL", "Print"),
    HELP("h", "CTRL", "Help"),
    SHOW_KEYS("k", "CTRL", "Show Keys"),
    ACTIONS_LOV("F8", "SHIFT+CTRL", "Actions LOV"),
    PROMPT_VALUE_LOV("F9", "SHIFT+CTRL", "Prompt/Value LOV"),
    FUNCTION_0("F10", "SHIFT+CTRL", "Function 0"),
    FUNCTION_1("F1", "SHIFT+CTRL", "Function 1"),
    FUNCTION_2("F2", "SHIFT+CTRL", "Function 2"),
    FUNCTION_3("F3", "SHIFT+CTRL", "Function 3"),
    FUNCTION_4("F4", "SHIFT+CTRL", "Function 4"),
    FUNCTION_5("F5", "SHIFT+CTRL", "Function 5"),
    FUNCTION_6("F6", "SHIFT+CTRL", "Function 6"),
    FUNCTION_7("F7", "SHIFT+CTRL", "Function 7"),
    ACCEPT("ENTER", null, null),
    CANCEL("ESC", null, null),
    FILE_MENU("f", "ALT", null),
    OPEN_BUTTON("o", "ALT", null);

    private final String key;
    private final String modifier;
    private final String function;

    FormsKey(String key, String modifier, String function) {
        this.key = key;
        this.modifier = modifier;
        this.function = function;
    }

    /** Function name as Forms lists it under Help &gt; Keyboard Help (Ctrl+K); empty for keys that are not listed there. */
    public Optional<String> function() {
        return Optional.ofNullable(function);
    }

    /**
     * The function a person means by {@code text}: the Oracle function name, or one of the words for it listed in
     * {@code forms.key.words} (for example "new record" for Insert Record). Case and extra spaces do not matter.
     */
    public static Optional<FormsKey> named(String text) {
        String wanted = text.trim().replaceAll("\\s+", " ");
        Optional<FormsKey> byName = byFunction(wanted);
        if (byName.isPresent() || KeyNames.isKeyName(wanted)) {
            return byName; // a word can never take over a real key name such as "Down"
        }
        String words = com.centroid.testautomation.core.config.ConfigManager.getInstance().get("forms.key.words", "");
        for (String entry : words.split(";")) {
            int eq = entry.indexOf('=');
            if (eq > 0 && Arrays.stream(entry.substring(eq + 1).split(",")).anyMatch(w -> w.trim().equalsIgnoreCase(wanted))) {
                return byFunction(entry.substring(0, eq).trim());
            }
        }
        return Optional.empty();
    }

    private static Optional<FormsKey> byFunction(String name) {
        return Arrays.stream(values()).filter(k -> k.function != null && k.function.equalsIgnoreCase(name)).findFirst();
    }

    /**
     * The function a recorded key press stands for. Plain Tab, arrows, Page Up/Down, Enter and Esc stay as keys:
     * what they do depends on where the cursor is (Down in a list of values is not "Next Record").
     */
    public static Optional<FormsKey> pressed(String recorded) {
        KeyNames.Parsed p = KeyNames.parseStroke(recorded);
        if (p.modifier().isEmpty() && !p.key().matches("F\\d+")) {
            return Optional.empty();
        }
        Set<String> mods = modifierSet(p.modifier());
        for (FormsKey k : values()) {
            if (k.function != null && k.key().equalsIgnoreCase(p.key()) && modifierSet(k.modifier()).equals(mods)) {
                return Optional.of(k);
            }
        }
        return Optional.empty();
    }

    private static Set<String> modifierSet(String modifier) {
        return modifier == null || modifier.isEmpty() ? Set.of() : Set.of(modifier.split("\\+"));
    }

    /** Key for this action. {@code forms.key.<name>} (for example {@code forms.key.save=Ctrl+S}) overrides the Oracle default. */
    public String key() {
        var o = override();
        return o != null ? o.key() : key;
    }

    public String modifier() {
        var o = override();
        return o != null ? (o.modifier().isEmpty() ? null : o.modifier()) : modifier;
    }

    private KeyNames.Parsed override() {
        String v = com.centroid.testautomation.core.config.ConfigManager.getInstance()
                .get("forms.key." + name().toLowerCase(java.util.Locale.ROOT), "");
        return v.isBlank() ? null : KeyNames.parseStroke(v);
    }
}
