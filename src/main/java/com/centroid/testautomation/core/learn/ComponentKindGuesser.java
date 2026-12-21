package com.centroid.testautomation.core.learn;

import java.util.Locale;
import java.util.Optional;

/** Best-guess kind (FIELD, BUTTON, LIST, CHECK, LABEL, WINDOW) for an unmapped UI component. */
public final class ComponentKindGuesser {

    private ComponentKindGuesser() {
    }

    /** Accessible role first (most reliable), then class-name patterns. Empty if nothing fits. */
    public static Optional<String> guess(String accessibleRole, String className) {
        String role = accessibleRole == null ? "" : accessibleRole.toLowerCase(Locale.ROOT);
        String cls = className == null ? "" : className.toLowerCase(Locale.ROOT);
        String r = switch (role) {
            case "text", "password text", "spin box" -> "FIELD";
            case "push button", "toggle button" -> "BUTTON";
            case "combo box", "list" -> "LIST";
            case "check box", "radio button" -> "CHECK";
            case "label" -> "LABEL";
            case "frame", "dialog", "window" -> "WINDOW";
            default -> "";
        };
        if (!r.isEmpty()) {
            return Optional.of(r);
        }
        if (cls.contains("checkbox") || cls.contains("radiobutton")) return Optional.of("CHECK");
        if (cls.contains("combo") || cls.contains("listview") || cls.contains("choice")) return Optional.of("LIST");
        if (cls.contains("button")) return Optional.of("BUTTON");
        if (cls.contains("textfield") || cls.contains("textarea") || cls.contains("textcomponent")
                || cls.contains("edit") || cls.contains("field")) return Optional.of("FIELD");
        if (cls.contains("label")) return Optional.of("LABEL");
        if (cls.contains("dialog") || cls.contains("frame")) return Optional.of("WINDOW");
        return Optional.empty();
    }
}
