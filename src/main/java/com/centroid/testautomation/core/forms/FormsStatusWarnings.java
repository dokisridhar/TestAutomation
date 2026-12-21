package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.ScenarioContext;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.report.AuditScreenshotManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Collects Forms status bar findings for the running scenario, with a screenshot each. Called after every Forms
 * step so each screen gets checked. "No records" is a <b>warning</b> (the scenario continues); any other FRM-/APP-/ORA-
 * message is an <b>error</b>: it is shown as an error and the scenario fails at its end (after the remaining steps and
 * items have run, so one bad screen does not hide the rest). Set {@code forms.statusbar.errors.fail=false} to report
 * errors without failing.
 */
public final class FormsStatusWarnings {

    private static final Logger LOG = LoggerFactory.getLogger(FormsStatusWarnings.class);
    private static final String RUN_SUMMARY = "target/forms-status-warnings.txt";

    public record Finding(String where, StatusBarMessage message, StatusBarMessage.Severity severity) {
    }

    private static final class State {
        final List<Finding> findings = new ArrayList<>();
        String lastSeen = "";
    }

    private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);

    private FormsStatusWarnings() {
    }

    public static boolean enabled() {
        return ConfigManager.getInstance().getBoolean("forms.statusbar.check", true);
    }

    public static boolean errorsFail() {
        return ConfigManager.getInstance().getBoolean("forms.statusbar.errors.fail", true);
    }

    /** Codes treated as progress messages (default FRM-40400, FRM-40401, FRM-40405); configurable. */
    public static Set<String> infoCodes() {
        String configured = ConfigManager.getInstance().get("forms.statusbar.info.codes", "");
        if (configured.isBlank()) {
            return StatusBarMessage.DEFAULT_INFO_CODES;
        }
        return Arrays.stream(configured.split(",")).map(String::trim).map(String::toUpperCase)
                .filter(x -> !x.isEmpty()).collect(Collectors.toSet());
    }

    public static void start() {
        STATE.remove();
        ItemGuard.reset();
    }

    /**
     * Checks the status bar after {@code step}. A message still showing from the previous step is not reported twice;
     * typing a new value clears that memory so the next result is reported. Skipped while an item is being skipped.
     */
    public static Optional<Finding> check(String step) {
        if (ItemGuard.skipping()) {
            return Optional.empty();
        }
        State state = STATE.get();
        if (step != null && step.contains(" enters ")) {
            state.lastSeen = "";
        }
        Optional<StatusBarMessage> read = FormsStatusBar.read();
        if (read.isEmpty()) {
            state.lastSeen = "";
            return Optional.empty();
        }
        StatusBarMessage message = read.get();
        StatusBarMessage.Severity severity = message.severity(infoCodes());
        if (severity == StatusBarMessage.Severity.INFO || message.describe().equals(state.lastSeen)) {
            return Optional.empty();
        }
        state.lastSeen = message.describe();
        String where = step == null ? "" : step;
        String label = (severity == StatusBarMessage.Severity.ERROR ? "Forms status bar ERROR: " : "Forms status bar warning: ")
                + message.describe();
        if (SikuliManager.isInitialized()) {
            AuditScreenshotManager.captureDesktop().ifPresent(png -> AuditScreenshotManager.attach(label, png));
        }
        if (severity == StatusBarMessage.Severity.ERROR) {
            LOG.error("Forms status bar after '{}': {}", where, message.describe());
        } else {
            LOG.warn("Forms status bar after '{}': {} (no data - continuing)", where, message.describe());
        }
        Finding f = new Finding(where, message, severity);
        state.findings.add(f);
        return Optional.of(f);
    }

    static void recordError(String where, StatusBarMessage m) {
        STATE.get().findings.add(new Finding(where, m, StatusBarMessage.Severity.ERROR));
    }

    static void recordNoData(String where, StatusBarMessage m) {
        STATE.get().findings.add(new Finding(where, m, StatusBarMessage.Severity.NO_DATA));
    }

    public static List<Finding> findings() {
        return List.copyOf(STATE.get().findings);
    }

    public static List<Finding> errors() {
        return STATE.get().findings.stream().filter(f -> f.severity() == StatusBarMessage.Severity.ERROR).toList();
    }

    /** Human-readable summary for the report; empty when nothing was seen. */
    public static String summary() {
        List<Finding> list = STATE.get().findings;
        String items = ItemGuard.summary();
        if (list.isEmpty()) {
            return items;
        }
        long errors = list.stream().filter(f -> f.severity() == StatusBarMessage.Severity.ERROR).count();
        StringBuilder sb = new StringBuilder("Forms status bar: " + errors + " error(s), " + (list.size() - errors) + " warning(s)\n");
        int i = 1;
        for (Finding f : list) {
            sb.append(i++).append(". ").append(f.severity() == StatusBarMessage.Severity.ERROR ? "ERROR   " : "WARNING ")
                    .append(f.message().describe()).append("\n   at: ").append(f.where()).append('\n');
        }
        return sb + items;
    }

    /** JSON for the HTML report: per-item results (with their parameters) and every status-bar finding. */
    public static String reportJson() {
        List<java.util.Map<String, Object>> findings = new ArrayList<>();
        for (Finding f : STATE.get().findings) {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("severity", f.severity().name());
            m.put("code", f.message().code());
            m.put("message", f.message().describe());
            m.put("where", f.where());
            findings.add(m);
        }
        java.util.Map<String, Object> root = new java.util.LinkedHashMap<>();
        root.put("items", ItemGuard.reportRows());
        root.put("findings", findings);
        return new com.centroid.testautomation.core.Json().toJson(root);
    }

    /** Failure text when errors were seen and errors should fail the scenario; empty otherwise. */
    public static String failureMessage() {
        List<Finding> errors = errors();
        if (errors.isEmpty() || !errorsFail()) {
            return "";
        }
        return "Oracle Forms status bar reported " + errors.size() + " error(s): "
                + errors.stream().map(f -> f.message().describe() + " (at " + f.where() + ")").collect(Collectors.joining("; "));
    }

    /** Appends this scenario's findings to the run-level file. Best effort. */
    public static void writeRunSummary() {
        String text = summary();
        if (text.isEmpty()) {
            return;
        }
        try {
            Path file = Path.of(RUN_SUMMARY);
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, "Scenario: " + ScenarioContext.scenarioName() + "\n" + text + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            LOG.debug("Could not write {}: {}", RUN_SUMMARY, e.getMessage());
        }
    }
}
