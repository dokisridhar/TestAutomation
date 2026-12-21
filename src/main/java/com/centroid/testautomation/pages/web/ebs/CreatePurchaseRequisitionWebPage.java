package com.centroid.testautomation.pages.web.ebs;

import com.centroid.testautomation.core.web.BaseWebPage;
import com.centroid.testautomation.pages.web.RecordedWebFlow;

import java.util.List;
import java.util.Map;

/** DRAFT generated from the 'create_purchase_requisition' recording. Review the locators before relying on them. */
public class CreatePurchaseRequisitionWebPage extends BaseWebPage implements RecordedWebFlow {

    private static final Map<String, List<String>> CLICKS = Map.ofEntries(
            Map.entry("Requisitions", List.of("xpath=//a[normalize-space(.)='Requisitions']", "xpath=//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Requisitions' or @value='Requisitions' or @title='Requisitions' or @alt='Requisitions']")));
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
