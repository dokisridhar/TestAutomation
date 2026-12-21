package com.centroid.testautomation.core.forms;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the Oracle Forms status bar (bottom-left of the applet) says: a message line such as
 * {@code FRM-40350: Query caused no records to be retrieved} and a record counter such as {@code Record: 1/1}.
 * Pure parsing, no screen access, so it can be unit tested.
 */
public record StatusBarMessage(String code, String text, String record) {

    private static final Pattern MESSAGE = Pattern.compile(
            "\\b((?:FRM|ORA)-\\d{3,6}|APP-(?:[A-Z]+-)?\\d{3,6})\\s*:?\\s*([^\\r\\n]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NO_RECORDS = Pattern.compile(
            "no records? (?:were |was )?(?:retrieved|found|matched)|no records to be retrieved|no (?:data|rows) found",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern RECORD = Pattern.compile("Record:\\s*(\\d+\\s*/\\s*\\d+|\\d+|\\?\\s*/\\s*\\?)", Pattern.CASE_INSENSITIVE);

    /** Parses visible text; empty when no error/warning message is present (a record counter alone is not a warning). */
    public static Optional<StatusBarMessage> parse(String visibleText) {
        if (visibleText == null || visibleText.isBlank()) {
            return Optional.empty();
        }
        String record = "";
        Matcher r = RECORD.matcher(visibleText);
        if (r.find()) {
            record = r.group(1).replaceAll("\\s+", "");
        }
        Matcher m = MESSAGE.matcher(visibleText);
        if (m.find()) {
            return Optional.of(new StatusBarMessage(m.group(1).toUpperCase(java.util.Locale.ROOT), m.group(2).trim(), record));
        }
        Matcher n = NO_RECORDS.matcher(visibleText);
        if (n.find()) {
            return Optional.of(new StatusBarMessage("", n.group().trim(), record));
        }
        return Optional.empty();
    }

    public enum Severity {
        /** Success/progress text such as FRM-40400 "Transaction complete"; not reported. */
        INFO,
        /** Query returned nothing (FRM-40350): a data situation, reported as a warning. */
        NO_DATA,
        /** Any other FRM-/APP-/ORA- message: an error. */
        ERROR
    }

    /** Codes that are Forms progress messages, not problems. */
    public static final java.util.Set<String> DEFAULT_INFO_CODES = java.util.Set.of("FRM-40400", "FRM-40401", "FRM-40405");

    public Severity severity(java.util.Collection<String> infoCodes) {
        if (noRecords()) {
            return Severity.NO_DATA;
        }
        return infoCodes.contains(code) ? Severity.INFO : Severity.ERROR;
    }

    public Severity severity() {
        return severity(DEFAULT_INFO_CODES);
    }

    /** Query returned nothing (FRM-40350). Valid data situation, still reported. */
    public boolean noRecords() {
        return "FRM-40350".equals(code) || (code.isEmpty() && NO_RECORDS.matcher(text).find());
    }

    /** Single line for logs and the summary. */
    public String describe() {
        String body = (code.isEmpty() ? "" : code + ": ") + text;
        return record.isEmpty() ? body.trim() : body.trim() + " [Record " + record + "]";
    }
}
