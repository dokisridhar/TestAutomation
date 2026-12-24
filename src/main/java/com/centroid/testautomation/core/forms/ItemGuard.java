package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.report.AuditScreenshotManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The conditional loop. One item = begin ... checkpoint ... finish. When the checkpoint finds that the Forms status
 * bar reports no data or an error, the rest of the item is skipped: every Forms click, key and typing becomes a no-op
 * until {@link #finish}. Items are reported as DONE, NO DATA (warning) or ERROR (fails the scenario at the end, after
 * the other items have run).
 */
public final class ItemGuard {

    private static final Logger LOG = LoggerFactory.getLogger(ItemGuard.class);

    public enum Result { DONE, NO_DATA, ERROR, NOT_PRESENT }

    /** One item's outcome, the input values that were in force when it began, and how many steps were not executed. */
    public record ItemResult(String item, Result result, String detail, Map<String, String> params, int skippedSteps) {
    }

    private static final class State {
        String item = "";
        boolean skipping;
        Result result = Result.DONE;
        String detail = "";
        final List<ItemResult> results = new ArrayList<>();
        /** Latest value typed per "window / field" - the parameter options shown next to each item in the report. */
        Map<String, String> inputs = new LinkedHashMap<>();
        Map<String, String> beginInputs = new LinkedHashMap<>();
        String pendingKey = "";
        int skippedSteps;
    }

    private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);

    private ItemGuard() {
    }

    public static void reset() {
        STATE.remove();
    }

    /** True while the rest of an item is being skipped. */
    public static boolean skipping() {
        return STATE.get().skipping;
    }

    /** True between {@link #begin} and {@link #finish}. */
    public static boolean active() {
        return !STATE.get().item.isEmpty();
    }

    public static void begin(String item) {
        State s = STATE.get();
        if (!s.item.isEmpty()) {
            finish(); // previous item was not closed
        }
        s.item = item;
        s.skipping = false;
        s.result = Result.DONE;
        s.detail = "";
        s.skippedSteps = 0;
        s.beginInputs = new LinkedHashMap<>(s.inputs);
        LOG.info("Item '{}' starts", item);
    }

    /** Reads the status bar; no data or an error skips the rest of the item. Returns what was found. */
    public static Optional<StatusBarMessage> checkpoint() {
        State s = STATE.get();
        if (s.skipping) {
            return Optional.empty();
        }
        Optional<StatusBarMessage> read = FormsStatusBar.read();
        if (read.isEmpty()) {
            return read;
        }
        StatusBarMessage m = read.get();
        StatusBarMessage.Severity severity = m.severity(FormsStatusWarnings.infoCodes());
        if (severity == StatusBarMessage.Severity.INFO) {
            return read;
        }
        s.skipping = true;
        s.result = severity == StatusBarMessage.Severity.NO_DATA ? Result.NO_DATA : Result.ERROR;
        s.detail = m.describe();
        String label = (s.result == Result.ERROR ? "ERROR" : "No data") + " for item " + s.item + ": " + s.detail;
        if (OculixManager.isInitialized()) {
            AuditScreenshotManager.captureDesktop().ifPresent(png -> AuditScreenshotManager.attach(label, png));
        }
        if (s.result == Result.ERROR) {
            LOG.error("{} - the rest of this item is skipped", label);
            FormsStatusWarnings.recordError("item " + s.item, m);
        } else {
            LOG.warn("{} - the rest of this item is skipped", label);
            FormsStatusWarnings.recordNoData("item " + s.item, m);
        }
        return read;
    }

    /** The item names a captured value that does not exist (a loop slot beyond the last capture): skip it quietly. */
    public static void skipNotPresent(String detail) {
        State s = STATE.get();
        s.skipping = true;
        s.result = Result.NOT_PRESENT;
        s.detail = detail;
        LOG.info("Item '{}' skipped: {}", s.item, detail);
    }

    public static void finish() {
        State s = STATE.get();
        if (s.item.isEmpty()) {
            return;
        }
        s.results.add(new ItemResult(s.item, s.result, s.detail, new LinkedHashMap<>(s.beginInputs), s.skippedSteps));
        s.inputs = new LinkedHashMap<>(s.beginInputs); // values typed for this item are not parameters of the next
        LOG.info("Item '{}' finished: {}{}", s.item, s.result, s.detail.isEmpty() ? "" : " (" + s.detail + ")");
        s.item = "";
        s.skipping = false;
    }

    /** Remembers which field is about to receive text (called when a Forms field is focused). */
    public static void noteFocus(String window, String label) {
        STATE.get().pendingKey = (label == null || label.isBlank()) ? String.valueOf(window) : window + " / " + label;
    }

    /** Records the text typed into the field focused last. Never called for secrets. */
    public static void noteTyped(String text) {
        State s = STATE.get();
        if (s.skipping || s.pendingKey.isEmpty() || text == null) {
            return;
        }
        s.inputs.put(s.pendingKey, text);
    }

    /** One Gherkin step ran as a no-op because the item is being skipped; counted for the report. */
    public static void noteSkippedStep() {
        STATE.get().skippedSteps++;
    }

    /** Current item's outcome so far (DONE until a checkpoint finds no data or an error). */
    public static Result currentResult() {
        return STATE.get().result;
    }

    public static String currentDetail() {
        return STATE.get().detail;
    }

    public static List<ItemResult> results() {
        return List.copyOf(STATE.get().results);
    }

    public static boolean hasErrors() {
        return STATE.get().results.stream().anyMatch(r -> r.result() == Result.ERROR);
    }

    /** Per-item table for the report; empty when no loop ran. */
    public static String summary() {
        List<ItemResult> list = STATE.get().results;
        if (list.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("Item results:\n");
        for (ItemResult r : list) {
            sb.append("  ").append(r.item()).append(": ").append(switch (r.result()) {
                case DONE -> "done";
                case NO_DATA -> "NO DATA - " + r.detail();
                case ERROR -> "ERROR - " + r.detail();
                case NOT_PRESENT -> "skipped - " + r.detail();
            }).append('\n');
        }
        return sb.toString();
    }

    /** Machine-readable per-item results for the HTML report (attached to the scenario as JSON). */
    public static List<Map<String, Object>> reportRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ItemResult r : STATE.get().results) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("item", r.item());
            row.put("result", r.result().name());
            row.put("detail", r.detail());
            row.put("params", r.params());
            row.put("skippedSteps", r.skippedSteps());
            rows.add(row);
        }
        return rows;
    }
}
