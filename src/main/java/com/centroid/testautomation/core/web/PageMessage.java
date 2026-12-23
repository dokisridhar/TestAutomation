package com.centroid.testautomation.core.web;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The message an OAF page is showing: the Error / Warning / Confirmation / Information box, or an APP-/ORA- code in
 * the page text. Pure parsing of the visible text so it can be unit tested.
 */
public record PageMessage(String severity, String code, String text) {

    private static final Pattern CODE = Pattern.compile("\\b((?:APP|ORA|FRM)-(?:[A-Z]+-)?\\d{3,6})\\b\\s*:?\\s*([^\\r\\n]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BOX = Pattern.compile("(?m)^\\s*(Error|Warning|Confirmation|Information)\\s*$\\R+\\s*([^\\r\\n]+)");

    public static Optional<PageMessage> parse(String visibleText) {
        if (visibleText == null || visibleText.isBlank()) {
            return Optional.empty();
        }
        String code = "";
        String codeText = "";
        Matcher c = CODE.matcher(visibleText);
        if (c.find()) {
            code = c.group(1).toUpperCase(java.util.Locale.ROOT);
            codeText = c.group(2).trim();
        }
        Matcher b = BOX.matcher(visibleText);
        if (b.find()) {
            String sev = b.group(1).toUpperCase(java.util.Locale.ROOT);
            return Optional.of(new PageMessage(sev, code, b.group(2).trim()));
        }
        if (!code.isEmpty()) {
            return Optional.of(new PageMessage("ERROR", code, codeText));
        }
        return Optional.empty();
    }

    /** Reads the current page; empty when no message is showing. */
    public static Optional<PageMessage> read() {
        try {
            PageSettle.await(DriverManager.getPage());
            Object text = DriverManager.getPage().evaluate("() => document.body ? document.body.innerText : ''");
            return parse(text == null ? "" : text.toString());
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
