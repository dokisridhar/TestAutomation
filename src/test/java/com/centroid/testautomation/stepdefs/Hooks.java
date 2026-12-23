package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.data.DataRun;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.forms.ClickTrace;
import com.centroid.testautomation.core.forms.FormsLaunchMode;
import com.centroid.testautomation.core.forms.FormsSettle;
import com.centroid.testautomation.core.forms.FormsStatusWarnings;
import com.centroid.testautomation.core.forms.ItemGuard;
import com.centroid.testautomation.core.forms.JnlpLauncher;
import com.centroid.testautomation.core.forms.SikuliManager;
import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.core.record.RecordingOverlay;
import com.centroid.testautomation.core.web.DriverManager;
import com.centroid.testautomation.runners.StepProgressPlugin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import com.centroid.testautomation.core.CapturedValues;
import com.centroid.testautomation.core.ScenarioContext;

import io.cucumber.java.After;
import io.cucumber.java.AfterStep;
import io.cucumber.java.Before;
import io.cucumber.java.BeforeStep;
import io.cucumber.java.Scenario;

/** Scenario lifecycle: configuration, logging context, audit trail, failure evidence and cleanup. */
public class Hooks {

    private static final Logger LOG = LoggerFactory.getLogger(Hooks.class);


    private final TestContext context;
    private RecordingOverlay badge;
    private String stepLabel = "";
    private boolean skippingAtStepStart;

    public Hooks(TestContext context) {
        this.context = context;
    }

    @Before(order = 0)
    public void beforeScenario(Scenario scenario) {
        ConfigManager config = ConfigManager.getInstance();
        ClickTrace.reset();
        ScenarioContext.start(scenario.getName(), scenario.getId(), scenario::attach);
        FormsStatusWarnings.start();
        CapturedValues.useScope(CapturedValues.scopeFor(scenario.getSourceTagNames(), String.valueOf(scenario.getUri()), scenario.getId()));

        String logFile = ScenarioContext.sanitize(scenario.getName()) + "_"
                + Integer.toHexString(scenario.getId().hashCode());
        MDC.put("scenario", scenario.getName());
        MDC.put("scenarioFile", logFile);

        LOG.info("=== START '{}' {} [{}:{}] env={}", scenario.getName(), scenario.getSourceTagNames(),
                scenario.getUri(), scenario.getLine(),
                config.environmentName().isEmpty() ? "default" : config.environmentName());
        LOG.info("Auto Tab after typing: web={}, forms={}", config.getBoolean("web.auto.tab", true),
                config.getBoolean("forms.auto.tab", false));
        com.centroid.testautomation.core.RunStopSignal.check(); // Stop was pressed: end every remaining scenario at once
        cleanupBeforeScenario(scenario);
        FormsLaunchMode.reset();
        showPlaybackIndicators(scenario);
        RecordingOverlay shown = badge;
        com.centroid.testautomation.core.PlaybackControl.listener(shown == null ? null : shown::notice);
        scenario.log("Scenario log: target/logs/scenarios/" + logFile + ".log");
        scenario.log("Audit screenshots: " + AuditScreenshotManager.scenarioDirectory());
    }

    @BeforeStep
    public void beforeStep() {
        com.centroid.testautomation.core.RunStopSignal.check();
        stepLabel = StepProgressPlugin.nextStepLabel();
        skippingAtStepStart = ItemGuard.skipping();
        ClickTrace.startStep();
        if (badge != null) {
            badge.updateStatus(stepLabel);
        }
        com.centroid.testautomation.core.PlaybackControl.atStepBoundary(stepLabel);
    }

    @AfterStep
    public void afterStep(Scenario scenario) {
        AuditScreenshotManager.afterStep(scenario.getStatus().name().toLowerCase());
        checkFormsStatusBar();
        markStepForReport(scenario);
        String clicks = ClickTrace.drainStepJson();
        if (!clicks.isEmpty()) {
            scenario.attach(clicks, "application/x-ebs-clicks", "ebs-clicks");
        }
    }

    /**
     * Tells the HTML report what really happened in this step: a step that ran as a no-op because its item is being
     * skipped is flagged "not executed" (so it is not shown as a pass), and the checkpoint step that found no data
     * or an error is flagged as a warning or error.
     */
    private void markStepForReport(Scenario scenario) {
        try {
            boolean skippingNow = ItemGuard.skipping();
            if (skippingAtStepStart && skippingNow) {
                ItemGuard.noteSkippedStep();
                scenario.attach("{\"skipped\":true,\"reason\":" + jsonString(ItemGuard.currentDetail()) + "}",
                        "application/x-ebs-step", "ebs-step");
            } else if (!skippingAtStepStart && skippingNow) {
                String level = ItemGuard.currentResult() == ItemGuard.Result.ERROR ? "error" : "warning";
                scenario.attach("{\"flag\":\"" + level + "\",\"text\":" + jsonString(ItemGuard.currentDetail()) + "}",
                        "application/x-ebs-step", "ebs-step");
            }
        } catch (RuntimeException e) {
            LOG.debug("Report step marker skipped: {}", e.getMessage());
        }
    }

    private static String jsonString(String text) {
        return new com.centroid.testautomation.core.Json().toJson(text == null ? "" : text);
    }

    /** Every Forms screen is checked: a status bar error/no-records message is a warning with evidence, never a failure. */
    private void checkFormsStatusBar() {
        if (!FormsStatusWarnings.enabled() || !JnlpLauncher.hasLaunched()) {
            return;
        }
        try {
            FormsSettle.waitIdle();
            FormsStatusWarnings.check(stepLabel);
        } catch (RuntimeException e) {
            LOG.debug("Status bar check skipped: {}", e.getMessage());
        }
    }

    /** Runs before the cleanup hook: status bar errors are errors, so they fail the scenario (after everything has run). */
    @After(order = 10)
    public void failOnFormsStatusErrors() {
        ItemGuard.finish();
        String failure = FormsStatusWarnings.failureMessage();
        if (!failure.isEmpty()) {
            throw new AssertionError(failure);
        }
    }

    @After(order = 0)
    public void afterScenario(Scenario scenario) {
        try {
            String clickSummary = ClickTrace.summary();
            if (!clickSummary.isEmpty()) {
                scenario.log(clickSummary);
                LOG.info(clickSummary);
                scenario.attach(ClickTrace.reportJson(), "application/x-ebs-playback", "ebs-playback");
            }
            if (CapturedValues.any()) {
                CapturedValues.all().forEach(c -> scenario.log("Captured " + c.name() + " = " + c.value()));
                scenario.attach(CapturedValues.reportJson(), "application/x-ebs-captured", "ebs-captured");
            }
            String statusSummary = FormsStatusWarnings.summary();
            if (!statusSummary.isEmpty()) {
                scenario.log(statusSummary);
                scenario.attach(FormsStatusWarnings.reportJson(), "application/x-ebs-summary", "ebs-summary");
                FormsStatusWarnings.writeRunSummary();
            }
            if (scenario.isFailed()) {
                LOG.error("Scenario FAILED: {}", scenario.getName());
                String reason = StepProgressPlugin.failureReason();
                if (!reason.isEmpty()) {
                    scenario.log("FAILURE REASON: " + reason);
                }
                if (SikuliManager.isInitialized()) {
                    scenario.log("Desktop failure screenshot: "
                            + SikuliManager.getInstance().captureFailureScreenshot(scenario.getName()));
                }
                AuditScreenshotManager.onFailure();
            }
            if (!keepSession() && !keepOpen(scenario.isFailed()) && !moreGroups(scenario)
                    && (scenario.isFailed() || !JnlpLauncher.reuseEnabled() || scenario.getSourceTagNames().contains(DataRun.LAST_GROUP))) {
                closeFormsGracefully();
                logoutWebGracefully();
            }
        } catch (RuntimeException e) {
            LOG.warn("Error while collecting failure evidence: {}", e.getMessage());
        } finally {
            if (badge != null) {
                badge.close();
                badge = null;
            }
            if (!keepSession()) {
                cleanupAfterScenario(scenario);
            }
            LOG.info("=== END '{}' -> {}", scenario.getName(), scenario.getStatus());
            AuditScreenshotManager.endScenario();
            ScenarioContext.clear();
            if (!keepSession()) {
                CapturedValues.clear(); // the recording that follows may use them
            }
            MDC.clear();
        }
    }

    /**
     * True when the session must be left as it is: a feature setting up a recording (the recorder takes over), or a
     * run told to use what is already open (which it did not start, so it does not close it either).
     */
    private static boolean keepSession() {
        return Boolean.getBoolean(com.centroid.testautomation.core.record.FeatureSetup.KEEP_SESSION);
    }

    private void playbackButton(String symbol, String tip, Runnable action) {
        badge.addButton(symbol, tip, action);
    }

    /** Desktop badge (covers the Forms applet; no in-page banner, which could cover clicks), so a watcher knows the machine is being driven. */
    private void showPlaybackIndicators(Scenario scenario) {
        ConfigManager config = ConfigManager.getInstance();
        String position = config.get("playback.indicator.position", "top-right");
        if (!config.getBoolean("playback.indicator.enabled", true) || "off".equalsIgnoreCase(position)
                || config.getBoolean("browser.headless", false)) {
            return;
        }
        badge = RecordingOverlay.showPlayback(scenario.getName(), position);
        var control = com.centroid.testautomation.core.PlaybackControl.dir();
        playbackButton("\u2717", "Fail the stuck step", () -> com.centroid.testautomation.core.PlaybackControl.request(control, "fail"));
        playbackButton("\u21bb", "Retry the stuck step", () -> com.centroid.testautomation.core.PlaybackControl.request(control, "retry"));
        playbackButton("\u2713", "I did this step by hand", () -> com.centroid.testautomation.core.PlaybackControl.request(control, "manual"));
        playbackButton("\u23ed", "While paused: run one step", () -> com.centroid.testautomation.core.PlaybackControl.request(control, "next"));
        playbackButton("\u23ef", "Pause / resume before the next step", () -> com.centroid.testautomation.core.PlaybackControl
                .request(control, java.nio.file.Files.exists(control.resolve("PAUSE")) ? "resume" : "pause"));
    }

    private static void cleanupBeforeScenario(Scenario scenario) {
        DriverManager.releaseDriver();
        if (!keepSession() && !scenario.getSourceTagNames().contains(DataRun.NEXT_GROUP) && ConfigManager.getInstance().getBoolean("forms.launch.enabled", true)
                && !scenario.getSourceTagNames().contains("@selftest")) {
            JnlpLauncher.cleanupOrphansUnlessReusable();
        }
    }

    /** A failed scenario may leave dialogs or a half-open Forms form behind, so it always starts the next one clean. */
    private static void cleanupAfterScenario(Scenario scenario) {
        boolean failed = scenario.isFailed();
        if (scenario.getSourceTagNames().contains("@selftest")) {
            LOG.debug("Self-test never opens Forms - leaving any open Forms client alone");
        } else if (keepOpen(failed)) {
            LOG.info("Scenario failed - leaving Forms open for inspection (the next run cleans it up)");
        } else if (formsExitFailed && ConfigManager.getInstance().getBoolean("forms.exit.leave.open.on.failure", true)) {
            LOG.info("Graceful Forms exit did not complete - leaving Forms open (the next run cleans up orphans)");
        } else if (moreGroups(scenario)) {
            LOG.info("Data run - leaving Forms open for the next group");
        } else if (failed || !JnlpLauncher.reuseEnabled() || scenario.getSourceTagNames().contains(DataRun.LAST_GROUP)) {
            JnlpLauncher.cleanup();
            JnlpLauncher.cleanupOrphans();
        } else {
            LOG.info("reuse.forms.session=true - leaving Forms open for the next scenario/run");
        }
        if (failed) {
            DriverManager.quitDriver();
        } else {
            DriverManager.releaseDriver();
        }
    }

    /** A data run that stays signed in, with groups still to come: a failed group is closed by the next one, not here. */
    private static boolean moreGroups(Scenario scenario) {
        return Boolean.getBoolean("data.run") && JnlpLauncher.reuseEnabled()
                && !scenario.getSourceTagNames().contains(DataRun.LAST_GROUP);
    }

    private static boolean formsExitFailed;

    /** A failed, watched run keeps Forms and the web session as they were, so the problem can be seen. */
    private static boolean keepOpen(boolean failed) {
        ConfigManager config = ConfigManager.getInstance();
        return failed && config.getBoolean("playback.pause.on.failure", false) && !config.getBoolean("browser.headless", false);
    }

    private void closeFormsGracefully() {
        formsExitFailed = false;
        if (!JnlpLauncher.hasLaunched() || !ConfigManager.getInstance().getBoolean("forms.graceful.exit", true)) {
            return;
        }
        context.formsNavigatorIfUsed().ifPresent(page -> {
            try {
                formsExitFailed = !page.exitApplication();
                if (formsExitFailed) {
                    LOG.warn("Forms did not exit after the retries; leaving it as it is");
                }
            } catch (RuntimeException e) {
                LOG.warn("Graceful Forms exit failed ({}); processes will be terminated", e.getMessage());
            }
        });
    }

    /** Ends the web session with the application's own Logout link before the browser is closed. */
    private void logoutWebGracefully() {
        if (!ConfigManager.getInstance().getBoolean("web.graceful.logout", true)) {
            return;
        }
        context.loginIfUsed().ifPresent(page -> {
            try {
                page.logout();
            } catch (RuntimeException e) {
                LOG.warn("Graceful web logout failed ({}); browser will be closed", e.getMessage());
            }
        });
    }
}
