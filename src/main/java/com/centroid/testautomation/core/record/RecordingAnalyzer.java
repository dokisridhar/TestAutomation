package com.centroid.testautomation.core.record;

import java.util.ArrayList;
import java.util.List;

/** Turns raw events into meaningful {@link Action}s. Pure logic: no browser, no Forms. */
public final class RecordingAnalyzer {

    private static final long DOUBLE_CLICK_MS = 800;

    private RecordingAnalyzer() {
    }

    /** A step and the raw events it came from: indexes (inclusive) into {@link Recording#sorted}. */
    public record Step(Action action, int first, int last) {
    }

    public static List<Action> analyze(List<RecordedEvent> raw) {
        return steps(raw).stream().map(Step::action).toList();
    }

    public static List<Step> steps(List<RecordedEvent> raw) {
        List<RecordedEvent> events = Recording.sorted(raw);
        List<Step> out = new ArrayList<>();
        int typingFirst = 0;
        int typingLast = 0;
        StringBuilder typed = new StringBuilder();
        RecordedEvent typing = null;
        Long lastClickTs = null;
        Action lastClick = null;

        for (int i = 0; i < events.size(); i++) {
            RecordedEvent e = events.get(i);
            if (typing != null && !(isChar(e) && sameField(typing, e))) {
                out.add(new Step(enter(typing, typed.toString()), typingFirst, typingLast));
                typed.setLength(0);
                typing = null;
            }
            if (RecordedEvent.OAF.equals(e.source()) && "CHANGE".equals(e.type()) && "PASSWORD".equals(e.kind())) {
                i = collapseLogin(events, i, out);
                continue;
            }
            if (isChar(e)) {
                if (typing == null) {
                    typingFirst = i;
                }
                typingLast = i;
                typing = e;
                typed.append(e.value());
                continue;
            }
            switch (e.type()) {
                case "CHANGE" -> {
                    if ("SELECT".equals(e.kind())) {
                        out.add(new Step(new Action(Action.Type.CHOOSE, e.source(), e.window(), e.label(), e.value(), e.locator(), false), i, i));
                    } else if (!e.label().isBlank() || !e.locator().isBlank()) {
                        out.add(new Step(enter(e, e.value()), i, i));
                    }
                }
                case "CAPTURE" -> out.add(new Step(new Action(Action.Type.CAPTURE, e.source(), e.window(), e.label(), e.value(), e.locator(), false), i, i));
                case "LOGIC" -> out.add(new Step(new Action(Action.Type.LOGIC, "", e.window(), "", e.value(), "", false), i, i));
                case "KEY" -> out.add(new Step(new Action(Action.Type.PRESS, e.source(), e.window(), "", e.value(), "", false), i, i));
                case "CLICK" -> {
                    boolean positioned = RecordedEvent.FORMS.equals(e.source()) && e.locator().contains(";x:")
                            && !isFieldKind(e.kind()) && !"BUTTON".equals(e.kind()) && !"LIST".equals(e.kind())
                            && !"CHECK".equals(e.kind());
                    if (RecordedEvent.FORMS.equals(e.source()) && (e.label().isBlank() || positioned)) {
                        // Forms menus, tabs and toolbar icons are not focusable fields: replay clicks them by position
                        // Forms menus, tabs and toolbar buttons often have no accessible name: never drop them silently
                        if (!isFieldKind(e.kind())) {
                            Action lost = new Action(Action.Type.UNMATCHED, e.source(), e.window(), e.label(), "", e.locator(), false);
                            boolean same = lastClick != null && lastClick.equals(lost) && lastClickTs != null
                                    && e.ts() - lastClickTs < DOUBLE_CLICK_MS;
                            if (!same) {
                                out.add(new Step(lost, i, i));
                            }
                            lastClick = lost;
                            lastClickTs = e.ts();
                        }
                        continue;
                    }
                    if (!isClickAction(e)) {
                        continue;
                    }
                    Action click = new Action(Action.Type.SELECT, e.source(), e.window(), e.label(), "", e.locator(), false);
                    boolean repeat = lastClick != null && lastClick.equals(click) && lastClickTs != null
                            && e.ts() - lastClickTs < DOUBLE_CLICK_MS;
                    if (!repeat) {
                        out.add(new Step(click, i, i));
                    }
                    lastClick = click;
                    lastClickTs = e.ts();
                }
                default -> { }
            }
        }
        if (typing != null) {
            out.add(new Step(enter(typing, typed.toString()), typingFirst, typingLast));
        }
        return collapseClearField(out);
    }

    /** The key that clears the current field in Oracle Forms (Edit > Clear > Field). */
    public static final String CLEAR_FIELD_KEY = "F5";
    public static final String CLEAR_FIELD_LABEL = "clear field";

    private static final java.util.Set<String> CURSOR_KEYS = java.util.Set.of("left", "right", "home", "end",
            "shift+left", "shift+right", "shift+home", "shift+end", "ctrl+a");
    private static final java.util.Set<String> DELETE_KEYS = java.util.Set.of("backspace", "delete");

    private static String keyOf(Step s) {
        Action a = s.action();
        return a.type() == Action.Type.PRESS && a.isForms() ? a.value().trim().toLowerCase(java.util.Locale.ROOT) : "";
    }

    /**
     * A person who clears a Forms field by hand moves the cursor, selects the text (Shift+Right or Ctrl+A) and deletes it,
     * which the recorder captures as dozens of key presses. That run (cursor and selection keys, at least one of them a
     * selection, ending in Backspace or Delete, all in one window) becomes one "clear field" press. Moving the cursor
     * and deleting a single character, with no selection, is left as recorded.
     */
    static List<Step> collapseClearField(List<Step> steps) {
        List<Step> out = new ArrayList<>();
        int i = 0;
        while (i < steps.size()) {
            int j = i;
            boolean selects = false;
            while (j < steps.size() && CURSOR_KEYS.contains(keyOf(steps.get(j)))
                    && steps.get(j).action().window().equals(steps.get(i).action().window())) {
                selects |= keyOf(steps.get(j)).startsWith("shift+") || keyOf(steps.get(j)).equals("ctrl+a");
                j++;
            }
            if (j > i && selects && j < steps.size() && DELETE_KEYS.contains(keyOf(steps.get(j)))
                    && steps.get(j).action().window().equals(steps.get(i).action().window())) {
                Action first = steps.get(i).action();
                out.add(new Step(new Action(Action.Type.PRESS, first.source(), first.window(), CLEAR_FIELD_LABEL,
                        CLEAR_FIELD_KEY, "", false), steps.get(i).first(), steps.get(j).last()));
                i = j + 1;
            } else {
                out.add(steps.get(i));
                i++;
            }
        }
        return out;
    }

    private static boolean isChar(RecordedEvent e) {
        return "CHAR".equals(e.type());
    }

    private static boolean sameField(RecordedEvent a, RecordedEvent b) {
        return a.window().equals(b.window()) && a.label().equals(b.label());
    }

    /** Clicks on text fields only move the focus; the value that follows is the real action. */
    private static boolean isClickAction(RecordedEvent e) {
        if (e.label().isBlank() && e.locator().isBlank()) {
            return false;
        }
        return switch (e.kind()) {
            case "TEXT", "PASSWORD", "FIELD" -> false;
            default -> true;
        };
    }

    private static boolean isFieldKind(String kind) {
        return "TEXT".equals(kind) || "PASSWORD".equals(kind) || "FIELD".equals(kind);
    }

    private static Action enter(RecordedEvent e, String value) {
        boolean secret = e.isSecret();
        return new Action(Action.Type.ENTER, e.source(), e.window(), e.label(), secret ? "" : value, e.locator(), secret);
    }

    /**
     * The user typed a user name and a password on the login page. Replaces that whole stretch (the previous text
     * change, the password, and the click that submits) by one LOGIN action that reads credentials from configuration.
     */
    private static int collapseLogin(List<RecordedEvent> events, int passwordIndex, List<Step> out) {
        int back = out.size() - 1;
        int start = passwordIndex;
        if (back >= 0 && out.get(back).action().type() == Action.Type.ENTER && !out.get(back).action().secret()) {
            start = out.remove(back).first();
        }
        int end = passwordIndex;
        for (int j = passwordIndex + 1; j < events.size(); j++) {
            RecordedEvent n = events.get(j);
            if (RecordedEvent.OAF.equals(n.source()) && "CLICK".equals(n.type())
                    && n.window().equals(events.get(passwordIndex).window())
                    && ("BUTTON".equals(n.kind()) || "LINK".equals(n.kind()))) {
                end = j;
                break;
            }
            if (!RecordedEvent.OAF.equals(n.source()) || "CHANGE".equals(n.type())) {
                break;
            }
        }
        out.add(new Step(new Action(Action.Type.LOGIN, RecordedEvent.OAF, events.get(passwordIndex).window(), "", "", "", true), start, end));
        return end;
    }
}
