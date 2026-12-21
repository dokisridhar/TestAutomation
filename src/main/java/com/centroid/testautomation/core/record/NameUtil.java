package com.centroid.testautomation.core.record;

import java.util.Locale;

/** Names for generated files and code. Only lowercase letters, digits and underscores survive in a slug. */
public final class NameUtil {

    private NameUtil() {
    }

    public static String slug(String text) {
        String s = text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (s.isEmpty()) {
            return "recording";
        }
        return Character.isDigit(s.charAt(0)) ? "r_" + s : s;
    }

    public static String className(String slug) {
        StringBuilder out = new StringBuilder();
        for (String part : slug.split("_")) {
            if (!part.isEmpty()) {
                out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
        }
        return out.toString();
    }

    public static String javaString(String s) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : (s == null ? "" : s).toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.append('"').toString();
    }

    /** Text for a Gherkin {@code {string}} parameter: wrapped in double quotes, inner quotes escaped. */
    public static String gherkin(String s) {
        return "\"" + (s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")) + "\"";
    }
}
