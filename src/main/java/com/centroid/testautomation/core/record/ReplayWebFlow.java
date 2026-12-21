package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.web.BaseWebPage;
import com.centroid.testautomation.pages.web.RecordedWebFlow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The browser half of a recorded flow, built straight from the saved actions instead of from a generated page class.
 * It uses the same locators the generated page would, so replaying the first steps of a recording before re-recording
 * the rest behaves like a normal run.
 */
final class ReplayWebFlow extends BaseWebPage implements RecordedWebFlow {

    private final Map<String, List<String>> clicks = new LinkedHashMap<>();
    private final Map<String, List<String>> fields = new LinkedHashMap<>();

    ReplayWebFlow(List<Action> actions) {
        for (Action a : actions) {
            if (a.isForms() || a.type() == Action.Type.LOGIN || a.type() == Action.Type.PRESS
                    || a.type() == Action.Type.LOGIC || a.type() == Action.Type.OPEN_FORMS) {
                continue;
            }
            if (a.type() == Action.Type.CAPTURE) {
                if (!a.label().isBlank() && !a.locator().isBlank()) {
                    fields.putIfAbsent(a.label(), RecordingGenerator.fieldLocators(a));
                }
            } else if (a.type() == Action.Type.SELECT) {
                clicks.putIfAbsent(a.label(), RecordingGenerator.clickLocators(a));
            } else {
                fields.putIfAbsent(a.label(), RecordingGenerator.fieldLocators(a));
            }
        }
    }

    @Override
    public void select(String label) {
        if (selectTreeIfPath(label)) {
            return;
        }
        click(locate(clicks, label), label);
    }

    @Override
    public void enter(String label, String value) {
        type(locate(fields, label), value, label);
    }

    @Override
    public void enterSecret(String label, String secret) {
        typeSecret(locate(fields, label), secret, label);
    }

    @Override
    public void choose(String label, String visibleText) {
        choose(locate(fields, label), visibleText, label);
    }

    @Override
    public void capture(String label, String name) {
        capture(fields.getOrDefault(label, List.of()), label, name);
    }

    private String locate(Map<String, List<String>> table, String label) {
        List<String> candidates = table.get(label);
        if (candidates == null) {
            throw new IllegalArgumentException("No recorded target named '" + label + "'");
        }
        return firstVisibleOrFail(candidates, label);
    }
}
