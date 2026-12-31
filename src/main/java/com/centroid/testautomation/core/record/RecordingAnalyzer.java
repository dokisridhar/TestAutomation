package com.centroid.testautomation.core.record;

import java.util.ArrayList;
import java.util.List;

/** Turns raw events into meaningful {@link Action}s. Pure logic: no browser, no Forms. */
public final class RecordingAnalyzer {

    private static final long DOUBLE_CLICK_MS = 800;
    /** A real double-click is far quicker; a slower second press on the same Forms spot picks an item in an open list. */
    private static final long FORMS_DOUBLE_CLICK_MS = 300;

    private RecordingAnalyzer() {
    }

    /** A step and the raw events it came from: indexes (inclusive) into {@link Recording#sorted}. */
    public record Step(Action action, int first, int last) {
    }

    public static List<Action> analyze(List<RecordedEvent> raw) {
        return steps(raw).stream().map(Step::action).toList();
    }

    public static List<Step> steps(List<RecordedEvent> raw) {
        List<RecordedEvent> events = coalesceScrolls(Recording.sorted(raw));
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
                    if (RecordedEvent.FORMS.equals(e.source()) && "LIST".equals(e.kind())) {
                        dropPopListClicks(out, e.label());
                        out.add(new Step(new Action(Action.Type.CHOOSE, e.source(), e.window(), e.label(), e.value(), "", false), i, i));
                    } else if ("SELECT".equals(e.kind())) {
                        out.add(new Step(new Action(Action.Type.CHOOSE, e.source(), e.window(), e.label(), e.value(), e.locator(), false), i, i));
                    } else if (!e.label().isBlank() || !e.locator().isBlank()) {
                        out.add(new Step(enter(e, e.value()), i, i));
                    }
                }
                case "SCROLL" -> {
                    String[] dv = e.value().split(":");
                    int notches = dv.length > 1 ? parseNotches(dv[1]) : 1;
                    Step prev = out.isEmpty() ? null : out.get(out.size() - 1);
                    if (prev != null && prev.action().type() == Action.Type.SCROLL && prev.action().label().equals(dv[0])
                            && prev.action().locator().equals(e.locator())) {
                        Action a = prev.action();
                        out.set(out.size() - 1, new Step(new Action(Action.Type.SCROLL, a.source(), a.window(), a.label(),
                                String.valueOf(parseNotches(a.value()) + notches), a.locator(), false), prev.first(), i));
                    } else {
                        out.add(new Step(new Action(Action.Type.SCROLL, e.source(), e.window(), dv[0], String.valueOf(notches), e.locator(), false), i, i));
                    }
                }
                case "CAPTURE" -> out.add(new Step(new Action(Action.Type.CAPTURE, e.source(), e.window(), e.label(), e.value(), e.locator(), false), i, i));
                case "LOGIC" -> out.add(new Step(new Action(Action.Type.LOGIC, "", e.window(), "", e.value(), "", false), i, i));
                case "KEY" -> out.add(new Step(new Action(Action.Type.PRESS, e.source(), e.window(), "", e.value(), "", false), i, i));
                case "DRAG" -> out.add(new Step(new Action(Action.Type.POINTER, e.source(), e.window(), "drag", e.value(), e.locator(), false), i, i));
                case "CLICK" -> {
                    boolean forms = RecordedEvent.FORMS.equals(e.source());
                    if (forms && "TOOL".equals(e.kind()) && !"right".equals(e.value())) {
                        Action press = new Action(Action.Type.TOOL, e.source(), e.window(), e.label(), "", e.locator(), false);
                        boolean twice = lastClick != null && lastClick.type() == Action.Type.TOOL
                                && lastClick.label().equals(e.label()) && lastClickTs != null
                                && e.ts() - lastClickTs < FORMS_DOUBLE_CLICK_MS;
                        if (!twice) {
                            out.add(new Step(press, i, i));
                        }
                        lastClick = press;
                        lastClickTs = e.ts();
                        continue;
                    }
                    if (forms && ("TREE".equals(e.kind()) || "CELL".equals(e.kind())) && !"right".equals(e.value())) {
                        Action.Type type = "TREE".equals(e.kind()) ? Action.Type.TREE : Action.Type.CELL;
                        String how = "double".equals(e.value()) ? "open" : e.value().isEmpty() ? "select" : e.value();
                        // the first press of a double click was noted as a selection: the opening replaces it
                        if ("open".equals(how) && !out.isEmpty() && out.get(out.size() - 1).action().type() == type
                                && out.get(out.size() - 1).action().label().equals(e.label())
                                && lastClickTs != null && e.ts() - lastClickTs < DOUBLE_CLICK_MS) {
                            out.remove(out.size() - 1);
                        }
                        Action press = new Action(type, e.source(), e.window(), e.label(), how, e.locator(), false);
                        out.add(new Step(press, i, i));
                        lastClick = press;
                        lastClickTs = e.ts();
                        continue;
                    }
                    if (forms && "ENTRY".equals(e.kind()) && "double".equals(e.value())) {
                        // the first press selected the entry and was noted as a click: the opening replaces it
                        if (!out.isEmpty() && out.get(out.size() - 1).action().label().equals(e.label())
                                && lastClickTs != null && e.ts() - lastClickTs < DOUBLE_CLICK_MS) {
                            out.remove(out.size() - 1);
                        }
                        out.add(new Step(new Action(Action.Type.ENTRY, e.source(), e.window(), e.label(), "", e.locator(), false), i, i));
                        lastClick = null;
                        lastClickTs = null;
                        continue;
                    }
                    if (RecordedEvent.FORMS.equals(e.source()) && ("double".equals(e.value()) || "right".equals(e.value()))
                            && e.locator().contains(";x:") && !GridSteps.isLineBox(e.kind(), e.label())) {
                        // the first press of a double click was already recorded as a single click: replace it
                        if ("double".equals(e.value()) && !out.isEmpty() && lastClickTs != null && e.ts() - lastClickTs < 800) {
                            Action prev = out.get(out.size() - 1).action();
                            if (prev.type() == Action.Type.SELECT || prev.type() == Action.Type.UNMATCHED) {
                                out.remove(out.size() - 1);
                            }
                        }
                        out.add(new Step(new Action(Action.Type.POINTER, e.source(), e.window(), e.value(), "", e.locator(), false), i, i));
                        lastClick = null;
                        lastClickTs = null;
                        continue;
                    }
                    boolean positioned = RecordedEvent.FORMS.equals(e.source()) && e.locator().contains(";x:")
                            && !isFieldKind(e.kind()) && !"BUTTON".equals(e.kind()) && !"LIST".equals(e.kind())
                            && !"CHECK".equals(e.kind());
                    if (RecordedEvent.FORMS.equals(e.source()) && (e.label().isBlank() || positioned)) {
                        // Forms menus, tabs and toolbar icons are not focusable fields: replay clicks them by position
                        // Forms menus, tabs and toolbar buttons often have no accessible name: never drop them silently
                        if (!isFieldKind(e.kind())) {
                            Action lost = new Action(Action.Type.UNMATCHED, e.source(), e.window(), e.label(), "", e.locator(), false);
                            boolean same = lastClick != null && lastClick.equals(lost) && lastClickTs != null
                                    && e.ts() - lastClickTs < FORMS_DOUBLE_CLICK_MS;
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
                    // one click on a line's box can be reported twice with a different state: the first report counts
                    boolean repeat = lastClick != null && (lastClick.equals(click) || GridSteps.sameBox(lastClick, click)) && lastClickTs != null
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
        return GridSteps.apply(collapseClearField(out), events.size());
    }

    /**
     * A poplist pick was recorded as a click that opened the list and a click on the item. The "chooses" step replaces
     * them: the trailing clicks are removed, back to and including the one that opened this list.
     */
    private static void dropPopListClicks(List<Step> out, String listLabel) {
        int removed = 0;
        while (!out.isEmpty() && removed < 3) {
            Action last = out.get(out.size() - 1).action();
            boolean click = RecordedEvent.FORMS.equals(last.source())
                    && (last.type() == Action.Type.UNMATCHED || last.type() == Action.Type.SELECT);
            if (!click) {
                return;
            }
            out.remove(out.size() - 1);
            removed++;
            if (last.label().trim().equalsIgnoreCase(listLabel.trim())) {
                // the opening click; a second click with this name just before it is the same open/pick pair
                while (!out.isEmpty() && out.get(out.size() - 1).action().label().trim().equalsIgnoreCase(listLabel.trim())
                        && (out.get(out.size() - 1).action().type() == Action.Type.UNMATCHED
                                || out.get(out.size() - 1).action().type() == Action.Type.SELECT)) {
                    out.remove(out.size() - 1);
                }
                return;
            }
        }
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

    /** Largest number of notches one scroll step may hold; a trackpad swipe sends hundreds of tiny events. */
    static final int MAX_SCROLL_NOTCHES = 30;

    /**
     * A wheel turn or trackpad swipe arrives as many SCROLL events. Events less than 700 ms apart become one event with the
     * net movement on the main axis (the other axis is noise from a diagonal swipe). A swipe that nets to zero is dropped.
     */
    static List<RecordedEvent> coalesceScrolls(List<RecordedEvent> events) {
        List<RecordedEvent> out = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) {
            RecordedEvent e = events.get(i);
            if (!"SCROLL".equals(e.type())) {
                out.add(e);
                continue;
            }
            int vert = 0;
            int horiz = 0;
            long last = e.ts();
            int j = i;
            for (; j < events.size(); j++) {
                RecordedEvent n = events.get(j);
                if (!"SCROLL".equals(n.type()) || n.ts() - last > 700) {
                    break;
                }
                last = n.ts();
                String[] dv = n.value().split(":");
                int k = dv.length > 1 ? parseNotches(dv[1]) : 1;
                switch (dv[0]) {
                    case "down" -> vert += k;
                    case "up" -> vert -= k;
                    case "right" -> horiz += k;
                    case "left" -> horiz -= k;
                    default -> { }
                }
            }
            i = j - 1;
            boolean sideways = Math.abs(horiz) > Math.abs(vert);
            int net = sideways ? horiz : vert;
            if (net != 0) {
                String dir = sideways ? (net > 0 ? "right" : "left") : (net > 0 ? "down" : "up");
                out.add(new RecordedEvent(e.ts(), e.source(), e.type(), e.kind(), e.window(), e.label(),
                        dir + ":" + Math.min(Math.abs(net), MAX_SCROLL_NOTCHES), e.locator(), e.shot()));
            }
        }
        return out;
    }

    private static int parseNotches(String s) {
        try {
            return Math.max(1, Integer.parseInt(s.trim()));
        } catch (NumberFormatException e) {
            return 1;
        }
    }
}
