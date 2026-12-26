package com.centroid.testautomation.runners;

import com.centroid.testautomation.core.learn.FailureClassifier;
import com.centroid.testautomation.core.learn.Learned;
import com.centroid.testautomation.core.run.FailureLog;
import com.centroid.testautomation.core.run.FailureRecord;

import java.io.IOException;
import java.nio.file.Path;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.cucumber.plugin.ConcurrentEventListener;
import io.cucumber.plugin.event.EventPublisher;
import io.cucumber.plugin.event.PickleStepTestStep;
import io.cucumber.plugin.event.Status;
import io.cucumber.plugin.event.TestCaseFinished;
import io.cucumber.plugin.event.TestRunStarted;

/**
 * Cucumber plugin that classifies every failed scenario (learnable or a real failure) into
 * {@code target/run/failures.tsv}, so the run orchestrator knows what may be rerun after the framework learned
 * something. It also starts each run with a clean change journal.
 */
public class FailureCapturePlugin implements ConcurrentEventListener {

    private static final Logger LOG = LoggerFactory.getLogger(FailureCapturePlugin.class);
    private final FailureLog log = new FailureLog(Path.of(System.getProperty("ta.run.dir", "target/run"), "failures.tsv"));

    @Override
    public void setEventPublisher(EventPublisher publisher) {
        publisher.registerHandlerFor(TestRunStarted.class, e -> {
            try {
                log.clear();
            } catch (IOException ex) {
                LOG.warn("Cannot reset failure log: {}", ex.getMessage());
            }
            Learned.journal().clear();
        });
        publisher.registerHandlerFor(TestCaseFinished.class, this::onFinished);
    }

    private void onFinished(TestCaseFinished event) {
        // Cucumber reports a scenario without steps as passed, although it tested nothing
        if (event.getTestCase().getTestSteps().stream().noneMatch(PickleStepTestStep.class::isInstance)) {
            String reason = "the scenario has no steps; add at least one step";
            LOG.error("Scenario \"{}\" ({}:{}) failed: {}", event.getTestCase().getName(), event.getTestCase().getUri(),
                    event.getTestCase().getLocation().getLine(), reason);
            record(event, FailureClassifier.Kind.NOT_LEARNABLE, reason);
            return;
        }
        if(event.getResult().getStatus() == Status.PASSED || event.getResult().getStatus() == Status.SKIPPED) {
            return;
        }
        Throwable error = event.getResult().getError();
        FailureClassifier.Result result = error == null
                ? new FailureClassifier.Result(FailureClassifier.Kind.NOT_LEARNABLE, event.getResult().getStatus().name())
                : FailureClassifier.classify(error);
        String reason = error == null ? result.reason() : result.reason() + ": " + String.valueOf(error.getMessage());
        record(event, result.kind(), reason);
    }

    private void record(TestCaseFinished event, FailureClassifier.Kind kind, String reason) {
        try {
            log.append(new FailureRecord(event.getTestCase().getUri().toString(), event.getTestCase().getLocation().getLine(),
                    event.getTestCase().getName(), kind, reason));
        } catch (IOException e) {
            LOG.warn("Cannot record failure: {}", e.getMessage());
        }
    }
}
