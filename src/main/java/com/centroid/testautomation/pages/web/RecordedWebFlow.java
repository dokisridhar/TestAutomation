package com.centroid.testautomation.pages.web;

/**
 * The web page object of one recorded flow. The shared recorded-flow steps find it by the scenario's
 * {@code @flow:<name>} tag (class {@code <Name>WebPage}), so step texts never carry the flow name.
 */
public interface RecordedWebFlow {

    void select(String label);

    void enter(String label, String value);

    void enterSecret(String label, String secret);

    void choose(String label, String visibleText);

    void press(String key);

    /** Reads the field (the focused one when {@code label} is blank) and keeps it as {@code name} for the report. */
    default void capture(String label, String name) {
        throw new UnsupportedOperationException("This page object was generated before value capture existed. Re-generate it from the recording.");
    }
}
