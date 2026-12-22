package com.centroid.testautomation.core.forms;

/**
 * Standard Oracle EBS Forms keyboard shortcuts (default EBS key mapping; press Ctrl+K in Forms to confirm
 * your instance's mapping). Prefer these over clicking images whenever a keyboard path exists.
 */
public enum FormsKey {
    NEXT_FIELD("TAB", null),
    PREVIOUS_FIELD("TAB", "SHIFT"),
    NEXT_RECORD("DOWN", null),
    PREVIOUS_RECORD("UP", null),
    SCROLL_DOWN("PAGE_DOWN", null),
    SAVE("s", "CTRL"),
    LIST_OF_VALUES("l", "CTRL"),
    ENTER_QUERY("F11", null),
    EXECUTE_QUERY("F11", "CTRL"),
    CLOSE_WINDOW("F4", null),
    CLEAR_FIELD("F5", null),
    CLEAR_RECORD("F6", null),
    CLEAR_BLOCK("F7", null),
    CLEAR_FORM("F8", null),
    SHOW_KEYS("k", "CTRL"),
    ACCEPT("ENTER", null),
    CANCEL("ESC", null),
    FILE_MENU("f", "ALT"),
    OPEN_BUTTON("o", "ALT");

    private final String key;
    private final String modifier;

    FormsKey(String key, String modifier) {
        this.key = key;
        this.modifier = modifier;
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
        return v.isBlank() ? null : KeyNames.parse(v);
    }
}
