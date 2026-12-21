package com.centroid.testautomation.pages.web;

import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.core.web.BaseWebPage;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.openqa.selenium.By;
import org.openqa.selenium.support.ui.Select;

/** DRAFT generated from the 'view_item_transactions' recording. Review the locators before relying on them. */
public class ViewItemTransactionsWebPage extends BaseWebPage implements RecordedWebFlow {

    private static final Map<String, List<By>> CLICKS = Map.ofEntries(
            Map.entry("Inventory, Vision Operations (USA)", List.of(By.linkText("Inventory, Vision Operations (USA)"), By.xpath("//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Inventory, Vision Operations (USA)' or @value='Inventory, Vision Operations (USA)' or @title='Inventory, Vision Operations (USA)' or @alt='Inventory, Vision Operations (USA)']"))),
            Map.entry("Transactions", List.of(By.linkText("Transactions"), By.xpath("//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Transactions' or @value='Transactions' or @title='Transactions' or @alt='Transactions']"))),
            Map.entry("Material Transactions", List.of(By.linkText("Material Transactions"), By.xpath("//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Material Transactions' or @value='Material Transactions' or @title='Material Transactions' or @alt='Material Transactions']"))));
    private static final Map<String, List<By>> FIELDS = Map.of();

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
        By by = locate(FIELDS, label);
        AuditScreenshotManager.beforeWebAction("choose " + label);
        new Select(waitVisible(by)).selectByVisibleText(visibleText);
    }

    /** First recorded locator that is visible; when none is, the run stops with a no-valid-responsibility message. */
    private By locate(Map<String, List<By>> table, String label) {
        List<By> candidates = table.get(label);
        if (candidates == null) {
            throw new IllegalArgumentException("No recorded target named '" + label + "'");
        }
        return firstVisibleOrFail(candidates, label);
    }
}
