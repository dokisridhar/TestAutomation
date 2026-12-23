package com.centroid.testautomation.runners;

import java.util.ArrayList;
import java.util.List;

import com.centroid.testautomation.core.TabSteps;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.report.FailureExplainer;

import org.slf4j.LoggerFactory;

import io.cucumber.plugin.ConcurrentEventListener;
import io.cucumber.plugin.event.EventPublisher;
import io.cucumber.plugin.event.PickleStepTestStep;
import io.cucumber.plugin.event.TestCaseStarted;
import io.cucumber.plugin.event.TestStepFinished;

/**
 * Cucumber plugin that tracks which Gherkin step of the running scenario is next, so the playback indicators can say
 * "Step 3/9: When the user ...". The number is the step's position in the feature file (for a recorded draft, the
 * position in the recording). Execution is single-threaded (AGENTS.md rule 9), so plain static state is enough.
 */
public class StepProgressPlugin implements ConcurrentEventListener {

    private static volatile List<String> steps = List.of();
    private static volatile int finished;
    private static volatile String failureReason = "";

    /** One-line "what is missing" for the first failure of the running scenario; empty when none. */
    public static String failureReason() {
        return failureReason;
    }

    @Override
    public void setEventPublisher(EventPublisher publisher) {
        publisher.registerHandlerFor(TestCaseStarted.class, e -> {
            List<String> list = new ArrayList<>();
            e.getTestCase().getTestSteps().forEach(s -> {
                if (s instanceof PickleStepTestStep p) {
                    list.add(p.getStep().getKeyword().trim() + " " + p.getStep().getText());
                }
            });
            finished = 0;
            failureReason = "";
            steps = list;
            warnAboutMissingTabs(list);
        });
        publisher.registerHandlerFor(TestStepFinished.class, e -> {
            if (e.getTestStep() instanceof PickleStepTestStep) {
                finished++;
            }
            Throwable error = e.getResult().getError();
            if (error != null && failureReason.isEmpty()) {
                failureReason = FailureExplainer.explain(error);
                LoggerFactory.getLogger(StepProgressPlugin.class).error("FAILURE REASON: {}", failureReason);
            }
        });
    }

    private static void warnAboutMissingTabs(List<String> list) {
        ConfigManager config = ConfigManager.getInstance();
        List<Integer> missing = TabSteps.missing(list, config.getBoolean("web.auto.tab", true),
                config.getBoolean("forms.auto.tab", false));
        if (!missing.isEmpty()) {
            LoggerFactory.getLogger(StepProgressPlugin.class).warn("Auto Tab is off and no Tab step follows the typing "
                    + "in step(s) {}. If such a field needs a Tab, add the step after it: the user presses \"Tab\" "
                    + "(Forms: in Forms the user presses \"Tab\").", missing);
        }
    }

    /** Label of the step about to run, e.g. {@code Step 3/9: When the user logs in}; empty outside a scenario. */
    public static String nextStepLabel() {
        List<String> list = steps;
        int index = finished;
        if (index >= list.size()) {
            return "";
        }
        String text = list.get(index);
        if (text.length() > 90) {
            text = text.substring(0, 87) + "...";
        }
        return "Step " + (index + 1) + "/" + list.size() + ": " + text;
    }
}
