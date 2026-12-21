package com.centroid.testautomation.core.learn;

import com.centroid.testautomation.core.report.SecretMasker;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rule-based healing analysis (AGENTS.md rule 15): puts a failure into a business-meaningful category and says what
 * to do about it. Only {@link Category#LOCATOR_DRIFT} and {@link Category#ENVIRONMENT} findings may be auto-healed,
 * because they change how an element is found or when a step is retried, never what is asserted.
 */
public final class FailureDiagnoser {

    public enum Category { LOCATOR_DRIFT, APPLICATION_ERROR, TEST_DATA, ENVIRONMENT, PROBABLE_DEFECT, UNKNOWN }

    public enum Confidence { HIGH, MEDIUM, LOW }

    /** {@code code} is the EBS message code (e.g. {@code FRM-40350}) when one was found, otherwise empty. */
    public record Diagnosis(Category category, String code, String summary, String healing,
                            boolean autoHealable, Confidence confidence, String source) {
    }

    private record Rule(Pattern pattern, Category category, String summary, String healing) {
    }

    private static final Pattern EBS_CODE = Pattern.compile("\\b((?:FRM|APP-[A-Z]{2,5}|ORA)-\\d{4,5})\\b");

    private static final List<Rule> CATALOG = List.of(
            rule("FRM-40350", Category.TEST_DATA, "Query returned no records.",
                    "Check that the test data exists in this instance, or create it in a setup step."),
            rule("FRM-40202", Category.TEST_DATA, "A mandatory field was left empty.",
                    "Add the missing value to the scenario's test data."),
            rule("FRM-40212|FRM-40209", Category.TEST_DATA, "A field value was rejected as invalid.",
                    "Use a value valid in this instance (check LOV values and formats)."),
            rule("ORA-00001", Category.TEST_DATA, "Duplicate record (unique constraint).",
                    "Use unique test data, e.g. a generated suffix, or clean up the previous run."),
            rule("ORA-01403", Category.TEST_DATA, "No data found in the database.",
                    "Verify setup data (setups, profiles, responsibilities) in this instance."),
            rule("ORA-01017|ORA-28000|ORA-28001", Category.ENVIRONMENT, "Database login rejected or account locked.",
                    "Check the credentials in config.local.properties and that the account is unlocked."),
            rule("ORA-125\\d\\d|ORA-03113|ORA-03114|FRM-9210[0-9]|FRM-92050", Category.ENVIRONMENT,
                    "Lost connection to the EBS server.", "Check the instance is up and reachable; retry later."),
            rule("FRM-40735|FRM-40815|ORA-06502|ORA-06512|ORA-04088", Category.PROBABLE_DEFECT,
                    "Unhandled error in a form trigger or PL/SQL code.",
                    "Raise a defect with the screenshot and the message; this is not a test problem."),
            rule("APP-FND-01564|APP-FND-01388", Category.APPLICATION_ERROR, "Oracle application internal error.",
                    "Check application logs and patches; contact the EBS administrator."),
            rule("APP-FND-01516|APP-FND-01542", Category.ENVIRONMENT, "Invalid or expired EBS session/responsibility.",
                    "Log in again and check that the user has the responsibility."));

    private FailureDiagnoser() {
    }

    private static Rule rule(String codes, Category category, String summary, String healing) {
        return new Rule(Pattern.compile("\\b(?:" + codes + ")\\b"), category, summary, healing);
    }

    public static Diagnosis diagnose(Throwable failure) {
        if (failure == null) {
            return diagnoseText("");
        }
        StringBuilder text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            text.append(t.getClass().getName()).append(": ").append(t.getMessage()).append('\n');
        }
        return diagnoseText(text.toString());
    }

    /** @param errorText an exception text, e.g. a Cucumber {@code error_message}. Secrets are masked first. */
    public static Diagnosis diagnoseText(String errorText) {
        String text = SecretMasker.mask(errorText == null ? "" : errorText);
        String lower = text.toLowerCase(Locale.ROOT);
        for (Rule rule : CATALOG) {
            Matcher m = rule.pattern().matcher(text);
            if (m.find()) {
                Category c = rule.category();
                return new Diagnosis(c, m.group(), rule.summary(), rule.healing(),
                        c == Category.ENVIRONMENT, Confidence.HIGH, "rules");
            }
        }
        Matcher code = EBS_CODE.matcher(text);
        if (code.find()) {
            return new Diagnosis(Category.APPLICATION_ERROR, code.group(1), "EBS reported " + code.group(1) + ".",
                    "Look up the message in Oracle Support; it is not in the local catalog yet.", false,
                    Confidence.MEDIUM, "rules");
        }
        if (lower.contains("stoppedbyuserexception")) {
            return new Diagnosis(Category.UNKNOWN, "", "Stopped by the user.", "Nothing to heal.", false,
                    Confidence.HIGH, "rules");
        }
        if (lower.contains("assertionerror") || lower.contains("comparisonfailure")
                || lower.contains("expected:") || lower.contains("expected <")) {
            return new Diagnosis(Category.PROBABLE_DEFECT, "", "Actual result differs from the expected result.",
                    "Compare the screenshot with the expectation; raise a defect or fix the expected value.",
                    false, Confidence.MEDIUM, "rules");
        }
        if (lower.contains("nosuchelement") || lower.contains("staleelementreference")
                || lower.contains("formselementnotfound") || lower.contains("missingvisualanchor")
                || lower.contains("recordedtargetnotfound") || lower.contains("findfailed")
                || lower.contains("element not found")) {
            return new Diagnosis(Category.LOCATOR_DRIFT, "", "A screen element could not be found.",
                    "Re-locate the element (alternate locator, keyboard path or re-captured anchor).",
                    true, Confidence.MEDIUM, "rules");
        }
        if (lower.contains("timeoutexception") || lower.contains("connection refused")
                || lower.contains("unknownhost") || lower.contains("err_connection") || lower.contains("timed out")) {
            return new Diagnosis(Category.ENVIRONMENT, "", "The application did not respond in time.",
                    "Check the instance is reachable; a retry may succeed.", true, Confidence.LOW, "rules");
        }
        return new Diagnosis(Category.UNKNOWN, "", "No known cause recognised.",
                "Review the screenshots and the error message.", false, Confidence.LOW, "rules");
    }
}
