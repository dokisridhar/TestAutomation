package com.centroid.testautomation.core.record;

import java.util.Locale;
import java.util.regex.Pattern;

/** Decides whether a field name suggests a secret. What is typed there is never recorded (AGENTS.md rule 8). */
public final class SecretLabels {

    /** Same expression as the browser script and the Forms agent use. */
    public static final String REGEX = "\\b(pass\\w*|pwd|secret|token|pin|answer)\\b";
    private static final Pattern PATTERN = Pattern.compile(REGEX);

    private SecretLabels() {
    }

    public static boolean looksSecret(String label) {
        return label != null && PATTERN.matcher(label.toLowerCase(Locale.ROOT)).find();
    }
}
