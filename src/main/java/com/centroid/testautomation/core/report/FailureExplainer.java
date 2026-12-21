package com.centroid.testautomation.core.report;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a raw failure (an exception, or the error text Cucumber stores in its JSON) into one plain sentence that says
 * what is missing or wrong, so the report leads with "Missing responsibility 'X'" instead of a Selenium stack trace.
 * It only explains: it never changes how a failure is classified, retried or asserted. Messages never contain
 * secrets, because the exceptions it reads are built by the framework without field values.
 */
public final class FailureExplainer {

    private static final Pattern BY = Pattern.compile("found by (By\\.\\w+): (.+?) to be (clickable|visible|present)",
            Pattern.DOTALL);
    private static final Pattern SECONDS = Pattern.compile("tried for (\\d+) second");
    private static final Pattern ELEMENT_NOT_FOUND = Pattern.compile("Element not found: (.+)");
    private static final int MAX = 300;

    private FailureExplainer() {
    }

    public static String explain(Throwable failure) {
        if (failure == null) {
            return "";
        }
        return explain(failure.getClass().getName(), String.valueOf(failure.getMessage()));
    }

    /**
     * @param errorText a Cucumber {@code error_message}: the first line is {@code fully.qualified.Exception: message}
     */
    public static String explainText(String errorText) {
        if (errorText == null || errorText.isBlank()) {
            return "";
        }
        String text = errorText.strip();
        int colon = text.indexOf(':');
        if (colon > 0 && text.substring(0, colon).matches("[\\w.$]+")) {
            return explain(text.substring(0, colon), text.substring(colon + 1).strip());
        }
        return explain("", text);
    }

    static String explain(String className, String message) {
        String simple = className.substring(Math.max(className.lastIndexOf('.'), className.lastIndexOf('$')) + 1);
        String msg = message == null ? "" : message.strip();
        String lower = msg.toLowerCase(Locale.ROOT);

        if (simple.equals("StoppedByUserException")) {
            return "Stopped by the user (Stop button). Nothing is wrong with the application.";
        }
        if (simple.equals("RecordedTargetNotFoundException")) {
            return "Missing on the page: " + firstSentence(msg);
        }
        if (simple.equals("FormsApplicationErrorException")) {
            return "Oracle Forms reported an error: " + oneLine(msg);
        }
        if (simple.equals("MissingVisualAnchorException")) {
            return "Missing anchor image (never captured for this screen): " + oneLine(msg);
        }
        if (simple.equals("FormsElementNotFoundException")) {
            return "Missing in Oracle Forms (not found on screen in time): " + oneLine(msg);
        }
        if (simple.equals("TimeoutError") && msg.contains("locator(")) {
            return explainPlaywrightLocator(msg);
        }
        if (simple.endsWith("TimeoutException") || simple.endsWith("NoSuchElementException")) {
            Matcher by = BY.matcher(msg);
            if (by.find()) {
                Matcher secs = SECONDS.matcher(msg);
                String waited = secs.find() ? " after waiting " + secs.group(1) + "s" : "";
                String what = by.group(2).strip();
                return "Missing on the page: " + describeLocator(by.group(1), what) + " was not "
                        + by.group(3) + waited + ". " + loggedInHint(by.group(1), what);
            }
            Matcher nf = ELEMENT_NOT_FOUND.matcher(msg);
            if (nf.find()) {
                return "Missing on the page: " + oneLine(nf.group(1));
            }
            return "Timed out waiting for the application: " + oneLine(msg);
        }
        if (lower.contains("no valid responsibility")) {
            return "Missing responsibility: " + firstSentence(msg);
        }
        if (lower.contains("password") && (lower.contains("not set") || lower.contains("missing"))
                || lower.contains("credentials") && lower.contains("missing")) {
            return "Missing configuration: " + oneLine(msg);
        }
        if (lower.contains("no recorded target")) {
            return "Missing step data: " + oneLine(msg);
        }
        if (className.isEmpty() || simple.equals("AssertionError") || simple.endsWith("AssertionFailedError")) {
            return "Check failed: " + oneLine(msg);
        }
        return simple + ": " + oneLine(msg);
    }

    private static final Pattern PW_TIMEOUT = Pattern.compile("Timeout (\\d+)ms exceeded");
    private static final Pattern PW_LOCATOR = Pattern.compile("locator\\(\"(.*?)\"\\)", Pattern.DOTALL);
    private static final Pattern PW_TEXT = Pattern.compile("normalize-space\\(\\.\\)=(?:'([^']*)'|\"([^\"]*)\")");

    /** Playwright: {@code Timeout 15000ms exceeded. Call log: - waiting for locator("xpath=...") to be visible}. */
    private static String explainPlaywrightLocator(String msg) {
        Matcher secs = PW_TIMEOUT.matcher(msg);
        String waited = secs.find() ? " after waiting " + (Long.parseLong(secs.group(1)) / 1000) + "s" : "";
        Matcher loc = PW_LOCATOR.matcher(msg);
        String selector = loc.find() ? loc.group(1) : "";
        Matcher text = PW_TEXT.matcher(selector);
        String last = null;
        while (text.find()) {
            last = text.group(1) != null ? text.group(1) : text.group(2);
        }
        if (last != null && selector.contains("//a[")) {
            return "Missing on the page: link '" + last + "' was not visible" + waited + ". "
                    + loggedInHint("linkText", last);
        }
        return "Missing on the page: element " + oneLine(selector) + " was not found or not usable" + waited
                + ". The page may differ from the recording, or the user may lack access.";
    }

    private static String describeLocator(String by, String value) {
        return switch (by) {
            case "By.linkText", "By.partialLinkText" -> "link '" + value + "'";
            case "By.id" -> "element with id '" + value + "'";
            case "By.name" -> "element named '" + value + "'";
            default -> "element " + by + " " + value;
        };
    }

    private static String loggedInHint(String by, String value) {
        if (by.toLowerCase(Locale.ROOT).contains("linktext") && value.contains(",")) {
            return "If it is a responsibility, the logged-in user does not have it.";
        }
        return "The page may differ from the recording, or the user may lack access.";
    }

    private static String firstSentence(String msg) {
        String one = oneLine(msg);
        int dot = one.indexOf(". ");
        return dot > 0 ? one.substring(0, dot + 1) : one;
    }

    private static String oneLine(String msg) {
        String one = msg.replaceAll("\\s+", " ").strip();
        return one.length() > MAX ? one.substring(0, MAX - 3) + "..." : one;
    }
}
