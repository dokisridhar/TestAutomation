package com.centroid.testautomation.core.forms;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** Finds entries of the Forms Navigator menu by name. Rows are the agent's {@code ROW} elements of the Function List. */
public final class NavigatorMenu {

    private NavigatorMenu() {
    }

    /** {@code "Requisitions > Requisitions"} (also {@code ->} or {@code \u203a}) as its names. */
    public static List<String> path(String text) {
        List<String> names = Arrays.stream(text.split("->|\u2192|>|\u203a")).map(String::trim).filter(p -> !p.isEmpty()).toList();
        if (names.isEmpty()) {
            throw new IllegalArgumentException("No menu name in '" + text + "'");
        }
        return names;
    }

    public static String name(FormsSnapshot.Element row) {
        return row.label().substring(indent(row));
    }

    public static boolean closedFolder(FormsSnapshot.Element row) {
        return row.label().startsWith("+");
    }

    public static boolean openFolder(FormsSnapshot.Element row) {
        return row.label().startsWith("-");
    }

    private static int indent(FormsSnapshot.Element row) {
        String s = row.label();
        int i = s.startsWith("+") || s.startsWith("-") ? 1 : 0;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    /** The entries directly under {@code parent} (null for the top level), in screen order. */
    public static List<FormsSnapshot.Element> children(List<FormsSnapshot.Element> rows, FormsSnapshot.Element parent) {
        int from = parent == null ? 0 : rows.indexOf(parent) + 1;
        List<FormsSnapshot.Element> below = new ArrayList<>();
        for (int i = from; i < rows.size(); i++) {
            // a folder marker shifts the text by a character, so "deeper" means at least two
            if (parent != null && indent(rows.get(i)) < indent(parent) + 2) {
                break;
            }
            below.add(rows.get(i));
        }
        int level = below.stream().mapToInt(NavigatorMenu::indent).min().orElse(0);
        return below.stream().filter(r -> indent(r) <= level + 1).toList();
    }

    /** The entry at {@code path}; empty when a name is missing or a folder on the way is closed. */
    public static Optional<FormsSnapshot.Element> find(List<FormsSnapshot.Element> rows, List<String> path) {
        FormsSnapshot.Element at = null;
        for (String wanted : path) {
            at = children(rows, at).stream().filter(r -> name(r).equalsIgnoreCase(wanted)).findFirst().orElse(null);
            if (at == null) {
                return Optional.empty();
            }
        }
        return Optional.ofNullable(at);
    }
}
