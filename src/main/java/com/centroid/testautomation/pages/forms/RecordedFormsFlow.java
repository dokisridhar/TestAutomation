package com.centroid.testautomation.pages.forms;

/**
 * The Forms page object of one recorded flow. The shared recorded-flow steps find it by the scenario's
 * {@code @flow:<name>} tag (class {@code <Name>FormsPage}), so step texts never carry the flow name.
 */
public interface RecordedFormsFlow {

    void awaitLaunch();

    void select(String window, String label);

    void enter(String window, String label, String value);

    void enterSecret(String window, String label, String secret);

    void chooseMenu(String path, String positions, String key);

    void clickAtPosition(int x, int y);

    void clickAtPosition(String label, int x, int y);

    void pointerAtPosition(String gesture, int x, int y, int toX, int toY);

    void scrollAtPosition(String direction, int notches, int x, int y);

    void press(String keyName);

    void clearField();

    /** Reads the field (the focused one when {@code label} is blank) and keeps it as {@code name} for the report. */
    String capture(String window, String label, String name);
}
