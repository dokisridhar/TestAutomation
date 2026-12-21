package com.centroid.testautomation.core.record;

/**
 * One thing the user did while recording.
 *
 * @param source  {@code OAF} (browser) or {@code FORMS}
 * @param type    {@code CLICK}, {@code CHANGE} (a web field got a value), {@code CHAR} (one typed character in Forms) or {@code KEY}
 * @param kind    component kind: LINK, BUTTON, TEXT, PASSWORD, SELECT, CHECK, FIELD, LIST ... (may be empty)
 * @param window  page title (OAF) or window title (Forms)
 * @param label   the name the user sees
 * @param value   typed value / key name; {@code *} stands for a masked secret
 * @param locator OAF locator hints such as {@code id:N27;name:Item;link:Home} (empty for Forms)
 * @param shot    file name (inside the recording's {@code shots/} folder) of the screenshot taken just after this
 *                event, or empty. Never set for secret events.
 */
public record RecordedEvent(long ts, String source, String type, String kind, String window, String label,
                            String value, String locator, String shot) {

    public static final String OAF = "OAF";
    public static final String FORMS = "FORMS";

    public RecordedEvent(long ts, String source, String type, String kind, String window, String label,
                         String value, String locator) {
        this(ts, source, type, kind, window, label, value, locator, "");
    }

    public RecordedEvent withShot(String file) {
        return new RecordedEvent(ts, source, type, kind, window, label, value, locator, file);
    }

    public RecordedEvent withTs(long newTs) {
        return new RecordedEvent(newTs, source, type, kind, window, label, value, locator, shot);
    }

    /** One-line description for the DEBUG log. A secret's value is never included (only {@code *}). */
    public String describe() {
        return source + " " + type + (kind.isEmpty() ? "" : " " + kind) + " window='" + window + "' label='" + label + "'"
                + (value.isEmpty() ? "" : " value='" + (isSecret() ? "*" : value) + "'")
                + (locator.isEmpty() ? "" : " locator=" + locator);
    }

    public boolean isSecret() {
        return "PASSWORD".equals(kind) || "*".equals(value) || SecretLabels.looksSecret(label);
    }
}
