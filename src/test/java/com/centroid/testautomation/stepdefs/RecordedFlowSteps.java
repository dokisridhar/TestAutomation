package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.forms.FormsNames;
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

    /** Switches the page objects used by the following steps; written around steps copied from a setup feature. */
    @io.cucumber.java.en.Given("the steps of flow {string} follow")
    public void useFlow(String slug) {
        flow = slug;
        web = null;
        forms = null;
    }

    @Before(order = 1)
    public void bindFlow(Scenario scenario) {
        flow = scenario.getSourceTagNames().stream().filter(t -> t.startsWith(FLOW_TAG))
                .map(t -> t.substring(FLOW_TAG.length())).findFirst().orElse(null);
        web = null;
        forms = null;
        com.centroid.testautomation.core.forms.RecordRow.clear();
    }

    private RecordedWebFlow web() {
        if (web == null) {
            web = controlled(RecordedWebFlow.class, create(RecordedWebFlow.class, WEB_PACKAGES, "WebPage"));
        }
        return web;
    }

    private RecordedFormsFlow forms() {
        if (forms == null) {
            forms = controlled(RecordedFormsFlow.class, create(RecordedFormsFlow.class, FORMS_PACKAGES, "FormsPage"));
        }
        return forms;
    }

    /** Every action on the page object can be paused, retried or handed to the person (see {@code PlaybackControl}). */
    private <T> T controlled(Class<T> type, T page) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            Object[] result = {method.getReturnType() == boolean.class ? Boolean.TRUE : null};
            com.centroid.testautomation.core.PlaybackControl.guard(() -> {
                try {
                    result[0] = method.invoke(page, args);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    if (e.getCause() instanceof RuntimeException r) {
                        throw r;
                    }
                    if (e.getCause() instanceof Error error) {
                        throw error;
                    }
                    throw new IllegalStateException(e.getCause());
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }, RecordedFlowSteps::markManual);
            return result[0];
        }));
    }

    private static void markManual() {
        com.centroid.testautomation.core.ScenarioContext.sink().ifPresent(s -> s.attach(
                "{\"flag\":\"warning\",\"text\":\"Done by hand by the person watching the run\"}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8), "application/x-ebs-step", "ebs-step"));
    }

    private <T> T create(Class<T> type, String[] packages, String suffix) {
        if (flow == null || flow.isBlank()) {
            // a test written without a recording
            return type.cast(type == RecordedWebFlow.class ? new com.centroid.testautomation.pages.web.GenericWebPage()
                    : new com.centroid.testautomation.pages.forms.GenericFormsPage());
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

    @When("the user presses {string}")
    public void webPresses(String key) {
        if (com.centroid.testautomation.core.forms.ItemGuard.skipping()) {
            return; // this loop item has no value
        }
        web().press(key);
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
        context.markFormsOpened(); // so that "the user ends the EBS session" closes the applet too
    }

    @When("in Forms the user selects {string} in {string}")
    public void formsSelects(String label, String window) {
        if (com.centroid.testautomation.core.forms.ItemGuard.skipping()) {
            return; // this loop item has no value
        }
        var t = FormsNames.resolve(window, CapturedValues.resolve(label));
        forms().select(t.window(), t.label());
    }

    @When("in Forms the user enters {string} in the {string} field of {string}")
    public void formsEnters(String value, String label, String window) {
        if (com.centroid.testautomation.core.forms.ItemGuard.skipping()) {
            return; // this loop item has no value
        }
        var t = FormsNames.resolve(window, label);
        forms().enter(t.window(), t.label(), CapturedValues.resolve(value));
    }

    @When("in Forms the user chooses {string} in the {string} list of {string}")
    public void formsChooses(String value, String label, String window) {
        var t = FormsNames.resolve(window, label);
        com.centroid.testautomation.core.PlaybackControl.guard(() -> com.centroid.testautomation.core.forms.PopListChooser
                .choose(t.window(), t.label(), CapturedValues.resolve(value)), RecordedFlowSteps::markManual);
    }

    @When("in Forms the user enters the secret {string} in the {string} field of {string}")
    public void formsEntersSecret(String key, String label, String window) {
        var t = FormsNames.resolve(window, label);
        forms().enterSecret(t.window(), t.label(), ConfigManager.getInstance().getRequired(key));
    }

    // ---- moving between forms, checked through the Forms agent

    /** One press of the Exit key, then the window must be gone; never repeated, so it cannot exit the application. */
    @When("in Forms the user closes the {string} window")
    public void formsCloses(String window) {
        com.centroid.testautomation.core.forms.FormsChecks.awaitOpen(window);
        forms().press("F4");
        com.centroid.testautomation.core.forms.FormsChecks.awaitClosed(window);
    }

    @When("the Forms window {string} should be open")
    public void formsWindowOpen(String window) {
        com.centroid.testautomation.core.forms.FormsChecks.awaitOpen(window);
    }

    @When("the {string} field of {string} should be empty")
    public void formsFieldEmpty(String label, String window) {
        var t = FormsNames.resolve(window, label);
        com.centroid.testautomation.core.forms.FormsChecks.awaitEmpty(t.window(), t.label());
    }

    // ---- multi-line entry (written into the feature that a data file run generates)

    @When("in Forms the user starts a new record from the {string} field of {string}")
    public void formsNewRecord(String label, String window) {
        var t = FormsNames.resolve(window, label);
        com.centroid.testautomation.core.PlaybackControl.guard(() -> com.centroid.testautomation.core.forms.RecordRow
                .next(t.window(), t.label(), () -> forms().press("Down"), () -> forms().press("Tab")),
                RecordedFlowSteps::markManual);
    }

    @When("in Forms the user has entered the last line")
    public void formsLastLine() {
        com.centroid.testautomation.core.forms.RecordRow.clear();
    }

    @When("in Forms the user selects all lines of {string}")
    public void formsSelectsAllLines(String window) {
        if (com.centroid.testautomation.core.forms.ItemGuard.skipping()) {
            return; // this loop item has no value
        }
        var t = FormsNames.resolve(window, "Select Line");
        com.centroid.testautomation.core.PlaybackControl.guard(
                () -> com.centroid.testautomation.core.forms.SelectLines.all(t.window()), RecordedFlowSteps::markManual);
    }

    @When("in Forms the user ticks line {int} of {string}")
    public void formsTicksLine(int line, String window) {
        setLine(line, window, true);
    }

    @When("in Forms the user unticks line {int} of {string}")
    public void formsUnticksLine(int line, String window) {
        setLine(line, window, false);
    }

    private void setLine(int line, String window, boolean tick) {
        if (com.centroid.testautomation.core.forms.ItemGuard.skipping()) {
            return; // this loop item has no value
        }
        var t = FormsNames.resolve(window, "Select Line");
        com.centroid.testautomation.core.PlaybackControl.guard(
                () -> com.centroid.testautomation.core.forms.SelectLines.line(t.window(), line, tick),
                RecordedFlowSteps::markManual);
    }

    @When("in Forms the user opens {string} from the Navigator")
    public void opensFromNavigator(String menuPath) {
        awaitForms();
        context.formsNavigator().openFromNavigator(menuPath);
    }

    @When("in Forms the user switches the responsibility to {string}")
    public void switchesResponsibilityInForms(String responsibility) {
        awaitForms();
        context.formsNavigator().switchResponsibility(responsibility);
    }

    @When("in Forms the user returns to the Navigator")
    public void returnsToNavigator() {
        awaitForms();
        context.formsNavigator().returnToNavigator();
    }

    private void awaitForms() {
        context.formsNavigator().waitForFormsLaunch(com.centroid.testautomation.core.config.ConfigManager
                .getInstance().getInt("forms.timeout.seconds", 45));
    }

    /** A pause written by hand, for a screen that is slow or that someone wants to look at. */
    @When("the user waits {int} seconds")
    public void waits(int seconds) throws InterruptedException {
        long end = System.nanoTime() + java.time.Duration.ofSeconds(seconds).toNanos();
        while (System.nanoTime() < end) {
            com.centroid.testautomation.core.RunStopSignal.check(); // the Stop button still works during a long pause
            Thread.sleep(200);
        }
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
        // by name through the agent first: it does not depend on where the menu is drawn
        var byName = com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().menu(path);
        if (byName.ok()) {
            return;
        }
        if (byName.why().contains("disabled")) {
            throw new com.centroid.testautomation.core.forms.FormsElementNotFoundException(
                    "Menu '" + path + "' is greyed out in this form.");
        }
        forms().chooseMenu(path, positions, key);
    }

    @When("in Forms the user presses the toolbar button {string}")
    public void formsPressesToolbarButton(String name) {
        awaitForms();
        com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressNamed(name);
    }

    @When("in Forms the user opens the list entry {string}")
    public void formsOpensListEntry(String name) {
        awaitForms();
        com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressNamed(name);
    }

    @When("in Forms the user selects the tree entry {string}")
    public void formsSelectsTreeEntry(String path) {
        awaitForms();
        com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressItem(true, path, "select");
    }

    @When("in Forms the user opens the tree entry {string}")
    public void formsOpensTreeEntry(String path) {
        awaitForms();
        com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressItem(true, path, "open");
    }

    @When("in Forms the user expands the tree entry {string}")
    public void formsExpandsTreeEntry(String path) {
        awaitForms();
        com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressItem(true, path, "expand");
    }

    @When("in Forms the user collapses the tree entry {string}")
    public void formsCollapsesTreeEntry(String path) {
        awaitForms();
        com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressItem(true, path, "collapse");
    }

    @When("in Forms the user selects the grid row where {string} is {string}")
    public void formsSelectsGridRow(String column, String value) {
        awaitForms();
        com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressItem(false, column + " = " + value, "select");
    }

    @When("in Forms the user selects row {int} of the grid column {string}")
    public void formsSelectsGridCell(int row, String column) {
        awaitForms();
        com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressItem(false, column + " # " + row, "select");
    }

    @When("in Forms the user opens the grid row where {string} is {string}")
    public void formsOpensGridRow(String column, String value) {
        awaitForms();
        com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressItem(false, column + " = " + value, "open");
    }

    @When("in Forms the user opens row {int} of the grid column {string}")
    public void formsOpensGridCell(int row, String column) {
        awaitForms();
        com.centroid.testautomation.core.forms.FormsAgentClient.getInstance().pressItem(false, column + " # " + row, "open");
    }

    @When("in Forms the user chooses the menu {string}")
    public void formsChoosesMenuByName(String path) {
        awaitForms();
        context.formsNavigator().chooseMenu(path);
    }

    @When("in Forms the user opens the function {string}")
    public void opensFunction(String name) {
        awaitForms();
        context.formsNavigator().openFunction(name);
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
        var t = FormsNames.resolve(window, label);
        forms().capture(t.window(), t.label(), name);
    }

    @When("in Forms the user captures the focused field of {string} as {string}")
    public void formsCapturesFocused(String window, String name) {
        forms().capture(FormsNames.resolve(window, "").window(), "", name);
    }
}
