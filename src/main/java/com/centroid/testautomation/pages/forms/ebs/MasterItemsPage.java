package com.centroid.testautomation.pages.forms.ebs;

import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.data.ItemQueryData;
import com.centroid.testautomation.core.data.ItemQueryRun;
import com.centroid.testautomation.core.forms.BaseFormsPage;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsElementNotFoundException;
import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.centroid.testautomation.core.forms.ItemQueryOutcome;
import com.centroid.testautomation.core.forms.KeyNames;
import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.pages.forms.ViewItemDetailsFormsPage;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

import org.sikuli.script.Region;

/**
 * Master Items form: look an item up in an organization and report what Forms answered. The mechanics (focus a
 * field by name, type through real key events, Query By Example menu with its keyboard shortcut or recorded
 * clicks) come from the recorded flow in {@link ViewItemDetailsFormsPage}; this class adds the data parameters and
 * the outcome check. Needs {@code forms.agent.enabled=true} to find fields by name.
 */
public class MasterItemsPage extends BaseFormsPage {

    static final String ORGANIZATIONS_WINDOW = "Organizations";
    static final String ORGANIZATION_FIELD = "Find";
    static final String ITEM_WINDOW = "Master Item (V1)";
    static final String ITEM_FIELD = "Item Required";

    private final ViewItemDetailsFormsPage recorded = new ViewItemDetailsFormsPage();

    public MasterItemsPage() {
        super("recorded");
    }

    /** Picks the organization in the Organizations window, using the recorded clicks around the typed value. */
    public void selectOrganization(String organization) {
        recorded.clickAtPosition(config.getInt("master.items.org.first.x", 59), config.getInt("master.items.org.first.y", 246));
        recorded.enter(ORGANIZATIONS_WINDOW, ORGANIZATION_FIELD, organization);
        recorded.clickAtPosition(config.getInt("master.items.org.ok.x", 142), config.getInt("master.items.org.ok.y", 451));
    }

    /** Enter Query mode, type the item and run the query (F11 / Ctrl+F11 or the recorded menu clicks). */
    public void queryItem(String item) {
        recorded.chooseMenu("View > Query By Example > Enter", config.get("master.items.menu.enter.positions", ""), "F11");
        recorded.enter(ITEM_WINDOW, ITEM_FIELD, item);
        recorded.chooseMenu("View > Query By Example > Run", config.get("master.items.menu.run.positions", ""), "Ctrl+F11");
    }

    /**
     * Reads what Forms shows after the query and classifies it. The agent's field/dialog text is tried first, then
     * OCR inside the Forms window. The evidence screenshot is attached to the report either way.
     */
    public ItemQueryOutcome readOutcome(String item) {
        ItemQueryOutcome outcome = ItemQueryOutcome.UNKNOWN;
        long deadline = System.nanoTime() + Duration.ofSeconds(config.getInt("item.query.result.timeout.seconds", 10)).toNanos();
        String text = "";
        do {
            text = visibleText();
            outcome = ItemQueryOutcome.classify(text, item);
            if (outcome != ItemQueryOutcome.UNKNOWN) {
                break;
            }
            Waits.pause(Duration.ofMillis(500));
        } while (System.nanoTime() < deadline);
        log.info("Item '{}' query outcome: {}", item, outcome);
        log.debug("Visible text used for the outcome: {}", text);
        String label = "Query result for item " + item + ": " + outcome;
        AuditScreenshotManager.captureDesktop().ifPresent(png -> AuditScreenshotManager.attach(label, png));
        return outcome;
    }

    /**
     * Looks up every row in the open Master Items form. A row that errors (dialog, missing field, anything else) is
     * recorded with its problem and the next row continues after a reset, so one bad item never hides the rest.
     */
    public ItemQueryRun queryAll(List<ItemQueryData.Row> rows) {
        ItemQueryRun run = new ItemQueryRun();
        for (ItemQueryData.Row row : rows) {
            log.info("Data row (line {}): item '{}' in {}, expecting {}", row.line(), row.item(), row.organization(), row.expected());
            try {
                queryItem(row.item());
                run.add(row, readOutcome(row.item()));
            } catch (RuntimeException e) {
                log.warn("Item '{}' could not be evaluated: {}", row.item(), e.getMessage());
                AuditScreenshotManager.captureDesktop()
                        .ifPresent(png -> AuditScreenshotManager.attach("Problem with item " + row.item(), png));
                run.addProblem(row, e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                try {
                    resetAfterQuery();
                } catch (RuntimeException e) {
                    log.warn("Reset after item '{}' failed: {}", row.item(), e.getMessage());
                }
            }
        }
        return run;
    }

    /** Leaves Query mode and closes any message so the next item starts clean (Escape twice is harmless in Forms). */
    public void resetAfterQuery() {
        press("Escape");
        Waits.pause(Duration.ofMillis(300));
        press("Escape");
    }

    private String visibleText() {
        String agentText = FormsAgentClient.getInstance().snapshot().map(MasterItemsPage::allText).orElse("");
        if (!agentText.isBlank()) {
            return agentText;
        }
        int[] b = FormsAgentClient.getInstance().windowBounds().orElseThrow(() -> new FormsElementNotFoundException(
                "Cannot read the query result: neither the Forms agent nor the window position is available. "
                        + "Enable forms.agent.enabled=true."));
        return sikuli.readText(new Region(b[0], b[1], b[2], b[3]).intersection(sikuli.screen()));
    }

    private static String allText(FormsSnapshot snapshot) {
        return snapshot.elements().stream()
                .flatMap(e -> java.util.stream.Stream.of(e.text(), e.label()))
                .filter(t -> t != null && !t.isBlank())
                .collect(Collectors.joining("\n"));
    }

    private void press(String keyName) {
        KeyNames.Parsed key = KeyNames.parse(keyName);
        sikuli.sendShortcut(null, key.key(), key.modifier());
    }
}
