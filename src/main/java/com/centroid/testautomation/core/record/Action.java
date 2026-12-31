package com.centroid.testautomation.core.record;

/**
 * A meaningful step derived from raw events (typed characters merged, focus clicks dropped, login collapsed).
 *
 * @param secret true when the value is a secret: it is never stored, the generated step reads it from configuration
 */
public record Action(Type type, String source, String window, String label, String value, String locator, boolean secret) {

    public enum Type { LOGIN, SELECT, ENTER, CHOOSE, PRESS, OPEN_FORMS, UNMATCHED, MENU, CAPTURE, LOGIC, SCROLL, POINTER, GRID, TOOL, ENTRY, TREE, CELL }
    // TREE: a tree entry, label = its path, value = select, open, expand or collapse
    // CELL: a grid cell, label = "Column = value" or "Column # row", value = select or open
    // TOOL: a toolbar button, label = its name. ENTRY: a list entry opened by double click, label = its name
    // POINTER: label = double, right or drag; value = the end position "x,y" of a drag; locator = where it happened
    // SCROLL: label = up, down, left or right; value = notches; locator = the position of the pointer
    // LOGIC: value = a complete step written as is (a condition, exit or message capture); source is not used
    // GRID (multi-record block): label = all, tick or untick (value = line number), new (value = the field the new
    //       line starts in), or last (the last line is entered)
    // CAPTURE: label = field label (blank = the focused field), value = the name the value is kept under

    public boolean isForms() {
        return RecordedEvent.FORMS.equals(source);
    }
}
