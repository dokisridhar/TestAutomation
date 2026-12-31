package com.centroid.testautomation.core.forms;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

/**
 * Immutable view of the Oracle Forms UI as reported by the in-JVM Forms agent: the visible windows, fields,
 * buttons, lists, checkboxes and labels with their accessible names, text values and focus.
 *
 * <p>Pure parsing and querying logic - no desktop or network access - so it can be unit tested.
 * Names are matched case-insensitively after trimming. Grid rows of a multi-record block are separate fields
 * sharing one label; they are returned top to bottom.
 */
public final class FormsSnapshot {

    /** One visible Forms component. Coordinates are relative to the top-level Forms window. */
    public record Element(String kind, String window, String label, String text,
                          int x, int y, int width, int height, boolean enabled, boolean focused, String type,
                          String role) {
        /** Same element without a reported accessible role (older agents). */
        public Element(String kind, String window, String label, String text,
                       int x, int y, int width, int height, boolean enabled, boolean focused, String type) {
            this(kind, window, label, text, x, y, width, height, enabled, focused, type, "");
        }

        public Element withKind(String newKind) {
            return new Element(newKind, window, label, text, x, y, width, height, enabled, focused, type, role);
        }
    }

    private static final int COLUMNS = 11;

    private final List<Element> elements;

    private FormsSnapshot(List<Element> elements) {
        this.elements = List.copyOf(elements);
    }

    /** Parses the agent's tab-separated lines; blank, {@code ERROR} and malformed lines are skipped. */
    public static FormsSnapshot parse(List<String> lines) {
        List<Element> parsed = new ArrayList<>();
        for (String line : lines) {
            if (line.isBlank() || line.startsWith("ERROR")) {
                continue;
            }
            String[] c = line.split("\t", -1);
            if (c.length < COLUMNS) {
                continue;
            }
            try {
                parsed.add(new Element(c[0], c[1], c[2], c[3],
                        Integer.parseInt(c[4]), Integer.parseInt(c[5]),
                        Integer.parseInt(c[6]), Integer.parseInt(c[7]),
                        Boolean.parseBoolean(c[8]), Boolean.parseBoolean(c[9]), c[10],
                        c.length > COLUMNS ? c[COLUMNS] : ""));
            } catch (NumberFormatException e) {
                // malformed geometry: ignore this line
            }
        }
        return new FormsSnapshot(parsed);
    }

    public List<Element> elements() {
        return elements;
    }

    /** A copy with every element passed through {@code mapper} (used to resolve UNKNOWN kinds from learned knowledge). */
    public FormsSnapshot map(java.util.function.UnaryOperator<Element> mapper) {
        return new FormsSnapshot(elements.stream().map(mapper).toList());
    }

    /**
     * The smallest named component that contains the window-relative point {@code (x, y)}: the field, button, list or
     * row under a click. Windows and plain labels are ignored (a click on text next to a field is not a click on it).
     */
    public Optional<Element> elementAt(int x, int y) {
        // Windows are listed front to back. Only the front-most window under the point can have been clicked: a
        // field of a window hidden behind it must not give the click its name.
        String front = elements.stream()
                .filter(e -> "WINDOW".equals(e.kind()) && e.width() > 0 && e.height() > 0
                        && x >= e.x() && x < e.x() + e.width() && y >= e.y() && y < e.y() + e.height())
                .map(Element::label)
                .findFirst().orElse(null);
        return elements.stream()
                .filter(e -> !"WINDOW".equals(e.kind()) && !"LABEL".equals(e.kind()))
                .filter(e -> front == null || front.equals(e.window()))
                .filter(e -> e.label() != null && !e.label().isBlank() && e.width() > 0 && e.height() > 0)
                .filter(e -> x >= e.x() && x < e.x() + e.width() && y >= e.y() && y < e.y() + e.height())
                .min(Comparator.comparingLong(e -> (long) e.width() * e.height()));
    }

    /** Titles of the visible Forms windows, in the order reported. */
    public List<String> windows() {
        return new ArrayList<>(new LinkedHashSet<>(elements.stream()
                .filter(e -> "WINDOW".equals(e.kind()))
                .map(Element::label)
                .toList()));
    }

    public boolean hasWindow(String title) {
        return windows().stream().anyMatch(w -> same(w, title));
    }

    private static final java.util.regex.Pattern ALT_HINT = java.util.regex.Pattern.compile("(?i)\\s+ALT\\s+\\S$");
    private static final java.util.regex.Pattern LOV_SUFFIX =
            java.util.regex.Pattern.compile("((\\s+REQUIRED)?\\s*(?i:List (of )?Values)(:.*)?|\\s+REQUIRED:.*)$");

    /**
     * A label without what Forms adds: a button's "ALT x" hint and, on a field, "List of Values" or (flexfield) "REQUIRED List
     * Values: description", or on a read-only segment "REQUIRED: description". Must match the agent's own rule, so a step can name just "Department" or "OK".
     */
    public static String baseLabel(String label) {
        String t = label == null ? "" : label.trim();
        t = ALT_HINT.matcher(t).replaceFirst("");
        return LOV_SUFFIX.matcher(t).replaceFirst("").trim();
    }

    public static boolean sameLabel(String a, String b) {
        return a != null && b != null && baseLabel(a).equalsIgnoreCase(baseLabel(b));
    }

    /** Fields of one label inside one window, top to bottom (one entry per visible grid row). */
    public List<Element> fields(String window, String label) {
        return elements.stream()
                .filter(e -> "FIELD".equals(e.kind()) || "LIST".equals(e.kind()))
                .filter(e -> same(e.window(), window) && sameLabel(e.label(), label))
                .sorted(Comparator.comparingInt(Element::y).thenComparingInt(Element::x))
                .toList();
    }

    /** Non-blank values of a field label inside a window, top to bottom. */
    public List<String> values(String window, String label) {
        return fields(window, label).stream()
                .map(e -> e.text().trim())
                .filter(t -> !t.isEmpty())
                .toList();
    }

    /**
     * Text of the first field labelled {@code label} in a window whose title starts with {@code windowPrefix}
     * (case-insensitive), or an empty string. Used where the full window title varies, e.g. the Navigator title
     * contains the responsibility name.
     */
    public String valueInWindowStartingWith(String windowPrefix, String label) {
        String prefix = windowPrefix.trim().toLowerCase(java.util.Locale.ROOT);
        return elements.stream()
                .filter(e -> ("FIELD".equals(e.kind()) || "LIST".equals(e.kind()))
                        && e.window() != null && e.window().trim().toLowerCase(java.util.Locale.ROOT).startsWith(prefix)
                        && same(e.label(), label))
                .map(e -> e.text().trim())
                .findFirst()
                .orElse("");
    }

    /** Rows of a list / list of values in a window, top to bottom; the label holds the row text, e.g. {@code Code:D1 Name:...}. */
    public List<Element> rows(String window) {
        return elements.stream()
                .filter(e -> "ROW".equals(e.kind()) && same(e.window(), window))
                .sorted(Comparator.comparingInt(Element::y))
                .toList();
    }

    /** The highlighted row of a list in a window, if any. */
    public Optional<Element> selectedRow(String window) {
        return rows(window).stream().filter(e -> "selected".equals(e.text())).findFirst();
    }

    /** True when a list row starts with {@code Code:<code>} (the first column of an organization LOV). */
    public static boolean rowHasCode(Element row, String code) {
        String label = row.label().trim();
        String prefix = "Code:" + code.trim();
        return label.regionMatches(true, 0, prefix, 0, prefix.length())
                && (label.length() == prefix.length() || Character.isWhitespace(label.charAt(prefix.length())));
    }

    public Optional<Element> button(String window, String label) {
        return elements.stream()
                .filter(e -> "BUTTON".equals(e.kind()) && same(e.window(), window) && same(e.label(), label))
                .findFirst();
    }

    /** True when a component inside the window currently owns the keyboard focus. */
    public boolean hasFocusIn(String window) {
        return elements.stream().anyMatch(e -> e.focused() && same(e.window(), window));
    }

    /**
     * All field/list text of a window as plain text, one line per grid row (fields sharing a y position are
     * joined by a space, left to right). This is the agent's equivalent of an OCR read of the window.
     */
    public String windowText(String window) {
        List<Element> fields = elements.stream()
                .filter(e -> ("FIELD".equals(e.kind()) || "LIST".equals(e.kind())) && same(e.window(), window))
                .filter(e -> !e.text().isBlank())
                .sorted(Comparator.comparingInt(Element::y).thenComparingInt(Element::x))
                .toList();
        StringBuilder out = new StringBuilder();
        int currentY = Integer.MIN_VALUE;
        for (Element e : fields) {
            if (e.y() != currentY) {
                if (out.length() > 0) {
                    out.append('\n');
                }
                currentY = e.y();
            } else {
                out.append(' ');
            }
            out.append(e.text().trim());
        }
        return out.toString();
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && a.trim().equalsIgnoreCase(b.trim());
    }
}
