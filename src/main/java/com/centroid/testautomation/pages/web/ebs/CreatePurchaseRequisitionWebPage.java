package com.centroid.testautomation.pages.web.ebs;

import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.core.web.BaseWebPage;
import com.centroid.testautomation.pages.web.RecordedWebFlow;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.openqa.selenium.By;
import org.openqa.selenium.support.ui.Select;

/** DRAFT generated from the 'create_purchase_requisition' recording. Review the locators before relying on them. */
public class CreatePurchaseRequisitionWebPage extends BaseWebPage implements RecordedWebFlow {

    private static final Map<String, List<By>> CLICKS = Map.ofEntries(
            Map.entry("Requisitions", List.of(By.linkText("Requisitions"), By.xpath("//*[self::a or self::button or self::input or self::img or self::span][normalize-space(.)='Requisitions' or @value='Requisitions' or @title='Requisitions' or @alt='Requisitions']"))));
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

    /** First recorded locator that is visible; if none shows, the run stops with a "no valid responsibility / not found" message. */
    private By locate(Map<String, List<By>> table, String label) {
        List<By> candidates = table.get(label);
        if (candidates == null) {
            throw new IllegalArgumentException("No recorded target named '" + label + "'");
        }
        return firstVisibleOrFail(candidates, label);
    }
}
