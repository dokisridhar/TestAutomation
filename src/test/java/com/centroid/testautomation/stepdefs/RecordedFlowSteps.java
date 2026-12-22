package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.CapturedValues;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.record.NameUtil;
import com.centroid.testautomation.core.record.PrefixReplayer;
import com.centroid.testautomation.core.record.Recording;
import com.centroid.testautomation.core.record.RecordingRequires;

import java.util.List;
import com.centroid.testautomation.pages.forms.RecordedFormsFlow;
import com.centroid.testautomation.pages.web.RecordedWebFlow;

import io.cucumber.java.Before;
import io.cucumber.java.Scenario;
import io.cucumber.java.en.When;

/**
 * Steps shared by every recorded flow. A feature (or scenario) names its flow with a {@code @flow:<name>} tag; the
 * steps then use that flow's page objects, {@code <Name>WebPage} and {@code <Name>FormsPage}, found by naming
 * convention. The tag is the flow's namespace, so step texts stay plain and never repeat the flow name.
 */
public class RecordedFlowSteps {

    public static final String FLOW_TAG = "@flow:";

    private static final String[] WEB_PACKAGES = {"com.centroid.testautomation.pages.web", "com.centroid.testautomation.pages.web.ebs"};
    private static final String[] FORMS_PACKAGES = {"com.centroid.testautomation.pages.forms", "com.centroid.testautomation.pages.forms.ebs"};

    private final TestContext context;
    private final java.util.Set<String> replayed = new java.util.LinkedHashSet<>();
    private boolean loginPageOpened;
    private String flow;
    private RecordedWebFlow web;
    private RecordedFormsFlow forms;

    public RecordedFlowSteps(TestContext context) {
        this.context = context;
    }

    /**
     * Setup for a flow that starts in the middle of a session: replays another saved recording (and the ones it needs
     * first) in this scenario's browser and Forms session, the way the recorder did before recording. A recording is
     * replayed once per scenario. The browser is opened on the login page first, as in a recording.
     */
    @io.cucumber.java.en.Given("the recorded flow {string} has been replayed")
    public void replayRecordedFlow(String slug) throws java.io.IOException {
        java.nio.file.Path dir = java.nio.file.Path.of(ConfigManager.getInstance().get("record.dir", "recordings")).toAbsolutePath();
        for (String s : RecordingRequires.expand(dir, flow, List.of(slug)).stream().filter(replayed::add).toList()) {
            if (!loginPageOpened) {
                context.oaf().openLoginPage();
                loginPageOpened = true;
            }
            PrefixReplayer.replayFlow(s, Recording.load(s, dir.resolve(s).resolve("recording.tsv")).events(), context.oaf());
        }
    }

    @Before(order = 1)
    public void bindFlow(Scenario scenario) {
        flow = scenario.getSourceTagNames().stream().filter(t -> t.startsWith(FLOW_TAG))
                .map(t -> t.substring(FLOW_TAG.length())).findFirst().orElse(null);
        web = null;
        forms = null;
    }

    private RecordedWebFlow web() {
        if (web == null) {
            web = create(RecordedWebFlow.class, WEB_PACKAGES, "WebPage");
        }
        return web;
    }

    private RecordedFormsFlow forms() {
        if (forms == null) {
            forms = create(RecordedFormsFlow.class, FORMS_PACKAGES, "FormsPage");
        }
        return forms;
    }

    private <T> T create(Class<T> type, String[] packages, String suffix) {
        if (flow == null || flow.isBlank()) {
            throw new IllegalStateException("This step belongs to a recorded flow. Tag the feature or scenario with "
                    + FLOW_TAG + "<name>, for example " + FLOW_TAG + "view_item_transactions.");
        }
        String simple = NameUtil.className(flow) + suffix;
        for (String pkg : packages) {
            try {
                return type.cast(Class.forName(pkg + "." + simple).getDeclaredConstructor().newInstance());
            } catch (ClassNotFoundException e) {
                // try the next package
            } catch (ReflectiveOperationException | ClassCastException e) {
                throw new IllegalStateException("Cannot create " + pkg + "." + simple + " for " + FLOW_TAG + flow + ": " + e, e);
            }
        }
        throw new IllegalStateException("No page object " + simple + " (implementing " + type.getSimpleName()
                + ") found for " + FLOW_TAG + flow + ". Generate it by promoting the recording '" + flow + "'.");
    }

    @When("the user sets the value {string} to {string}")
    public void setValue(String name, String value) {
        CapturedValues.record(name, "(set by step)", CapturedValues.resolve(value), "SET", "");
    }

    @When("the user selects {string}")
    public void webSelects(String label) {
        if (com.centroid.testautomation.core.forms.ItemGuard.skipping()) {
            return; // this loop item has no value
        }
        web().select(CapturedValues.resolve(label));
    }

    @When("the user enters {string} in the {string} field")
    public void webEnters(String value, String label) {
        if (com.centroid.testautomation.core.forms.ItemGuard.skipping()) {
            return; // this loop item has no value
        }
        web().enter(label, CapturedValues.resolve(value));
    }

    @When("the user enters the secret {string} in the {string} field")
    public void webEntersSecret(String key, String label) {
        web().enterSecret(label, ConfigManager.getInstance().getRequired(key));
    }

    @When("the user chooses {string} in the {string} field")
    public void webChooses(String value, String label) {
        if (com.centroid.testautomation.core.forms.ItemGuard.skipping()) {
            return; // this loop item has no value
        }
        web().choose(label, CapturedValues.resolve(value));
    }

    @When("the Oracle Forms window should be open")
    public void formsOpen() {
        forms().awaitLaunch();
    }

    @When("in Forms the user selects {string} in {string}")
    public void formsSelects(String label, String window) {
        if (com.centroid.testautomation.core.forms.ItemGuard.skipping()) {
            return; // this loop item has no value
        }
        forms().select(window, CapturedValues.resolve(label));
    }

    @When("in Forms the user enters {string} in the {string} field of {string}")
    public void formsEnters(String value, String label, String window) {
        if (com.centroid.testautomation.core.forms.ItemGuard.skipping()) {
            return; // this loop item has no value
        }
        forms().enter(window, label, CapturedValues.resolve(value));
    }

    @When("in Forms the user chooses {string} in the {string} list of {string}")
    public void formsChooses(String value, String label, String window) {
        com.centroid.testautomation.core.forms.PopListChooser.choose(window, label, CapturedValues.resolve(value));
    }

    @When("in Forms the user enters the secret {string} in the {string} field of {string}")
    public void formsEntersSecret(String key, String label, String window) {
        forms().enterSecret(window, label, ConfigManager.getInstance().getRequired(key));
    }

    @When("in Forms the user presses {string}")
    public void formsPresses(String key) {
        forms().press(key);
    }

    @When("in Forms the user clears the field")
    public void formsClearsField() {
        forms().clearField();
    }

    @When("in Forms the user clicks the unnamed control at position {int},{int} of the Forms window")
    public void formsClicksAt(int x, int y) {
        forms().clickAtPosition(x, y);
    }

    @When("in Forms the user scrolls {word} {int} at position {int},{int} of the Forms window")
    public void formsScrolls(String direction, int notches, int x, int y) {
        forms().scrollAtPosition(direction, notches, x, y);
    }

    @When("in Forms the user double-clicks at position {int},{int} of the Forms window")
    public void formsDoubleClicks(int x, int y) {
        forms().pointerAtPosition("double", x, y, x, y);
    }

    @When("in Forms the user right-clicks at position {int},{int} of the Forms window")
    public void formsRightClicks(int x, int y) {
        forms().pointerAtPosition("right", x, y, x, y);
    }

    @When("in Forms the user drags from position {int},{int} to position {int},{int} of the Forms window")
    public void formsDrags(int x, int y, int toX, int toY) {
        forms().pointerAtPosition("drag", x, y, toX, toY);
    }

    @When("in Forms the user chooses the menu {string} at positions {string} with shortcut {string}")
    public void formsChoosesMenu(String path, String positions, String key) {
        forms().chooseMenu(path, positions, key);
    }

    @When("in Forms the user clicks {string} at position {int},{int} of the Forms window")
    public void formsClicksNamedAt(String label, int x, int y) {
        forms().clickAtPosition(label, x, y);
    }

    // ---- capture a field's value for the report (and for later steps, as {name})

    @When("the user captures the {string} field as {string}")
    public void webCaptures(String label, String name) {
        web().capture(label, name);
    }

    @When("the user captures the focused field as {string}")
    public void webCapturesFocused(String name) {
        web().capture("", name);
    }

    @When("in Forms the user captures the {string} field of {string} as {string}")
    public void formsCaptures(String label, String window, String name) {
        forms().capture(window, label, name);
    }

    @When("in Forms the user captures the focused field of {string} as {string}")
    public void formsCapturesFocused(String window, String name) {
        forms().capture(window, "", name);
    }
}
