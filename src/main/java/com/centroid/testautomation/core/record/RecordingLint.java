package com.centroid.testautomation.core.record;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Finds likely problems in a recording's steps so the GUI can offer a cleanup. Pure logic. */
public final class RecordingLint {

    private static final Pattern FIXED_DATE = Pattern.compile(
            "(?i)\\d{1,2}[-/ ](jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec|\\d{1,2})[-/ ]\\d{2,4}|\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern DIGITS = Pattern.compile("\\d{4,}");

    private RecordingLint() {
    }

    /**
     * @param from first step (1-based); to last step
     * @param fix  "delete" when the GUI can fix it by deleting steps from..to, otherwise "" (needs a manual change)
     */
    public record Issue(String code, String level, int from, int to, String message, String fix) {
    }

    public static List<Issue> check(List<Action> steps) {
        List<Issue> out = new ArrayList<>();
        int tabRun = 0;
        for (int i = 0; i < steps.size(); i++) {
            Action a = steps.get(i);
            int n = i + 1;
            boolean tab = a.type() == Action.Type.PRESS && "Tab".equalsIgnoreCase(a.value());
            tabRun = tab ? tabRun + 1 : 0;
            if (tab && tabRun == 4) {
                int end = n;
                while (end < steps.size() && isTab(steps.get(end))) {
                    end++;
                }
                out.add(new Issue("TAB_RUN", "info", n - 3, end, "Tab pressed " + (end - n + 4)
                        + " times in a row: fragile if the screen layout changes. Name the target field instead if you can.", ""));
            }
            if (i > 0 && !tab && a.type() == Action.Type.SELECT && same(a, steps.get(i - 1))) {
                out.add(new Issue("DUPLICATE", "warn", n, n, "Same click as the step before (\"" + a.label()
                        + "\"): probably a double-click or a repeated event.", "delete"));
            }
            if (a.isForms() && a.type() == Action.Type.SELECT && !a.label().isBlank() && suspiciousLabel(a.label())) {
                out.add(new Issue("BAD_LABEL", "warn", n, n, "Click named \"" + a.label()
                        + "\" looks like a misread name (OCR). Check the screenshot, then re-record this step or delete it.", ""));
            }
            if (a.isForms() && a.window().isBlank() && a.type() != Action.Type.OPEN_FORMS && a.type() != Action.Type.LOGIC
                    && a.type() != Action.Type.CAPTURE) {
                out.add(new Issue("NO_WINDOW", "info", n, n, "The Forms window title is empty, so replay cannot check which window it is in.", ""));
            }
            if (a.type() == Action.Type.ENTER && !a.secret()) {
                if (FIXED_DATE.matcher(a.value()).find()) {
                    out.add(new Issue("FIXED_DATE", "warn", n, n, "Fixed date \"" + a.value()
                            + "\": it will be in the past later. Use a parameter or a relative date.", ""));
                } else if (DIGITS.matcher(a.value()).matches()) {
                    out.add(new Issue("FIXED_NUMBER", "info", n, n, "Fixed number \"" + a.value()
                            + "\": if it came from an earlier step, use {variable} (a captured value) instead.", ""));
                }
            }
            if (a.type() == Action.Type.SELECT && a.isForms() && a.label().matches("(?i).*list of values.*|.*\\bList\\b.*")
                    && i + 1 < steps.size() && steps.get(i + 1).type() == Action.Type.SELECT) {
                out.add(new Issue("NO_VALUE", "info", n, n, "List field \"" + a.label()
                        + "\" is clicked but no value is chosen or typed afterwards.", ""));
            }
        }
        return out;
    }

    private static boolean isTab(Action a) {
        return a.type() == Action.Type.PRESS && "Tab".equalsIgnoreCase(a.value());
    }

    private static boolean same(Action a, Action b) {
        return a.type() == b.type() && a.source().equals(b.source()) && a.window().equals(b.window())
                && a.label().equals(b.label()) && a.value().equals(b.value()) && a.locator().equals(b.locator());
    }

    static boolean suspiciousLabel(String label) {
        String t = label.trim();
        long letters = t.chars().filter(Character::isLetter).count();
        return letters < 3 || (letters == t.length() && t.length() <= 12 && Character.isLowerCase(t.charAt(0))
                && t.chars().skip(1).anyMatch(Character::isUpperCase));
    }
}
