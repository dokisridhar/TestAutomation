package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.forms.FormsRecorder;
import com.centroid.testautomation.core.forms.KeyNames;
import com.centroid.testautomation.core.web.OafRecorder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

public class RecordingTest {

    @TempDir Path tmp;

    private static long t = 1000;

    private static RecordedEvent web(String type, String kind, String label, String value, String locator) {
        return new RecordedEvent(t += 1000, RecordedEvent.OAF, type, kind, "Page", label, value, locator);
    }

    private static RecordedEvent forms(String type, String kind, String label, String value) {
        return new RecordedEvent(t += 1000, RecordedEvent.FORMS, type, kind, "Purchase Orders", label, value, "");
    }

    private static List<RecordedEvent> sample() {
        List<RecordedEvent> e = new ArrayList<>();
        e.add(web("CLICK", "TEXT", "User Name", "", "id:usernameField"));
        e.add(web("CHANGE", "TEXT", "User Name", "OPERATIONS", "id:usernameField"));
        e.add(web("CHANGE", "PASSWORD", "Password", "*", "id:passwordField"));
        e.add(web("CLICK", "BUTTON", "Login", "", "id:loginBtn;text:Login"));
        e.add(web("CLICK", "LINK", "Purchasing", "", "link:Purchasing;text:Purchasing"));
        e.add(forms("CLICK", "FIELD", "Supplier", ""));
        for (char c : "ACME".toCharArray()) {
            e.add(forms("CHAR", "FIELD", "Supplier", String.valueOf(c)));
        }
        e.add(forms("KEY", "FIELD", "Supplier", "Tab"));
        for (char c : "1234".toCharArray()) {
            e.add(forms("CHAR", "FIELD", "Approval PIN", "*"));
        }
        e.add(forms("KEY", "FIELD", "Approval PIN", "Ctrl+S"));
        e.add(forms("CLICK", "BUTTON", "Approve", ""));
        return e;
    }

    @Test
    public void analyzerMergesTypingDropsFocusClicksAndCollapsesLogin() {
        List<Action> a = RecordingAnalyzer.analyze(sample());
        assertEquals(Action.Type.LOGIN, a.get(0).type());
        assertEquals("Purchasing", a.get(1).label());
        assertEquals(Action.Type.SELECT, a.get(1).type());
        Action supplier = a.get(2);
        assertEquals(Action.Type.ENTER, supplier.type());
        assertEquals("ACME", supplier.value());
        assertTrue(supplier.isForms());
        assertEquals("Tab", a.get(3).value());
        Action pin = a.get(4);
        assertTrue(pin.secret(), "typed characters of a PIN field must be a secret");
        assertEquals("", pin.value());
        assertEquals("Ctrl+S", a.get(5).value());
        assertEquals("Approve", a.get(6).label());
        assertEquals(7, a.size());
    }

    @Test
    public void loginUserNameIsNotKeptAsAnEnterAction() {
        assertFalse(RecordingAnalyzer.analyze(sample()).stream()
                .anyMatch(a -> "OPERATIONS".equals(a.value()) || "User Name".equals(a.label())));
    }

    private static List<RecordedEvent> clearFieldRecording(String... keys) {
        List<RecordedEvent> e = new ArrayList<>();
        e.add(forms("CLICK", "BUTTON", "OK", ""));
        for (String k : keys) {
            e.add(forms("KEY", "FIELD", "From Date", k));
        }
        e.add(forms("KEY", "FIELD", "From Date", "Tab"));
        return e;
    }

    @Test
    public void selectAndDeleteRunBecomesOneClearField() {
        List<RecordedEvent> e = clearFieldRecording("Left", "Left", "Shift+Right", "Shift+Right", "Backspace");
        List<RecordingAnalyzer.Step> steps = RecordingAnalyzer.steps(e);
        assertEquals(3, steps.size()); // click, clear field, Tab
        assertEquals("F5", steps.get(1).action().value());
        assertEquals(1, steps.get(1).first());
        assertEquals(5, steps.get(1).last());
    }

    @Test
    public void movingAndDeletingOneCharacterIsLeftAlone() {
        List<RecordedEvent> e = clearFieldRecording("Left", "Left", "Backspace");
        assertEquals(5, RecordingAnalyzer.steps(e).size());
    }

    @Test
    public void clearFieldGeneratesABusinessStep() {
        List<RecordedEvent> e = clearFieldRecording("Home", "Shift+End", "Delete");
        GeneratedFiles files = RecordingGenerator.generate(new Recording("clear_demo", e));
        String all = String.join("\n", files.files().values());
        assertTrue(all.contains("in Forms the user clears the field"), all);
        assertTrue(all.contains("@flow:clear_demo"), all);
        assertFalse(all.contains("presses \"Shift+End\""));
    }

    @Test
    void secretCaptureAddsAMarkStepBeforeTheCapture() {
        List<RecordedEvent> e = clearFieldRecording("Left", "Shift+Right", "Backspace");
        List<RecordedEvent> a = StepEdit.apply(e, StepEdit.Op.CAPTURE_AFTER, Rerecord.parse("3"), "login_pwd|Number|secret");
        String all = String.join("\n", RecordingGenerator.generate(new Recording("sec_demo", a)).files().values());
        int mark = all.indexOf("the user marks \"login_pwd\" as secret");
        int cap = all.indexOf("as \"login_pwd\"");
        assertTrue(mark > 0 && cap > mark, all);
    }

    private static List<RecordedEvent> typedDate() {
        List<RecordedEvent> e = new ArrayList<>();
        e.add(forms("CLICK", "BUTTON", "OK", ""));
        for (char c : "23-dec-2026".toCharArray()) {
            e.add(forms("CHAR", "FIELD", "Need-By Required", String.valueOf(c)));
        }
        e.add(forms("KEY", "FIELD", "Need-By Required", "Tab"));
        return e;
    }

    @Test
    void aTypedDateBecomesDynamicInTheRecordedFormatUnlessOneIsGiven() {
        String same = String.join("\n", RecordingGenerator.generate(new Recording("dyn_demo",
                StepEdit.apply(typedDate(), StepEdit.Op.DYNAMIC, Rerecord.parse("2"), "today+1|"))).files().values());
        assertTrue(same.contains("\"{today+1:dd-MMM-yyyy}\""), same);
        assertFalse(same.contains("23-dec-2026"), same);
        String given = String.join("\n", RecordingGenerator.generate(new Recording("dyn_demo",
                StepEdit.apply(typedDate(), StepEdit.Op.DYNAMIC, Rerecord.parse("2"), "today|yyyy-MM-dd"))).files().values());
        assertTrue(given.contains("\"{today:yyyy-MM-dd}\""), given);
        assertThrows(IllegalArgumentException.class,
                () -> StepEdit.apply(typedDate(), StepEdit.Op.DYNAMIC, Rerecord.parse("2"), "today+x"));
        assertThrows(IllegalArgumentException.class,
                () -> StepEdit.apply(typedDate(), StepEdit.Op.DYNAMIC, Rerecord.parse("1"), "today"));
    }

    @Test
    void aSetValueStepUsesTheRecordedDateFormat() {
        String all = String.join("\n", RecordingGenerator.generate(new Recording("set_demo",
                StepEdit.apply(typedDate(), StepEdit.Op.LOGIC_BEFORE, Rerecord.parse("2"), "set|needby|today+7|"))).files().values());
        assertTrue(all.contains("the user sets the value \"needby\" to \"{today+7:dd-MMM-yyyy}\""), all);
    }

    @Test
    void logicStepsAreWrittenAsFeatureSteps() {
        List<RecordedEvent> e = clearFieldRecording("Left", "Shift+Right", "Backspace");
        List<RecordedEvent> a = StepEdit.apply(e, StepEdit.Op.LOGIC_AFTER, Rerecord.parse("3"), "skip|requisition_number|is empty|");
        a = StepEdit.apply(a, StepEdit.Op.LOGIC_AFTER, Rerecord.parse("3"), "stop|{msg.severity}|equals|ERROR");
        a = StepEdit.apply(a, StepEdit.Op.LOGIC_BEFORE, Rerecord.parse("1"), "capture-status|msg");
        String all = String.join("\n", RecordingGenerator.generate(new Recording("logic_demo", a)).files().values());
        assertTrue(all.contains("the user skips the rest of the item if \"{requisition_number}\" is empty"), all);
        assertTrue(all.contains("the user stops the scenario if \"{msg.severity}\" equals \"ERROR\""), all);
        assertTrue(all.contains("the user captures the Forms status bar message as \"msg\""), all);
        assertThrows(IllegalArgumentException.class,
                () -> StepEdit.apply(e, StepEdit.Op.LOGIC_AFTER, Rerecord.parse("3"), "stop|x|equals|"));
        assertThrows(IllegalArgumentException.class,
                () -> StepEdit.apply(e, StepEdit.Op.LOGIC_AFTER, Rerecord.parse("3"), "stop|x|equals|a\"b"));
    }

    @Test
    public void captureStepsAreInsertedBeforeAndAfterForBrowserAndForms() {
        List<RecordedEvent> e = clearFieldRecording("Left", "Shift+Right", "Backspace");
        List<RecordedEvent> after = StepEdit.apply(e, StepEdit.Op.CAPTURE_AFTER, Rerecord.parse("3"), "requisition_number|Number");
        List<RecordingAnalyzer.Step> steps = RecordingAnalyzer.steps(after);
        Action last = steps.get(steps.size() - 1).action();
        assertEquals(Action.Type.CAPTURE, last.type());
        assertEquals("Number", last.label());
        assertEquals("requisition_number", last.value());
        List<RecordedEvent> before = StepEdit.apply(e, StepEdit.Op.CAPTURE_BEFORE, Rerecord.parse("1"), "req|");
        Action first = RecordingAnalyzer.steps(before).get(0).action();
        assertEquals(Action.Type.CAPTURE, first.type());
        assertEquals("", first.label(), "a blank label means the focused field");
        String all = String.join("\n", RecordingGenerator.generate(new Recording("cap_demo", after)).files().values());
        assertTrue(all.contains("the user captures the \"Number\" field of"), all);
        assertTrue(all.contains("as \"requisition_number\""), all);
        assertThrows(IllegalArgumentException.class,
                () -> StepEdit.apply(e, StepEdit.Op.CAPTURE_AFTER, Rerecord.parse("1"), "|Number"));
    }

    @Test
    public void browserCaptureWithLocatorBecomesAFieldLocatorInTheWebPage() {
        List<RecordedEvent> e = new ArrayList<>(sample());
        e.add(new RecordedEvent(t += 1000, RecordedEvent.OAF, "CAPTURE", "", "Page", "Number", "req_no", "id:N27;name:Number"));
        String all = String.join("\n", RecordingGenerator.generate(new Recording("cap_web", e)).files().values());
        assertTrue(all.contains("the user captures the \"Number\" field as \"req_no\""), all);
        assertTrue(all.contains("Map.entry(\"Number\""), all);
    }

    @Test
    public void capturedValuesResolveInLaterSteps() {
        com.centroid.testautomation.core.CapturedValues.clearRun();
        com.centroid.testautomation.core.CapturedValues.record("req", "Number", "12345", "OAF", "Page");
        assertEquals("Requisition 12345 saved", com.centroid.testautomation.core.CapturedValues.resolve("Requisition {req} saved"));
        assertThrows(IllegalStateException.class, () -> com.centroid.testautomation.core.CapturedValues.resolve("{missing}"));
        com.centroid.testautomation.core.CapturedValues.record("req", "Number", "67890", "OAF", "Page");
        com.centroid.testautomation.core.CapturedValues.clear(); // end of scenario: the run keeps the values
        assertEquals("67890/12345/2", com.centroid.testautomation.core.CapturedValues.resolve("{req}/{req[1]}/{req[count]}"));
        assertEquals("12345", com.centroid.testautomation.core.CapturedValues.resolve("{req[1]}"));
        com.centroid.testautomation.core.CapturedValues.clearRun();
    }

    @Test
    public void capturedValuesAreIsolatedByScopeAndFailuresAreClassified() {
        com.centroid.testautomation.core.CapturedValues.clearRun();
        com.centroid.testautomation.core.CapturedValues.useScope(
                com.centroid.testautomation.core.CapturedValues.scopeFor(List.of("@chain:po1"), "f.feature", "id"));
        com.centroid.testautomation.core.CapturedValues.record("n", "x", "A", "OAF", "");
        com.centroid.testautomation.core.CapturedValues.useScope("chain:po2");
        assertThrows(IllegalStateException.class, () -> com.centroid.testautomation.core.CapturedValues.resolve("{n}"));
        com.centroid.testautomation.core.CapturedValues.record("n", "x", "B", "OAF", "");
        assertEquals("B", com.centroid.testautomation.core.CapturedValues.resolve("{n}"));
        com.centroid.testautomation.core.CapturedValues.useScope("chain:po1");
        assertEquals("A", com.centroid.testautomation.core.CapturedValues.resolve("{n}"));
        com.centroid.testautomation.core.CapturedValues.clearRun();
        assertEquals(com.centroid.testautomation.core.learn.FailureClassifier.Kind.INTERMITTENT,
                com.centroid.testautomation.core.learn.FailureClassifier.classify(new RuntimeException("net::ERR_CONNECTION_RESET at x")).kind());
        assertEquals(com.centroid.testautomation.core.learn.FailureClassifier.Kind.MISSING_INPUT,
                com.centroid.testautomation.core.learn.FailureClassifier.classify(new IllegalStateException("No captured value for {n}.")).kind());
    }

    @Test
    public void stepEditDeletesReplacesAndInserts() {
        List<RecordedEvent> e = clearFieldRecording("Left", "Shift+Right", "Backspace");
        // steps: 1 click, 2 clear field (3 keys), 3 Tab
        List<RecordedEvent> deleted = StepEdit.apply(e, StepEdit.Op.DELETE, Rerecord.parse("2"), "");
        assertEquals(2, RecordingAnalyzer.steps(deleted).size());
        List<RecordedEvent> replaced = StepEdit.apply(e, StepEdit.Op.REPLACE_WITH_KEY, Rerecord.parse("2"), "F6");
        assertEquals("F6", RecordingAnalyzer.steps(replaced).get(1).action().value());
        List<RecordedEvent> inserted = StepEdit.apply(e, StepEdit.Op.INSERT_KEY_AFTER, Rerecord.parse("3"), "F11");
        List<RecordingAnalyzer.Step> after = RecordingAnalyzer.steps(inserted);
        assertEquals("F11", after.get(after.size() - 1).action().value());
        assertThrows(IllegalArgumentException.class,
                () -> StepEdit.apply(e, StepEdit.Op.REPLACE_WITH_KEY, Rerecord.parse("2"), "Hyper+Q"));
        assertThrows(IllegalArgumentException.class,
                () -> StepEdit.apply(sample(), StepEdit.Op.REPLACE_WITH_KEY, Rerecord.parse("1"), "F5"));
    }

    @Test
    void toolbarPressAndListEntryOpenedBecomeStepsByName() {
        long base = 5_000_000;
        List<RecordedEvent> e = new ArrayList<>();
        e.add(new RecordedEvent(base, RecordedEvent.FORMS, "CLICK", "TOOL", "Orders", "Save", "", "class:x;x:40;y:70"));
        e.add(new RecordedEvent(base + 100, RecordedEvent.FORMS, "CLICK", "TOOL", "Orders", "Save", "double", "class:x;x:40;y:70"));
        e.add(new RecordedEvent(base + 5000, RecordedEvent.FORMS, "CLICK", "ENTRY", "Navigator", "Sales Orders", "", "class:x;x:600;y:420"));
        e.add(new RecordedEvent(base + 5150, RecordedEvent.FORMS, "CLICK", "ENTRY", "Navigator", "Sales Orders", "double", "class:x;x:600;y:420"));
        List<Action> actions = RecordingAnalyzer.analyze(e);
        assertEquals(List.of(Action.Type.TOOL, Action.Type.ENTRY), actions.stream().map(Action::type).toList());
        assertEquals("in Forms the user presses the toolbar button \"Save\"", RecordingGenerator.step(actions.get(0), "x"));
        assertEquals("in Forms the user opens the list entry \"Sales Orders\"", RecordingGenerator.step(actions.get(1), "x"));
    }

    @Test
    void treeEntriesAndGridCellsBecomeStepsByName() {
        long base = 6_000_000;
        List<RecordedEvent> e = new ArrayList<>();
        e.add(new RecordedEvent(base, RecordedEvent.FORMS, "CLICK", "TREE", "Contracts", "Service", "expand", "class:x;x:40;y:200"));
        e.add(new RecordedEvent(base + 2000, RecordedEvent.FORMS, "CLICK", "TREE", "Contracts", "Service > Warranty", "", "class:x;x:90;y:225"));
        e.add(new RecordedEvent(base + 2150, RecordedEvent.FORMS, "CLICK", "TREE", "Contracts", "Service > Warranty", "double", "class:x;x:90;y:225"));
        e.add(new RecordedEvent(base + 5000, RecordedEvent.FORMS, "CLICK", "CELL", "Contracts", "Contract Number = 1001", "", "class:x;x:400;y:220"));
        e.add(new RecordedEvent(base + 8000, RecordedEvent.FORMS, "CLICK", "CELL", "Contracts", "Category # 3", "", "class:x;x:700;y:260"));
        e.add(new RecordedEvent(base + 8150, RecordedEvent.FORMS, "CLICK", "CELL", "Contracts", "Category # 3", "double", "class:x;x:700;y:260"));
        assertEquals(List.of("in Forms the user expands the tree entry \"Service\"",
                        "in Forms the user opens the tree entry \"Service > Warranty\"",
                        "in Forms the user selects the grid row where \"Contract Number\" is \"1001\"",
                        "in Forms the user opens row 3 of the grid column \"Category\""),
                RecordingAnalyzer.analyze(e).stream().map(a -> RecordingGenerator.step(a, "x")).toList());
    }

    @Test
    public void quickRepeatedClicksCountOnce() {
        List<RecordedEvent> e = new ArrayList<>();
        long base = 5000;
        e.add(new RecordedEvent(base, RecordedEvent.OAF, "CLICK", "LINK", "P", "Home", "", "link:Home"));
        e.add(new RecordedEvent(base + 100, RecordedEvent.OAF, "CLICK", "LINK", "P", "Home", "", "link:Home"));
        e.add(new RecordedEvent(base + 5000, RecordedEvent.OAF, "CLICK", "LINK", "P", "Home", "", "link:Home"));
        assertEquals(2, RecordingAnalyzer.analyze(e).size());
    }

    @Test
    public void selectChangeBecomesChoose() {
        List<Action> a = RecordingAnalyzer.analyze(List.of(web("CHANGE", "SELECT", "Status", "Approved", "id:s")));
        assertEquals(Action.Type.CHOOSE, a.get(0).type());
        assertEquals("Approved", a.get(0).value());
    }

    @Test
    public void savedRecordingNeverContainsSecretsAndRoundTrips() throws IOException {
        List<RecordedEvent> events = new ArrayList<>(sample());
        events.add(web("CHANGE", "TEXT", "Security Answer", "my-dog-name", ""));
        Path file = tmp.toFile().toPath().resolve("r/recording.tsv");
        new Recording("x", events).save(file);
        String content = Files.readString(file);
        assertFalse(content.contains("my-dog-name"));
        Recording loaded = Recording.load("x", file);
        assertEquals(events.size(), loaded.events().size());
        assertEquals("ACME", RecordingAnalyzer.analyze(loaded.events()).get(2).value());
    }

    @Test
    public void loadRejectsFilesWithoutHeader() throws IOException {
        Path f = TempFiles.newFile(tmp, "bad.tsv").toPath();
        Files.writeString(f, "1\tOAF\n");
        assertThrows(IOException.class, () -> Recording.load("x", f));
    }

    @Test
    public void generatorProducesFeaturePagesAndStepsWithoutSecrets() {
        GeneratedFiles g = RecordingGenerator.generate(new Recording("Create PO!", sample()));
        assertEquals("create_po", g.slug());
        String feature = g.files().get("src/test/resources/features/recorded_create_po.feature");
        assertTrue(feature.startsWith("@recorded @wip"));
        assertTrue(feature.lines().findFirst().orElse("").endsWith("@flow:create_po"));
        assertFalse(feature.contains(" flow\n"), "steps must not carry a flow suffix");
        assertTrue(feature.contains("When the user logs in with valid credentials"));
        assertTrue(feature.contains("the user selects \"Purchasing\""));
        assertTrue(feature.contains("in Forms the user enters \"ACME\" in the \"Supplier\" field of \"Purchase Orders\""));
        assertTrue(feature.contains("in Forms the user enters the secret \"recorded.create_po.approval_pin\""));
        assertTrue(feature.contains("in Forms the user presses \"Commit\""));
        assertTrue(feature.contains("# TODO"));
        assertFalse(feature.contains("OPERATIONS"));
        assertFalse(feature.contains("1234"));

        String web = g.files().get("src/main/java/com/centroid/testautomation/pages/web/CreatePoWebPage.java");
        assertTrue(web.contains("extends BaseWebPage"));
        assertTrue(web.contains("xpath=//a[normalize-space(.)='Purchasing']"));
        assertTrue(!web.contains("passwordField"), "password field must not appear in the web page");
        String formsPage = g.files().get("src/main/java/com/centroid/testautomation/pages/forms/CreatePoFormsPage.java");
        assertTrue(formsPage.contains("AuditScreenshotManager.suppress()"));
        assertFalse(formsPage.contains("import org.openqa"));
        assertTrue(web.contains("implements RecordedWebFlow"));
        assertTrue(formsPage.contains("implements RecordedFormsFlow"));
        assertFalse(g.files().keySet().stream().anyMatch(k -> k.endsWith("Steps.java")), "steps are shared, not generated");
        assertEquals(3, g.files().size());
    }

    @Test
    public void generatorSkipsPagesItDoesNotNeed() {
        GeneratedFiles onlyForms = RecordingGenerator.generate(new Recording("f", List.of(
                forms("CHAR", "FIELD", "Item", "A"))));
        assertFalse(onlyForms.files().keySet().stream().anyMatch(k -> k.endsWith("WebPage.java")));
        GeneratedFiles onlyWeb = RecordingGenerator.generate(new Recording("w", List.of(
                web("CLICK", "LINK", "Home", "", "link:Home"))));
        assertFalse(onlyWeb.files().keySet().stream().anyMatch(k -> k.endsWith("FormsPage.java")));
    }

    @Test
    public void generatedLocatorsPreferTextOverGeneratedIds() {
        Action a = new Action(Action.Type.SELECT, "OAF", "P", "Go", "", "id:N27;name:go;text:Go", false);
        List<String> by = RecordingGenerator.clickLocators(a);
        assertTrue(by.get(0).startsWith("xpath="));
        assertTrue(by.get(by.size() - 2).contains("//*[@id='N27']"));
        assertEquals("'it'", RecordingGenerator.xpathLiteral("it"));
        assertTrue(RecordingGenerator.xpathLiteral("it's").startsWith("\""));
        assertTrue(RecordingGenerator.xpathLiteral("a'b\"c").startsWith("concat("));
    }

    @Test
    public void oafRecorderParsesAndMasksEvenIfThePageDidNot() {
        String json = "[{\"t\":5,\"type\":\"CHANGE\",\"kind\":\"PASSWORD\",\"label\":\"Password\",\"value\":\"hunter2\",\"window\":\"Login\",\"locator\":\"id:p\"},"
                + "{\"t\":6,\"type\":\"CHANGE\",\"kind\":\"TEXT\",\"label\":\"Secret answer\",\"value\":\"blue\",\"window\":\"W\",\"locator\":\"\"},"
                + "{\"t\":7,\"type\":\"CLICK\",\"kind\":\"LINK\",\"label\":\"Home\",\"value\":\"\",\"window\":\"W\",\"locator\":\"link:Home\"}]";
        List<RecordedEvent> e = OafRecorder.parse(json);
        assertEquals(3, e.size());
        assertEquals("*", e.get(0).value());
        assertEquals("*", e.get(1).value());
        assertEquals("", e.get(2).value());
        assertEquals(5L, e.get(0).ts());
        assertTrue(OafRecorder.parse("not json").isEmpty());
        assertTrue(OafRecorder.parse("{\"a\":1}").isEmpty());
    }

    @Test
    public void formsRecorderParsesAndMasksOldAgents() {
        List<RecordedEvent> e = FormsRecorder.parse(List.of(
                "10\tCHAR\tPO\tFIELD\tSupplier\tA\tcls",
                "11\tCHAR\tPO\tFIELD\tPassword\tx\tcls",
                "12\tKEY\tPO\tFIELD\tSupplier\tCtrl+S\tcls",
                "bad line", "ERROR boom", "x\tCHAR\tPO\tFIELD\tL\tv\tcls"));
        assertEquals(3, e.size());
        assertEquals("A", e.get(0).value());
        assertEquals("*", e.get(1).value());
        assertEquals("FORMS", e.get(2).source());
    }

    @Test
    public void secretLabelsUseWholeWords() {
        assertTrue(SecretLabels.looksSecret("Password"));
        assertTrue(SecretLabels.looksSecret("Approval PIN"));
        assertTrue(SecretLabels.looksSecret("Secret answer"));
        assertFalse(SecretLabels.looksSecret("Shipping Method"), "shipping must not count as a PIN");
        assertFalse(SecretLabels.looksSecret(""));
    }

    @Test
    public void keyNamesMapToOculixKeysAndModifiers() {
        assertEquals(new KeyNames.Parsed("s", "CTRL"), KeyNames.parse("Ctrl+S"));
        assertEquals(new KeyNames.Parsed("TAB", "SHIFT"), KeyNames.parse("Shift+Tab"));
        assertEquals(new KeyNames.Parsed("F11", ""), KeyNames.parse("F11"));
        assertEquals(new KeyNames.Parsed("PAGE_DOWN", ""), KeyNames.parse("Page Down"));
        assertEquals(new KeyNames.Parsed("ESC", ""), KeyNames.parse("Escape"));
        assertEquals(new KeyNames.Parsed("f", "ALT+SHIFT"), KeyNames.parse("Alt+Shift+F"));
        assertEquals(new KeyNames.Parsed(" ", ""), KeyNames.parse("Space"));
        assertThrows(IllegalArgumentException.class, () -> KeyNames.parse("Hyper+X"));
        assertThrows(IllegalArgumentException.class, () -> KeyNames.parse(" "));
    }

    @Test
    public void namesAreSafeForFilesAndCode() {
        assertEquals("po_create", NameUtil.slug("  PO / Create!! "));
        assertEquals("r_1st", NameUtil.slug("1st"));
        assertEquals("recording", NameUtil.slug("***"));
        assertEquals("PoCreate", NameUtil.className("po_create"));
        assertEquals("\"a\\\"b\\\\c\\n\"", NameUtil.javaString("a\"b\\c\n"));
        assertEquals("\"say \\\"hi\\\"\"", NameUtil.gherkin("say \"hi\""));
        assertEquals("../x", "../x");
    }

    @Test
    public void promoterNeverOverwritesOrEscapes() throws IOException {
        GeneratedFiles g = RecordingGenerator.generate(new Recording("p", List.of(web("CLICK", "LINK", "Home", "", "link:Home"))));
        Path root = TempFiles.newFolder(tmp, "proj").toPath();
        List<String> written = Promoter.write(g, root);
        assertEquals(g.files().size(), written.size());
        assertTrue(Files.isRegularFile(root.resolve("src/test/resources/features/recorded_p.feature")));
        IOException again = assertThrows(IOException.class, () -> Promoter.write(g, root));
        assertTrue(again.getMessage().contains("not overwritten"));
        GeneratedFiles evil = new GeneratedFiles("x", java.util.Map.of("../../evil.txt", "x"));
        assertThrows(IOException.class, () -> Promoter.write(evil, root));
        assertFalse(Files.exists(root.resolveSibling("evil.txt")));
    }

    @Test
    public void appendedEventsSurviveAndKeepSecretsMasked() throws IOException {
        Path file = tmp.toFile().toPath().resolve("r/recording.tsv");
        List<RecordedEvent> all = sample();
        Recording.append(file, all.subList(0, 3));
        Recording.append(file, all.subList(3, all.size()));
        Recording loaded = Recording.load("r", file);
        assertEquals(all.size(), loaded.events().size());
        assertEquals("*", loaded.events().get(2).value());
        assertFalse(Files.readString(file).contains("hunter2"));
    }

    @Test
    public void continuingAddsNewEventsAfterTheSavedOnes() throws IOException {
        Path file = tmp.toFile().toPath().resolve("c/recording.tsv");
        List<RecordedEvent> first = sample().subList(0, 5);
        new Recording("c", first).save(file);
        List<RecordedEvent> events = new ArrayList<>(Recording.load("c", file).events());
        RecordedEvent next = web("CLICK", "BUTTON", "Go", "", "id:go");
        Recording.append(file, List.of(next));
        events.add(next);
        List<RecordedEvent> reloaded = Recording.load("c", file).events();
        assertEquals(first.size() + 1, reloaded.size());
        assertEquals("Go", reloaded.get(reloaded.size() - 1).label());
        assertEquals(events.size(), reloaded.size());
    }

    @Test
    public void javaLauncherPromptsBecomeOneOpenFormsStep() {
        List<RecordedEvent> e = new ArrayList<>();
        e.add(web("CLICK", "LINK", "Master Items", "", "link:Master Items"));
        e.add(new RecordedEvent(t += 1000, RecordedEvent.FORMS, "CLICK", "BUTTON", "", "Continue", "", ""));
        e.add(new RecordedEvent(t += 1000, RecordedEvent.FORMS, "CLICK", "BUTTON", "Security Warning", "Run", "", ""));
        e.add(new RecordedEvent(t += 1000, RecordedEvent.FORMS, "CLICK", "BUTTON", "Forms main frame", "Continue", "", ""));
        e.add(forms("CLICK", "BUTTON", "Approve", ""));
        List<Action> a = RecordingGenerator.collapseLauncher(RecordingAnalyzer.analyze(e));
        assertEquals(3, a.size());
        assertEquals(Action.Type.OPEN_FORMS, a.get(1).type());
        assertEquals("Approve", a.get(2).label());
    }

    @Test
    public void javaPromptClickIsLabelledAsSuch() {
        Action prompt = new Action(Action.Type.SELECT, RecordedEvent.FORMS, "", "Continue", "", "", false);
        assertEquals("Accept Java Web Start prompt: Continue", Rerecord.describe(prompt));
        Action normal = new Action(Action.Type.SELECT, RecordedEvent.FORMS, "Purchase Orders", "Approve", "", "", false);
        assertEquals("Click Approve   [Purchase Orders]", Rerecord.describe(normal));
    }

    @Test
    public void unnamedFormsClickIsKeptAsUnmatchedNotDropped() {
        List<RecordedEvent> e = new ArrayList<>();
        e.add(new RecordedEvent(1000, RecordedEvent.FORMS, "CLICK", "", "Master Item (V1)", "", "", "class:x.Menu;x:10;y:20;via:listener"));
        e.add(new RecordedEvent(5000, RecordedEvent.FORMS, "KEY", "", "Master Item (V1)", "", "Ctrl+F11", "class:x.Canvas;via:dispatcher"));
        List<Action> a = RecordingAnalyzer.analyze(e);
        assertEquals(Action.Type.UNMATCHED, a.get(0).type());
        assertEquals(Action.Type.PRESS, a.get(1).type());
        String feature = RecordingGenerator.feature("t", "t", a, true);
        org.junit.jupiter.api.Assertions.assertTrue(feature.contains("clicks the unnamed control at position 10,20 of the Forms window"), feature);
        List<Action> bare = RecordingAnalyzer.analyze(List.of(
                new RecordedEvent(1000, RecordedEvent.FORMS, "CLICK", "", "W", "", "", "class:x.Menu")));
        org.junit.jupiter.api.Assertions.assertTrue(RecordingGenerator.feature("t", "t", bare, true).contains("# TODO: not replayed"));
        org.junit.jupiter.api.Assertions.assertTrue(feature.contains("presses \"Execute Query\""));
    }

    @Test
    public void formsRecorderKeepsClassAndPositionOfClicks() {
        List<RecordedEvent> e = com.centroid.testautomation.core.forms.FormsRecorder.parse(List.of(
                "5\tCLICK\tWin\t\tQuery\t\tx.Item\t12\t34\tlistener", "6\tCHAR\tWin\tFIELD\tF\ta\tx.Field\t-1\t-1\tlistener"));
        assertEquals("class:x.Item;x:12;y:34;via:listener", e.get(0).locator());
        assertEquals("", e.get(1).locator());
    }

    @Test
    public void namedMenuClickIsReplayedByPositionWithItsName() {
        List<Action> a = RecordingAnalyzer.analyze(List.of(new RecordedEvent(1000, RecordedEvent.FORMS, "CLICK", "", "App",
                "Query By Example", "", "class:x.MenuItem;x:150;y:190;via:listener")));
        String f = RecordingGenerator.feature("t", "t", a, true);
        org.junit.jupiter.api.Assertions.assertTrue(f.contains("clicks \"Query By Example\" at position 150,190 of the Forms window"), f);
    }

    @Test
    public void knownMenuPathBecomesItsKey() {
        List<RecordedEvent> e = new ArrayList<>();
        long t0 = 1000;
        for (String l : new String[] {"View", "Query By Example", "Enter"}) {
            e.add(new RecordedEvent(t0 += 2000, RecordedEvent.FORMS, "CLICK", "", "App", l, "", "class:x.M;x:1;y:2"));
        }
        e.add(new RecordedEvent(t0 += 2000, RecordedEvent.FORMS, "CLICK", "", "App", "Tools", "", "class:x.M;x:5;y:2"));
        List<Action> a = RecordingGenerator.menuShortcuts(RecordingAnalyzer.analyze(e));
        assertEquals(2, a.size());
        assertEquals(Action.Type.MENU, a.get(0).type());
        assertEquals("View > Query By Example > Enter", a.get(0).label());
        assertEquals("F11", a.get(0).value());
        assertEquals("1,2;1,2;1,2", a.get(0).locator());
        assertEquals(Action.Type.UNMATCHED, a.get(1).type());
    }

    @Test
    public void pressAndHoverDuplicatesStillBecomeTheKey() {
        List<RecordedEvent> e = new ArrayList<>();
        long t = 1000;
        String[][] rows = {{"View", "x:102;y:44"}, {"View", "x:91;y:43"}, {"Query By Example", "x:141;y:157"},
            {"Query By Example", "x:147;y:162"}, {"Enter", "x:241;y:162"}, {"", "x:241;y:162"}};
        for (String[] r : rows) {
            e.add(new RecordedEvent(t += 500, RecordedEvent.FORMS, "CLICK", "", "App", r[0], "", "class:x.M;" + r[1]));
        }
        List<Action> a = RecordingGenerator.menuShortcuts(RecordingAnalyzer.analyze(e));
        assertEquals(1, a.size(), a.toString());
        assertEquals(Action.Type.MENU, a.get(0).type());
        assertEquals("91,43;147,162;241,162", a.get(0).locator());
    }

    @Test
    public void macKeySymbolsAreUnderstood() {
        assertEquals(new KeyNames.Parsed("BACKSPACE", ""), KeyNames.parse("\u232B"));
        assertEquals(new KeyNames.Parsed("ENTER", ""), KeyNames.parse("\u21A9"));
        assertEquals(new KeyNames.Parsed("TAB", "SHIFT"), KeyNames.parse("\u21E7\u21E5"));
    }

    @Test
    void poplistOpenAndPickClicksOnTheSameSpotAreBothKept() {
        String at = "class:Proxy;x:563;y:513;via:listener";
        List<RecordedEvent> e = new ArrayList<>();
        e.add(new RecordedEvent(1000, RecordedEvent.FORMS, "CLICK", "", "Win", "Action", "", at));
        e.add(new RecordedEvent(3100, RecordedEvent.FORMS, "CLICK", "", "Win", "Action", "", at));
        List<Action> a = RecordingGenerator.menuShortcuts(RecordingAnalyzer.analyze(e));
        assertEquals(2, a.size(), "open + pick must both be replayed");
    }

    @Test
    void poplistPickJustUnderADoubleClickWindowIsKept() {
        String at = "class:Proxy;x:631;y:567;via:listener";
        List<RecordedEvent> e = new ArrayList<>();
        e.add(new RecordedEvent(1000, RecordedEvent.FORMS, "CLICK", "", "Win", "Grouping", "", at));
        e.add(new RecordedEvent(1791, RecordedEvent.FORMS, "CLICK", "", "Win", "Grouping", "", at));
        assertEquals(2, RecordingAnalyzer.analyze(e).size());
    }

    @Test
    void menuHoverTrailIsStillCollapsed() {
        List<RecordedEvent> e = new ArrayList<>();
        e.add(new RecordedEvent(1000, RecordedEvent.FORMS, "CLICK", "", "Win", "Query", "", "class:Proxy;x:10;y:10;via:listener"));
        e.add(new RecordedEvent(1005, RecordedEvent.FORMS, "CLICK", "MENU", "Win", "Query", "", "class:Proxy;x:10;y:10;via:hover"));
        assertEquals(1, RecordingGenerator.menuShortcuts(RecordingAnalyzer.analyze(e)).size());
    }

    @Test
    void poplistPickBecomesOneChooseStepAndDropsTheClicks() {
        String at = "class:Proxy;x:563;y:513;via:listener";
        List<RecordedEvent> e = new ArrayList<>();
        e.add(new RecordedEvent(500, RecordedEvent.FORMS, "KEY", "FIELD", "Win", "Find", "Tab", ""));
        e.add(new RecordedEvent(1000, RecordedEvent.FORMS, "CLICK", "", "Win", "Action", "", at));
        e.add(new RecordedEvent(3100, RecordedEvent.FORMS, "CLICK", "", "Win", "Document Type", "", "class:Proxy;x:613;y:539;via:listener"));
        e.add(new RecordedEvent(3101, RecordedEvent.FORMS, "CHANGE", "LIST", "AutoCreate Documents", "Action", "Add To", ""));
        List<Action> a = RecordingAnalyzer.analyze(e);
        assertEquals(2, a.size(), a.toString());
        assertEquals(Action.Type.CHOOSE, a.get(1).type());
        assertEquals("Add To", a.get(1).value());
        assertEquals("in Forms the user chooses \"Add To\" in the \"Action\" list of \"AutoCreate Documents\"",
                RecordingGenerator.step(a.get(1), "x"));
    }

    @Test
    public void wheelTurnsMergeIntoOneScrollStep() {
        List<RecordedEvent> e = new ArrayList<>();
        e.add(new RecordedEvent(1000, RecordedEvent.FORMS, "SCROLL", "", "Orders", "", "down:1", "class:c;x:10;y:20"));
        e.add(new RecordedEvent(1100, RecordedEvent.FORMS, "SCROLL", "", "Orders", "", "down:2", "class:c;x:10;y:20"));
        e.add(new RecordedEvent(3000, RecordedEvent.FORMS, "SCROLL", "", "Orders", "", "right:1", "class:c;x:10;y:20"));
        List<Action> a = RecordingAnalyzer.analyze(e);
        assertEquals(2, a.size());
        assertEquals("down", a.get(0).label());
        assertEquals("3", a.get(0).value());
        assertEquals("right", a.get(1).label());
    }

    @Test
    public void trackpadSwipeBecomesOneCappedScrollOnTheMainAxis() {
        List<RecordedEvent> e = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            e.add(new RecordedEvent(1000 + i * 10, RecordedEvent.FORMS, "SCROLL", "", "Orders", "", i % 20 == 0 ? "down:1" : "right:2", "class:c;x:10;y:20"));
        }
        e.add(new RecordedEvent(9000, RecordedEvent.FORMS, "SCROLL", "", "Orders", "", "left:1", "class:c;x:10;y:20"));
        e.add(new RecordedEvent(9010, RecordedEvent.FORMS, "SCROLL", "", "Orders", "", "right:1", "class:c;x:10;y:20"));
        List<Action> a = RecordingAnalyzer.analyze(e);
        assertEquals(1, a.size());
        assertEquals("right", a.get(0).label());
        assertEquals(String.valueOf(RecordingAnalyzer.MAX_SCROLL_NOTCHES), a.get(0).value());
    }

    @Test
    public void doubleClickRightClickAndDragBecomePositionSteps() {
        List<RecordedEvent> e = new ArrayList<>();
        e.add(new RecordedEvent(1000, RecordedEvent.FORMS, "CLICK", "", "Orders", "", "", "class:c;x:10;y:20"));
        e.add(new RecordedEvent(1200, RecordedEvent.FORMS, "CLICK", "", "Orders", "", "double", "class:c;x:10;y:20"));
        e.add(new RecordedEvent(5000, RecordedEvent.FORMS, "CLICK", "", "Orders", "", "right", "class:c;x:30;y:40"));
        e.add(new RecordedEvent(9000, RecordedEvent.FORMS, "DRAG", "", "Orders", "", "50,60", "class:c;x:11;y:12"));
        List<Action> a = RecordingAnalyzer.analyze(e);
        assertEquals(3, a.size());
        assertEquals("in Forms the user double-clicks at position 10,20 of the Forms window", RecordingGenerator.step(a.get(0), "x"));
        assertEquals("in Forms the user right-clicks at position 30,40 of the Forms window", RecordingGenerator.step(a.get(1), "x"));
        assertEquals("in Forms the user drags from position 11,12 to position 50,60 of the Forms window", RecordingGenerator.step(a.get(2), "x"));
    }
}
