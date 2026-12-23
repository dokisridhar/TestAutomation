package com.centroid.testautomation.pages.web;

import com.centroid.testautomation.core.web.BaseWebPage;
import com.centroid.testautomation.core.web.RecordedTargetNotFoundException;

import java.util.List;

/** Web actions for a test that names no recording: links, buttons and fields are found by their visible name. */
public class GenericWebPage extends BaseWebPage implements RecordedWebFlow {

    public void select(String label) {
        if (selectTreeIfPath(label)) {
            return;
        }
        String q = quote(label);
        click(firstVisibleOrFail(List.of("xpath=//a[normalize-space(.)=" + q + "]",
                "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)=" + q
                        + " or @value=" + q + " or @title=" + q + " or @alt=" + q + "]"), label), label);
    }

    public void enter(String label, String value) {
        type(field(label), value, label);
    }

    public void enterSecret(String label, String secret) {
        typeSecret(field(label), secret, label);
    }

    public void choose(String label, String visibleText) {
        choose(field(label), visibleText, label);
    }

    @Override
    public void capture(String label, String name) {
        // No field() here: a captured value is often read-only text, which the label lookup in the base class finds.
        capture(List.of(), label, name);
    }

    private String field(String label) {
        return firstVisibleOrFail(fieldLocators(label), label, () -> new RecordedTargetNotFoundException(
                "No field labelled '" + label + "' on the page. Stopping the test."));
    }

    /** Locators for an input, list or text area, most precise first. */
    static List<String> fieldLocators(String label) {
        String q = quote(label);
        String control = "*[self::input[not(@type='hidden')] or self::select or self::textarea]";
        // A label that is only text in a table cell (JTF pages): the control in the next cell that is not a spacer.
        // Not "the next control on the page", which would type into another field when this one is read-only.
        String cell = "//*[self::label or self::span or self::td or self::th][normalize-space(.)=" + q
                + " or normalize-space(.)=" + quote(label + ":") + "]/ancestor-or-self::*[self::td or self::th][1]";
        return List.of("xpath=//" + control + "[@id=//label[normalize-space(.)=" + q + "]/@for]",
                "xpath=//" + control + "[@title=" + q + " or @aria-label=" + q + " or @name=" + q + "]",
                "xpath=(" + cell + "/following-sibling::*[normalize-space(.)!='' or .//" + control + "][1]//" + control
                        + ")[1]");
    }

    /** An XPath string literal. */
    private static String quote(String text) {
        return text.contains("'") ? "\"" + text + "\"" : "'" + text + "'";
    }
}
