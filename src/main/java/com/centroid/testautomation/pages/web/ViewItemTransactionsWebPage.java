package com.centroid.testautomation.pages.web;

import com.centroid.testautomation.core.web.BaseWebPage;

import java.util.List;
import java.util.Map;

/** DRAFT generated from the 'view_item_transactions' recording. Review the locators before relying on them. */
public class ViewItemTransactionsWebPage extends BaseWebPage implements RecordedWebFlow {

    private static final Map<String, List<String>> CLICKS = Map.ofEntries(
            Map.entry("Inventory, Vision Operations (USA)", List.of("xpath=//a[normalize-space(.)='Inventory, Vision Operations (USA)']", "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Inventory, Vision Operations (USA)' or @value='Inventory, Vision Operations (USA)' or @title='Inventory, Vision Operations (USA)' or @alt='Inventory, Vision Operations (USA)']")),
            Map.entry("Transactions", List.of("xpath=//a[normalize-space(.)='Transactions']", "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Transactions' or @value='Transactions' or @title='Transactions' or @alt='Transactions']")),
            Map.entry("Material Transactions", List.of("xpath=//a[normalize-space(.)='Material Transactions']", "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Material Transactions' or @value='Material Transactions' or @title='Material Transactions' or @alt='Material Transactions']")));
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

    /** First recorded locator that is visible; when none is, the run stops with a no-valid-responsibility message. */
    private String locate(Map<String, List<String>> table, String label) {
        List<String> candidates = table.get(label);
        if (candidates == null) {
            throw new IllegalArgumentException("No recorded target named '" + label + "'");
        }
        return firstVisibleOrFail(candidates, label);
    }
}
