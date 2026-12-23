package com.centroid.testautomation.pages.web;

import com.centroid.testautomation.core.web.BaseWebPage;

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
        capture(label.isBlank() ? List.of() : List.of(field(label)), label, name);
    }

    private String field(String label) {
        String q = quote(label);
        String control = "*[self::input or self::select or self::textarea]";
        return firstVisibleOrFail(List.of("xpath=//" + control + "[@id=//label[normalize-space(.)=" + q + "]/@for]",
                "xpath=//" + control + "[@title=" + q + " or @aria-label=" + q + " or @name=" + q + "]"), label);
    }

    /** An XPath string literal. */
    private static String quote(String text) {
        return text.contains("'") ? "\"" + text + "\"" : "'" + text + "'";
    }
}
