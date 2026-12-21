package com.centroid.testautomation.core.forms;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Result of a Forms query-by-example, decided from the text visible after the query ran (agent fields, dialog or
 * status line, or OCR). Pure logic so it can be unit tested without a screen.
 */
public enum ItemQueryOutcome {
    /** The query returned the record; the item shows in the result window. */
    FOUND,
    /** Forms reported that no record matched (FRM-40350 "Query caused no records to be retrieved"). */
    NOT_FOUND,
    /** Another FRM-/APP-/ORA- error was shown. */
    ERROR,
    /** Nothing conclusive was visible (neither the item nor a message). */
    UNKNOWN;

    private static final Pattern NO_RECORDS = Pattern.compile(
            "FRM-40350|no records? (?:were |was )?(?:retrieved|found|matched)|no records to be retrieved",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ERROR_CODE = Pattern.compile("\\b(?:(?:FRM|ORA)-\\d{3,6}|APP-(?:[A-Z]+-)?\\d{3,6})\\b", Pattern.CASE_INSENSITIVE);

    /**
     * Classifies visible text. A no-records message wins over everything: the item name may well appear in the
     * query field even though nothing matched.
     */
    public static ItemQueryOutcome classify(String visibleText, String item) {
        String text = visibleText == null ? "" : visibleText;
        if (NO_RECORDS.matcher(text).find()) {
            return NOT_FOUND;
        }
        if (ERROR_CODE.matcher(text).find()) {
            return ERROR;
        }
        if (item != null && !item.isBlank()
                && text.toLowerCase(Locale.ROOT).contains(item.trim().toLowerCase(Locale.ROOT))) {
            return FOUND;
        }
        return UNKNOWN;
    }

    /** Parses the {@code expected} column of an Examples table ("found" / "not found" / "not_found"). */
    public static ItemQueryOutcome expected(String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        return switch (v) {
            case "found", "exists" -> FOUND;
            case "not_found", "missing", "does_not_exist" -> NOT_FOUND;
            default -> throw new IllegalArgumentException("Unknown expected outcome '" + value
                    + "'. Use 'found' or 'not found' in the Examples table.");
        };
    }
}
