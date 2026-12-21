package com.centroid.testautomation.pages.web;

import com.centroid.testautomation.core.web.BaseWebPage;

import java.util.List;
import java.util.Map;

/** DRAFT generated from the 'view_item_details' recording. Review the locators before relying on them. */
public class ViewItemDetailsWebPage extends BaseWebPage implements RecordedWebFlow {

    private static final Map<String, List<String>> CLICKS = Map.ofEntries(
            Map.entry("Purchasing, Vision Operations (USA)", List.of("xpath=//a[normalize-space(.)='Purchasing, Vision Operations (USA)']", "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Purchasing, Vision Operations (USA)' or @value='Purchasing, Vision Operations (USA)' or @title='Purchasing, Vision Operations (USA)' or @alt='Purchasing, Vision Operations (USA)']")),
            Map.entry("Items", List.of("xpath=//a[normalize-space(.)='Items']", "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Items' or @value='Items' or @title='Items' or @alt='Items']")),
            Map.entry("Master Items", List.of("xpath=//a[normalize-space(.)='Master Items']", "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Master Items' or @value='Master Items' or @title='Master Items' or @alt='Master Items']")));
    private static final Map<String, List<String>> FIELDS = Map.of();

    public void select(String label) {
        click(locate(CLICKS, label), label);
    }

    public void enter(String label, String value) {
        type(locate(FIELDS, label), value, label);
    }

    public void enterSecret(String label, String secret) {
        typeSecret(locate(FIELDS, label), secret, label);
    }

    public void choose(String label, String visibleText) {
        choose(locate(FIELDS, label), visibleText, label);
    }

    /** First recorded locator that is visible; if none shows, the run stops with a "no valid responsibility / not found" message. */
    private String locate(Map<String, List<String>> table, String label) {
        List<String> candidates = table.get(label);
        if (candidates == null) {
            throw new IllegalArgumentException("No recorded target named '" + label + "'");
        }
        return firstVisibleOrFail(candidates, label);
    }
}
