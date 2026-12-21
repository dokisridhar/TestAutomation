package com.centroid.testautomation.pages.web;

import com.centroid.testautomation.core.web.BaseWebPage;

import java.util.List;
import java.util.Map;

/** DRAFT generated from the 'create_pr_and_autocreate_po' recording. Review the locators before relying on them. */
public class CreatePrAndAutocreatePoWebPage extends BaseWebPage implements RecordedWebFlow {

    private static final Map<String, List<String>> CLICKS = Map.ofEntries(
            Map.entry("Purchasing, Vision Operations (USA)", List.of("xpath=//a[normalize-space(.)='Purchasing, Vision Operations (USA)']", "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Purchasing, Vision Operations (USA)' or @value='Purchasing, Vision Operations (USA)' or @title='Purchasing, Vision Operations (USA)' or @alt='Purchasing, Vision Operations (USA)']")),
            Map.entry("Purchasing, Vision Operations (USA) › Requisitions", List.of("xpath=//a[normalize-space(.)='Requisitions']", "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Requisitions' or @value='Requisitions' or @title='Requisitions' or @alt='Requisitions']")),
            Map.entry("Purchasing, Vision Operations (USA) › Requisitions › Requisitions", List.of("xpath=//a[normalize-space(.)='Requisitions']", "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Requisitions' or @value='Requisitions' or @title='Requisitions' or @alt='Requisitions']")));
    private static final Map<String, List<String>> FIELDS = Map.of();

    public void select(String label) {
        if (selectTreeIfPath(label)) {
            return; // a menu-tree path: folders are expanded only when closed
        }
        click(locate(CLICKS, label), label);
    }

    public void enter(String label, String value) {
        type(locate(FIELDS, label), value, label);
    }

    public void enterSecret(String label, String secret) {
        typeSecret(locate(FIELDS, label), secret, label);
    }

    /** Reads the field (the focused one when the label is blank) and keeps it for the report and later steps. */
    @Override
    public void capture(String label, String name) {
        capture(FIELDS.getOrDefault(label, List.of()), label, name);
    }

    public void choose(String label, String visibleText) {
        choose(locate(FIELDS, label), visibleText, label);
    }

    /** First recorded locator that is visible; when none is, the run stops with a no-valid-responsibility message. */
    private String locate(Map<String, List<String>> table, String label) {
        List<String> candidates = table.get(label);
        if (candidates == null) {
            throw new IllegalArgumentException("No recorded target named '" + label + "'");
        }
        return firstVisibleOrFail(candidates, label);
    }
}
