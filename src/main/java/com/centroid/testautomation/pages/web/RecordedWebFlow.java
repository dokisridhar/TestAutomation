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
}
