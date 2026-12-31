import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/**
 * Checks the rules that must not depend on a model, without Forms or Ollama. Run from the project root after
 * "mvn compile": java -cp "target/classes:src/test/resources:target/lib/*" tools/assistant/SelfTest.java
 */
public class SelfTest {
    static int checks, failed;

    static void check(String what, boolean ok) {
        checks++;
        if (ok) return;
        failed++;
        System.out.println("FAILED: " + what);
    }

    /** Export writes only phrases the framework has, and what it writes can be read back. */
    static void frameworkLink() throws Exception {
        List<JsonObject> did = new ArrayList<>();
        for (String a : new String[] {
                "{'op':'open','name':'Orders','responsibility':'R'}", "{'op':'enter','window':'W','label':'Item','value':'A1'}",
                "{'op':'key','value':'Tab'}", "{'op':'choose','window':'W','label':'Type','value':'Standard'}",
                "{'op':'click','window':'W','label':'Approve...'}", "{'op':'click','window':'W','label':'OK'}",
                "{'op':'tab','window':'W','label':'Lines'}", "{'op':'key','value':'Commit'}",
                "{'op':'capture','window':'W','label':'Number','as':'n'}", "{'op':'selectall','window':'W'}",
                "{'op':'menu','value':'File > Save'}", "{'op':'responsibility','name':'R2'}", "{'op':'wait','value':'2'}"})
            did.add(json(a));
        String text = FrameworkLink.export("a run", did, "", "Folder > Orders").feature();
        List<java.util.regex.Pattern> known = new ArrayList<>();
        try (var files = Files.walk(Path.of("src/test/java/com/centroid/testautomation/stepdefs"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                var m = java.util.regex.Pattern.compile("@(?:Given|When|Then|And)\\(\"((?:[^\"\\\\]|\\\\.)*)\"\\)").matcher(Files.readString(file));
                while (m.find()) {
                    String phrase = m.group(1).replace("\\\"", "\"").replace("\\\\", "\\");
                    if (!phrase.startsWith("^"))
                        phrase = "^\\Q" + phrase.replace("{string}", "\\E\"[^\"]*\"\\Q").replace("{int}", "\\E\\d+\\Q")
                                .replace("{word}", "\\E\\S+\\Q") + "\\E$";
                    known.add(java.util.regex.Pattern.compile(phrase));
                }
            }
        }
        List<String> unknown = text.lines().map(String::strip).filter(l -> l.matches("(Given|When|Then|And) .*"))
                .map(l -> l.substring(l.indexOf(' ') + 1)).filter(l -> known.stream().noneMatch(p -> p.matcher(l).find())).toList();
        check("every exported line is a step the framework has: " + unknown, !known.isEmpty() && unknown.isEmpty());

        FrameworkLink.Import back = FrameworkLink.read(text, "");
        String ops = back.steps().stream().map(s -> s.get("op").getAsString()).collect(java.util.stream.Collectors.joining(" "));
        check("an exported test is read back: " + ops,
                ops.equals("open set set approve click save read selectall menu responsibility wait") && back.skipped().isEmpty());
        check("the sign-in step gives the responsibility and menu", back.responsibility().equals("R") && back.menu().equals("Folder > Orders"));
        FrameworkLink.Import web = FrameworkLink.read("""
                Feature: f
                  Scenario: s
                    When the user selects "Resp"
                    And the user selects "Resp › Folder › Function"
                    And the Oracle Forms window should be open
                    And in Forms the user clicks the unnamed control at position 1,2 of the Forms window
                """, "");
        check("web menu clicks give the responsibility and menu", web.responsibility().equals("Resp") && web.menu().equals("Folder > Function"));
        check("a step the assistant cannot do is listed", web.skipped().size() == 1 && web.steps().isEmpty());
        String own = FrameworkLink.export("a run", List.of(json("{'op':'open','name':'Orders','responsibility':'R','menu':'A > Orders'}"),
                json("{'op':'enter','window':'W','label':'ItemList of Values','value':'A1'}")), "", "").feature();
        check("the run's own menu path signs in, and its form is not opened twice",
                own.contains("opened the Forms function \"A > Orders\"") && !own.contains("opens the function"));
        check("a field is named without what Forms adds to it", own.contains("in the \"Item\" field"));
    }

    static JsonObject json(String text) {
        return JsonParser.parseString(text.replace('\'', '"')).getAsJsonObject();
    }

    public static void main(String[] args) throws Exception {
        var menu = List.of("Window", "Window > Cascade", "Window > 1 Navigator - A", "Window > 2 Orders (B) - [New]");
        check("an open window is found by its numbered entry in the Window menu",
                "Window > 2 Orders (B) - [New]".equals(HybridAgent.windowEntry(menu, "Orders (B) - [New]")));
        check("a window the menu does not list is not chosen", HybridAgent.windowEntry(menu, "Orders") == null);
        String opened = HybridAgent.NEW_WINDOW + "Operations Accounting Flex\" opened";
        check("a window opened by a refused value says why", HybridAgent.withReason(opened, "status bar: APP-X: a value is missing")
                .equals(opened + " (status bar: APP-X: a value is missing)"));
        check("with nothing on the status bar the window is reported as before", HybridAgent.withReason(opened, null).equals(opened));
        review();
        fixes();
        frameworkLink();
        namespaces();
        rows();
        ticks();
        sheets();
        expected();
        verified();
        report();
        names();
        titles();
        forms();
        dataFiles();
        dates();
        signedIn();
        flatReply();
        sampleRequests();
        webPages();
        signOut();
        demo();
        recordedControls();
        System.out.println(failed == 0 ? "All " + checks + " checks passed." : failed + " of " + checks + " checks failed.");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void demo() {
        var e = new ArrayList<com.centroid.testautomation.core.record.RecordedEvent>();
        java.util.function.BiConsumer<String, String[]> forms = (type, x) -> e.add(new com.centroid.testautomation.core.record.RecordedEvent(
                e.size() * 1000L, "FORMS", type, x[0], x[1], x[2], x[3], x[4]));
        String first = "Orders (Org) - [New]", second = "Buy - [New]";
        for (String c : "Acx".split("")) forms.accept("CHAR", new String[] {"FIELD", first, "Customer Required", c, ""});
        forms.accept("KEY", new String[] {"FIELD", first, "Customer Required", "Backspace", ""});
        forms.accept("CHAR", new String[] {"FIELD", first, "Customer Required", "m", ""});
        forms.accept("CHAR", new String[] {"FIELD", first, "Lines tab page Qty", "2", "row:1"});
        forms.accept("KEY", new String[] {"FIELD", first, "Qty", "Ctrl+S", ""});
        forms.accept("KEY", new String[] {"FIELD", first, "Qty", "F4", ""});
        forms.accept("CHAR", new String[] {"FIELD", second, "Order", "90001", ""});
        var saved = Map.of("Orders", Map.of("Order Number", "90001"));
        JsonObject out = Demo.draft(e, Set.of(), Map.of(), saved, Set.of());
        var parts = out.getAsJsonArray("parts");
        check("a record made from another is a second skill", parts.size() == 2);
        JsonObject one = parts.get(0).getAsJsonObject(), values = one.getAsJsonObject("values");
        check("a corrected word is one value", values.getAsJsonObject("header").get("customer").getAsString().equals("Acm"));
        check("a row of a table is a line", values.getAsJsonArray("lines").size() == 1
                && one.getAsJsonObject("dictionary").getAsJsonObject("line").getAsJsonObject("qty").get("tab").getAsString().equals("Lines"));
        check("the number is named and passed on", one.getAsJsonObject("dictionary").get("number").getAsString().equals("Order Number")
                && parts.get(1).getAsJsonObject().getAsJsonArray("pass").toString().contains("header.order"));
        var at = new ArrayList<>(e.subList(0, 5));
        at.add(new com.centroid.testautomation.core.record.RecordedEvent(4500, "FORMS", "CHANGE", "FIELD", first, "Customer Required", "Acme Ltd", "list"));
        JsonObject picked = Demo.draft(at, Set.of(), Map.of(), Map.of(), Set.of(),
                List.of(new Demo.Said(4700, "Orders", "Customer", "Choose another")));
        check("a value picked from a list replaces what was typed, without a warning", picked.get("dropped").getAsJsonArray().isEmpty()
                && picked.getAsJsonArray("parts").get(0).getAsJsonObject().getAsJsonObject("values").getAsJsonObject("header")
                        .get("customer").getAsString().equals("Acme Ltd"));
        check("a message is kept for the notes", picked.getAsJsonArray("parts").get(0).getAsJsonObject().get("messages").toString().contains("Choose another"));
        java.util.function.BiFunction<String, String, com.centroid.testautomation.core.record.RecordedEvent> made = (type, value) ->
                new com.centroid.testautomation.core.record.RecordedEvent(0, "FORMS", type, type.equals("CLICK") ? "BUTTON" : "", "Orders", type.equals("CLICK") ? value : "",
                        type.equals("CLICK") ? "" : value, "");
        var switched = new ArrayList<>(List.of(made.apply("LOGIC", Demo.AT + "First"), made.apply("CLICK", "Switch Responsibility"),
                made.apply("CLICK", "Pick Me"), made.apply("LOGIC", Demo.SWITCHED + "Second"), e.get(0),
                made.apply("CLICK", "View Log"), made.apply("LOGIC", Demo.PAGE)));
        JsonObject viewed = Demo.draft(switched, Set.of(), Map.of(), Map.of(), Set.of()).getAsJsonArray("parts").get(0)
                .getAsJsonObject().getAsJsonObject("dictionary");
        check("a switched responsibility is the skill's, and the clicks that made it are not steps",
                viewed.get("responsibility").getAsString().equals("Second") && !viewed.toString().contains("Pick Me"));
        check("a button that opened a page says so", viewed.getAsJsonArray("before").toString().contains("\"opens\":\"page\""));
        var bar = new ArrayList<com.centroid.testautomation.core.record.RecordedEvent>(List.of(e.get(0),
                new com.centroid.testautomation.core.record.RecordedEvent(9000, "FORMS", "CLICK", "TOOL", first, "Show Navigator Help", "", "class:x;x:40;y:70")));
        check("a toolbar button is a click by its name", Demo.lines(bar).getLast().equals("Click Show Navigator Help")
                && Demo.draft(bar, Set.of(), Map.of(), Map.of(), Set.of()).toString().contains("\"target\":\"Show Navigator Help\""));
        var branch = new ArrayList<com.centroid.testautomation.core.record.RecordedEvent>(List.of(e.get(0),
                new com.centroid.testautomation.core.record.RecordedEvent(9000, "FORMS", "CLICK", "TREE", first, "Service > Warranty", "expand", "class:x;x:40;y:200"),
                new com.centroid.testautomation.core.record.RecordedEvent(19000, "FORMS", "CLICK", "CELL", first, "Contract Number = 1001", "double", "class:x;x:400;y:220")));
        String items = Demo.draft(branch, Set.of(), Map.of(), Map.of(), Set.of()).toString();
        check("a tree entry and a grid cell are clicks a run recognises", Demo.lines(branch).getLast().equals("Open grid cell Contract Number = 1001")
                && items.contains("\"target\":\"expand tree entry Service > Warranty\"") && items.contains("\"target\":\"open grid cell Contract Number = 1001\"")
                && HybridAgent.ITEM_CLICK.matcher("expand tree entry Service > Warranty").matches()
                && !HybridAgent.ITEM_CLICK.matcher("Open alt O").matches());
        check("the bar names both", Demo.lines(switched).contains("Switch responsibility to Second")
                && Demo.lines(switched).getLast().equals("A web page opened"));
        var submitted = new ArrayList<>(List.of(e.get(0), made.apply("CLICK", "Submit"), made.apply("CLICK", "No"),
                made.apply("CLICK", "View Log"), made.apply("LOGIC", Demo.PAGE), made.apply("LOGIC", Demo.CLOSED)));
        JsonObject whole = Demo.draft(submitted, Set.of(), Map.of(), Map.of(), Set.of()).getAsJsonArray("parts").get(0).getAsJsonObject();
        JsonObject again = Sheet.read(whole.get("sheet").getAsString());
        List<String> order = new ArrayList<>();
        again.getAsJsonArray("before").forEach(s -> order.add(HybridAgent.describe(s.getAsJsonObject())));
        check("every step is kept in order, answers to boxes too", order.size() == 4 && order.get(0).contains("{customer}")
                && order.get(1).equals("click Submit") && order.get(2).equals("click No") && order.get(3).equals("click View Log"));
        check("the saved sheet keeps the page and that it was closed", again.toString().contains("page-closed")
                && again.get("asRecorded").getAsString().equals("yes"));
        java.util.function.BiFunction<String, String, com.centroid.testautomation.core.record.RecordedEvent> typed = (window, value) ->
                new com.centroid.testautomation.core.record.RecordedEvent(0, "FORMS", "CHAR", "FIELD", window, "Name", value, "");
        var across = List.of(typed.apply("Request", "one"), new com.centroid.testautomation.core.record.RecordedEvent(0, "FORMS", "CLICK", "BUTTON",
                "Request", "Functions", "", ""), typed.apply("Find", "two"));
        JsonObject two = Demo.draft(across, Set.of("Functions"), Map.of(), Map.of(), Set.of()).getAsJsonArray("parts").get(0).getAsJsonObject();
        JsonObject kept = Sheet.read(two.get("sheet").getAsString()).getAsJsonObject("header");
        check("the same label in another window is its own field, and does not take that window's tab",
                kept.size() == 2 && kept.getAsJsonObject("nameFind").get("label").getAsString().equals("Name")
                && kept.getAsJsonObject("nameFind").get("window").getAsString().equals("Find") && !kept.toString().contains("Functions"));
        check("parts can be joined", Demo.draft(e, Set.of(), Map.of(), saved, Set.of(2)).getAsJsonArray("parts").size() == 1);
        check("the draft is a sheet that reads back", Sheet.read(one.get("sheet").getAsString()).getAsJsonObject("header").has("customer"));
    }

    /** Drop-downs, tick boxes, table lines, positions and scrolling, from recorded events to sheet and back. */
    static void recordedControls() {
        var events = new ArrayList<com.centroid.testautomation.core.record.RecordedEvent>();
        long[] at = {0};
        java.util.function.Consumer<String[]> did = x -> events.add(new com.centroid.testautomation.core.record.RecordedEvent(
                at[0] += 5000, "FORMS", x[0], x[1], "Orders", x[2], x[3], x[4]));
        var shown = FormsSnapshot.parse(List.of("LIST\tOrders\tOrder Type\tStandard\t10\t10\t80\t20\ttrue\tfalse\tx"));
        Map<String, String> values = new HashMap<>();
        Demo.picks(shown, events, values);
        did.accept(new String[] {"CLICK", "LIST", "Order Type", "", "class:x;x:10;y:10"});
        Demo.picks(shown, events, values);
        check("an open drop-down is not yet a choice", events.size() == 1);
        did.accept(new String[] {"CLICK", "", "", "", "class:x;x:10;y:40"});
        Demo.picks(FormsSnapshot.parse(List.of("LIST\tOrders\tOrder Type\tMixed\t10\t10\t80\t20\ttrue\tfalse\tx")), events, values);
        check("a choice in a drop-down is its value, not the clicks", events.size() == 1 && events.getFirst().value().equals("Mixed"));
        did.accept(new String[] {"CLICK", "CHECK", "Urgent", "", "class:x;x:10;y:60;row:1;state:false;ticked:0;lines:1;rows:1"});
        did.accept(new String[] {"CHAR", "FIELD", "Item", "A1", "row:1"});
        did.accept(new String[] {"KEY", "FIELD", "Item", "Down", "class:x"});
        did.accept(new String[] {"CHAR", "FIELD", "Item", "B2", "row:2"});
        did.accept(new String[] {"KEY", "FIELD", "Item", "Down", "class:x"});
        did.accept(new String[] {"CHAR", "FIELD", "Item", "C3", "row:2"}); // the table scrolled
        did.accept(new String[] {"CLICK", "CHECK", "Chosen", "", "class:x;x:5;y:90;row:2;state:false;ticked:0;lines:3;rows:4"});
        did.accept(new String[] {"SCROLL", "", "", "down:3", "class:x;x:200;y:150"});
        did.accept(new String[] {"CLICK", "", "", "right", "class:x;x:30;y:40"});
        did.accept(new String[] {"DRAG", "", "", "90,95", "class:x;x:50;y:55"});
        did.accept(new String[] {"CLICK", "", "", "", "class:x;x:7;y:8"});
        JsonObject part = Demo.draft(events, Set.of(), Map.of(), Map.of(), Set.of()).getAsJsonArray("parts").get(0).getAsJsonObject();
        String sheet = part.get("sheet").getAsString();
        check("no step is left to do by hand", !sheet.contains("by hand"));
        check("a lone tick box is a value", part.getAsJsonObject("values").getAsJsonObject("header").get("urgent").getAsString().equals("yes")
                && part.getAsJsonObject("values").getAsJsonObject("header").get("orderType").getAsString().equals("Mixed"));
        check("lines stay counted when the table scrolls", part.getAsJsonObject("values").getAsJsonArray("lines").size() == 3);
        check("a box on a line is set on that line, and positions are kept", sheet.contains("set \"Chosen\" on line 2 to \"yes\"")
                && sheet.contains("scroll down 3 at 200,150") && sheet.contains("right click at 30,40")
                && sheet.contains("drag from 50,55 to 90,95") && sheet.contains("click at 7,8"));
        JsonObject again = Sheet.read(sheet);
        check("the new steps read back as they were written", Sheet.write(again).contains("set \"Chosen\" on line 2 to \"yes\"")
                && again.toString().contains("\"op\":\"scroll\"") && again.toString().contains("\"gesture\":\"drag\""));
    }

    static void signedIn() {
        System.out.println("Who is signed in");
        check("the name is read from the page text", SignedIn.find("Logged In As\u00a0OPERATIONS\nLast Login 30-Dec", SignedIn.pattern()).equals("OPERATIONS"));
        check("a page without it gives none", SignedIn.find("Home", SignedIn.pattern()).isEmpty());
        HybridAgent.captured.put(SignedIn.NAME, "OPERATIONS");
        HybridAgent.captured.put("requestor", SignedIn.TOKEN);
        try {
            check("{logged_in_user} is filled in, also through another value",
                    HybridAgent.filled("{logged_in_user} {requestor}").equals("OPERATIONS OPERATIONS"));
        } catch (Exception e) {
            check("{logged_in_user} is filled in: " + e.getMessage(), false);
        }
        HybridAgent.captured.clear();
    }

    static void dates() {
        var day = java.time.LocalDate.of(2027, 1, 31);
        for (var e : Map.of("today", "31-JAN-2027", "Today + 7", "07-FEB-2027", "today-1", "30-JAN-2027", "tomorrow", "01-FEB-2027",
                "today+2w", "14-FEB-2027", "today+1m", "28-FEB-2027", "today+1y", "31-JAN-2028", "05-JAN-2027", "05-JAN-2027",
                "today's order", "today's order").entrySet())
            check(e.getKey() + " means " + e.getValue(), AgentGui.date(e.getKey(), day).equals(e.getValue()));
        JsonObject form = json("{'header':{'note':{},'due':{'type':'date'}},'line':{}}");
        JsonObject values = json("{'header':{'note':'today','due':'today'},'lines':[]}");
        AgentGui.dated(form, values);
        check("a lone word is a date only in a date field", values.getAsJsonObject("header").get("note").getAsString().equals("today")
                && !values.getAsJsonObject("header").get("due").getAsString().equals("today"));
    }

    static void sampleRequests() throws Exception {
        Map<String, JsonObject> forms = Map.of(
                "a", json("{'about':'make a thing','header':{},'line':{'item':{'title':'Item','required':'true'},"
                        + "'count':{'title':'Count','type':'number','required':'true'},'due':{'title':'Due','type':'date'},"
                        + "'go':{'title':'Go','type':'button'}}}"),
                "b", json("{'about':'use a thing','header':{'ref':{'title':'Reference','required':'true'}},'line':{}}"),
                "w", json("{'about':'both','header':{},'line':{},'parts':[{'skill':'skill:a'},{'skill':'skill:b','pass':[{'from':'1.number','to':'header.ref'}]}]}"));
        JsonArray samples = JsonParser.parseString("[{'form':'a','values':{'header':{},'lines':[{'item':'X1','due':'01-JAN-2020','go':'yes'}]}}]"
                .replace('\'', '"')).getAsJsonArray();
        JsonObject made = Example.build("a", forms, samples);
        JsonObject line = made.getAsJsonObject("values").getAsJsonArray("lines").get(0).getAsJsonObject();
        check("a sample request takes saved values, fills a number and moves an old date on", line.get("item").getAsString().equals("X1")
                && line.get("count").getAsString().equals("1") && line.get("due").getAsString().equals("today+1") && !line.has("go"));
        check("its sentence names the values", made.get("text").getAsString().equals("Make a thing with Item X1, Count 1, Due tomorrow."));
        check("a required value nobody has is named", Example.build("b", forms, samples).get("missing").toString().equals("[\"Reference\"]"));
        JsonObject flow = Example.build("w", forms, samples);
        check("a workflow leaves out what an earlier step hands on", flow.getAsJsonObject("values").getAsJsonArray("parts").size() == 2
                && flow.get("missing").getAsJsonArray().isEmpty());
        check("a wording that changes a value is refused", Example.worded("Make X1, 1 of it, tomorrow", made.getAsJsonObject("values")).length() > 0
                && Example.worded("Make X2, 1 of it, tomorrow", made.getAsJsonObject("values")).isEmpty());
    }

    static void flatReply() throws Exception {
        JsonObject form = json("{'header':{'note':{}},'line':{'item':{}}}");
        JsonObject out = AgentGui.clean(form, json("{'note':'n','item':'A1'}"));
        check("values given side by side are not dropped", out.getAsJsonObject("header").get("note").getAsString().equals("n")
                && out.getAsJsonArray("lines").get(0).getAsJsonObject().get("item").getAsString().equals("A1"));
    }

    static void webPages() throws Exception {
        check("what to do on a page is read in order", WebHandoff.actions("CM54321, CM13139 x2, -CM41020, Ship Date=05-JAN-2027, click Next")
                .equals(List.of(new WebHandoff.Action("tick", "CM54321", ""), new WebHandoff.Action("tick", "CM13139", "2"),
                        new WebHandoff.Action("untick", "CM41020", ""), new WebHandoff.Action("enter", "Ship Date", "05-JAN-2027"),
                        new WebHandoff.Action("press", "Next", ""))));
        // Indents as the Configurator page draws them: classes at 141, their rows at 172, rows of the model at 148.
        JsonArray tree = JsonParser.parseString(("[{'name':'OC1','description':'RAM Option Class','indent':141},{'name':'CM1','description':'RAM','indent':172},"
                + "{'name':'CM2','description':'Sound Card','indent':148},{'name':'CN1','description':'Printer','indent':141},"
                + "{'name':'OC2','description':'Printer Class','indent':165},{'name':'CM3','description':'Laser','indent':196},"
                + "{'name':'CM2','description':'Cord','indent':172}]").replace('\'', '"')).getAsJsonArray();
        check("a row of the model is not under the class above it", WebHandoff.under(tree, 0).equals(List.of(1)));
        check("a class inside a class stays inside", WebHandoff.under(tree, 3).equals(List.of(4, 5, 6)));
        check("a mistyped code is offered the one meant first", WebHandoff.near(JsonParser.parseString(
                "[{\"name\":\"CM38060\",\"description\":\"CPU\"},{\"name\":\"SB86662\",\"description\":\"Desktop Case\"}]")
                .getAsJsonArray(), "SBB6662").getFirst().equals("SB86662 (Desktop Case)"));
        check("a name listed twice is told apart by its parent", WebHandoff.matching(tree, "CN1 > CM2").equals(List.of(6)));
        check("the skill's click follows the value, once", WebHandoff.plan("CM1", "click Finish").size() == 2
                && WebHandoff.plan("CM1, click Finish", "click Finish").size() == 2
                && WebHandoff.plan("CM1", "").size() == 1);
        check("a file to send is read from the text", WebHandoff.actions("upload /tmp/a.txt, click Submit").equals(
                List.of(new WebHandoff.Action("upload", "", "/tmp/a.txt"), new WebHandoff.Action("press", "Submit", ""))));
        JsonObject up = Procedures.action("upload \"/tmp/a.txt\"", false);
        check("an upload step is understood, guarded and written back", up != null && up.get("op").getAsString().equals("upload")
                && Stuck.guarded(up) && Sheet.line(up, false).equals("upload \"/tmp/a.txt\""));
        String whole = "upload \"/tmp/a.txt\" from \"Open Document...\" and click \"Send\" and answer \"Yes\"";
        check("an address without its scheme is opened with one",
                WebHandoff.addresses("ebs.example.com/OA_HTML/RF.jsp?a=1", "ebs.example.com").equals(List.of("https://ebs.example.com/OA_HTML/RF.jsp?a=1")));
        check("a sign-in address gives the page it was asked for first, and only one on the same host",
                WebHandoff.addresses("ebs.example.com/login?requestUrl=https%3A%2F%2Febs.example.com%2Fup&x=https%3A%2F%2Fother.test%2F", "ebs.example.com")
                        .get(0).equals("https://ebs.example.com/up"));
        check("only an upload step with an answer expects a Forms question",
                !WebHandoff.answers(up) && !WebHandoff.answers(null) && WebHandoff.answers(Procedures.action(whole, false)));
        check("an upload step keeps the Forms button and the page's", Sheet.line(Procedures.action(whole, false), false).equals(whole));
        check("defaults does nothing on the page", WebHandoff.actions("defaults").isEmpty());
        check("the note while Forms works is not an error", WebHandoff.processing("Configurator Processing. Please wait..."));
        JsonObject planned = AgentGui.plan(json("{'form':'sales-orders-vision-operations','mode':'save','values':{'header':{'customer':'x'},"
                + "'lines':[{'orderedItem':'A','configuration':'C1'},{'orderedItem':'B'},{'orderedItem':'C','configuration':'defaults'}]}}"));
        List<JsonObject> steps = planned.getAsJsonArray("steps").asList().stream().map(JsonElement::getAsJsonObject).toList();
        List<String> ops = steps.stream().map(s -> s.get("op").getAsString()).toList();
        check("lines are done from the bottom up", steps.stream().filter(s -> s.get("op").getAsString().equals("webpage"))
                .map(HybridAgent::line).toList().equals(List.of(3, 1)));
        check("after every line is entered and before the save",
                ops.indexOf("webpage") > ops.lastIndexOf("set") && ops.lastIndexOf("webpage") < ops.indexOf("save"));
        check("the value is not typed into Forms", steps.stream().noneMatch(s -> s.get("op").getAsString().equals("set")
                && s.get("field").getAsString().equals("Configurator")));
        JsonObject one = AgentGui.plan(json("{'form':'configure-order-line','mode':'save','values':{'header':{'lineNumber':'3.1','configuration':'C1'}}}"));
        List<JsonObject> open = one.getAsJsonArray("steps").asList().stream().map(JsonElement::getAsJsonObject).toList();
        check("an open record's line opens and types nothing", open.stream().map(s -> s.get("op").getAsString()).toList()
                .equals(List.of("responsibility", "webpage")));
        check("its line is found by the Line column", open.get(1).get("rowBy").getAsString().equals("Line")
                && open.get(1).get("field").getAsString().equals("Ordered Item"));
        JsonObject skill = AgentGui.dictionary("configure-order-line");
        check("a page field survives the skill sheet", Sheet.read(Sheet.write(skill)).getAsJsonObject("header")
                .getAsJsonObject("configuration").equals(skill.getAsJsonObject("header").getAsJsonObject("configuration")));
        check("a written task names its skill, or none", Store.named("Skill: requisitions\nDo it").equals("requisitions")
                && Store.named("Add your skill: in the box").isEmpty());
        check("a web page step is never tried again", Stuck.guarded(json("{'op':'webpage'}")));
        String order = "{'form':'sales-orders-vision-operations','mode':'save','values':{'header':{'customer':'x','book':'yes'},"
                + "'lines':[{'orderedItem':'A','configuration':'C1'}],'expect':[{'field':'Status','value':'Booked','tab':'Order Information > Main'}]}}";
        List<String> booked = AgentGui.plan(json(order)).getAsJsonArray("steps").asList().stream()
                .map(e -> e.getAsJsonObject().get("op").getAsString()).toList();
        check("booking follows the save and its number, and Status is checked after it", booked.indexOf("button") > booked.indexOf("read")
                && booked.indexOf("read") > booked.indexOf("save") && booked.lastIndexOf("expect") > booked.indexOf("button"));
        check("an order is not booked unless asked", AgentGui.plan(json(order.replace("'book':'yes'", "'book':''")))
                .getAsJsonArray("steps").asList().stream().noneMatch(e -> e.getAsJsonObject().get("op").getAsString().equals("button")));
        JsonObject sales = AgentGui.dictionary("sales-orders-vision-operations");
        check("a button field survives the skill sheet", Sheet.read(Sheet.write(sales)).getAsJsonObject("header")
                .getAsJsonObject("book").equals(sales.getAsJsonObject("header").getAsJsonObject("book")));
        check("a button press is never tried again", Stuck.guarded(json("{'op':'button'}")));
    }

    static void forms() {
        check("a tab page prefix is not part of a field's name", HybridAgent.norm("Main tab page Main tab page Qty").equals("qty"));
        check("nor with a list of values", HybridAgent.norm("Pricing tab page Ordered ItemList of Values").equals("ordered item"));
        java.util.function.BiFunction<Integer, Integer, com.centroid.testautomation.core.forms.FormsSnapshot.Element> location =
                (x, y) -> new com.centroid.testautomation.core.forms.FormsSnapshot.Element("FIELD", "W", "Location", "", x, y, 90, 20, true, false, "", "");
        check("two columns of one heading are not two rows",
                HybridAgent.column(List.of(location.apply(700, 300), location.apply(950, 300), location.apply(700, 330), location.apply(950, 330)))
                        .equals(List.of(location.apply(700, 300), location.apply(700, 330))));
        check("one field each on two lines stay two rows",
                HybridAgent.column(List.of(location.apply(200, 500), location.apply(700, 300))).size() == 2);
        check("Related Items Exists is information", HybridAgent.INFORMATION.contains("APP-ONT-251402"));
        check("a refused value still stops the run", !HybridAgent.INFORMATION.contains("FRM-40212"));
        check("every open form is closed before switching, never the Navigator",
                HybridAgent.openForms(titled("Forms main frame", "A form", "Navigator - X", "Another form"))
                        .equals(List.of("A form", "Another form")));
        check("nothing is closed on the bare Navigator", HybridAgent.openForms(titled("Forms main frame", "Navigator - X")).isEmpty());
    }

    static void signOut() {
        FormsSnapshot asking = FormsSnapshot.parse(List.of("LABEL\tForms main frame\tExit Oracle Applications?\t\t0\t0\t1\t1\ttrue\tfalse\t"));
        check("the exit question is recognised", HybridAgent.asksToExit(asking, "Exit Oracle Applications?"));
        check("the Navigator alone asks nothing", !HybridAgent.asksToExit(titled("Forms main frame", "Navigator - X"), "Exit Oracle Applications?"));
        check("signing out only when asked for", !AgentGui.leaves(json("{}"), "save"));
        check("signing out after a save", AgentGui.leaves(json("{'exit':true}"), "save"));
        check("never after fill, do not save", !AgentGui.leaves(json("{'exit':true}"), "fill"));
    }

    static FormsSnapshot titled(String... titles) {
        return FormsSnapshot.parse(Arrays.stream(titles).map(t -> "WINDOW\t" + t + "\t" + t + "\t\t0\t0\t1\t1\ttrue\tfalse\t").toList());
    }

    static void review() {
        JsonObject failedStep = json("{'op':'set','field':'Quantity','line':1,'value':'2'}");
        List<JsonObject> entered = List.of(json("{'op':'set','field':'Item','line':1,'value':'AS54888'}"));
        for (String no : new String[] {"{'op':'save'}", "{'op':'approve'}", "{'op':'key','key':'Ctrl+S'}", "{'op':'key','key':'Enter'}",
                "{'op':'menu','path':'File>Save'}", "{'op':'click','target':'Save'}", "{'op':'click','target':'Approve...'}",
                "{'op':'click','target':'Yes'}", "{'op':'click','target':'OK','commit':'true'}", "{'op':'selectall','window':'x'}",
                "{'op':'set','field':'Quantity','line':1,'value':'20'}", "{'op':'set','field':'Price','line':1,'value':'2'}",
                "{'op':'set','field':'Quantity','line':2,'value':'2'}", "{'op':'open','name':'Suppliers'}"})
            check("the reviewer may not " + no, Review.refusal(List.of(json(no)), failedStep, entered) != null);
        for (String yes : new String[] {"{'op':'click','target':'Lines'}", "{'op':'click','target':'OK'}", "{'op':'key','key':'Shift+Tab'}",
                "{'op':'menu','path':'View > Show Navigator'}", "{'op':'set','field':'Quantity','line':1,'value':'2'}",
                "{'op':'set','field':'Item','line':1,'value':'AS54888'}"})
            check("the reviewer may " + yes, Review.refusal(List.of(json(yes)), failedStep, entered) == null);
        List<JsonObject> steps = Review.steps(List.of(json("{'op':'click','target':'Lines'}")), failedStep, entered);
        check("the failed step follows a way back to it", steps.size() == 2 && steps.get(1).equals(failedStep));
        steps = Review.steps(List.of(json("{'op':'set','field':'quantity','line':1,'value':'2'}")), failedStep, entered);
        check("a repeated step is the program's own copy, once", steps.size() == 1 && steps.get(0).equals(failedStep));
    }

    static void fixes() {
        Fixes.forget();
        JsonObject failedStep = json("{'op':'set','field':'Quantity','line':1,'value':'2'}");
        Fixes.tried(failedStep, List.of(json("{'op':'click','target':'Lines'}"), failedStep));
        check("nothing is kept before it works", Fixes.worked.isEmpty());
        Fixes.succeeded(failedStep);
        check("a correction that worked is kept", Fixes.worked.size() == 1);
        String entry = Fixes.entry(Fixes.worked.get(0));
        String notes = Fixes.add("# Skill: x\n\n## Window\n- note\n", entry);
        check("adding it twice changes nothing", Fixes.add(notes, entry).equals(notes));
        Fixes.forget();
        List<JsonObject> found = Fixes.forStep(notes, failedStep);
        check("it is found again", found.size() == 1 && found.get(0).get("target").getAsString().equals("Lines"));
        check("it is used once for a step", Fixes.forStep(notes, failedStep).isEmpty());
        check("another field has no fix", Fixes.forStep(notes, json("{'op':'set','field':'Item','value':'1'}")).isEmpty());
        Fixes.forget();
        check("a hand-written save is ignored", Fixes.forStep("## Learned fixes\n### x\nWhen: set \"Quantity\" fails\n- click \"Save\"\n- press Ctrl+S\n- save\n",
                failedStep).isEmpty());
    }

    static void namespaces() throws Exception {
        Map<String, JsonObject> files = AgentGui.files();
        Map<String, Boolean> kinds = AgentGui.kinds();
        for (var e : files.entrySet()) {
            JsonObject written = Ids.write(e.getValue(), e.getKey(), kinds);
            JsonObject onDisk = JsonParser.parseString(Files.readString(Store.definition(e.getKey()))).getAsJsonObject();
            check(e.getKey() + " is written as its file has it", written.equals(onDisk));
            check(e.getKey() + " reads without a problem", !e.getValue().has("problem"));
        }
        for (var e : AgentGui.dictionaries().entrySet()) check(e.getKey() + " links without a problem", !e.getValue().has("problem"));
        JsonObject wrong = Ids.read(json("{'@id':'workflow:w','parts':[{'ref':'workflow:requisitions'}]}"), "w", true,
                Map.of("w", true, "requisitions", false));
        check("a skill named as a workflow is reported", wrong.has("problem"));
        check("a definition with the wrong @id is reported", Ids.read(json("{'@id':'skill:w','parts':[]}"), "w", true,
                Map.of("w", true)).has("problem"));
    }

    static void titles() {
        String fresh = "Orders (Operations) - [New]", saved = "Orders (Operations) - 7, Some Customer";
        Set<String> known = new HashSet<>(Set.of(fresh));
        HybridAgent.follow(Set.of(saved), known, List.of());
        check("text added after the name is the same window", known.contains(saved));
        HybridAgent.follow(Set.of("Query: Orders (Operations)"), known, List.of());
        check("and text added before it", known.contains("Query: Orders (Operations)"));
        HybridAgent.follow(Set.of(saved, "Orders (Operations) - Warning"), known, List.of());
        check("a second window while the first is open is new", !known.contains("Orders (Operations) - Warning"));
        HybridAgent.follow(Set.of("Box"), known, List.of());
        check("a window with another name is new", !known.contains("Box"));
        String notes = HybridAgent.listing("# Orders\n", "Box");
        HybridAgent.follow(Set.of("Box - 2"), known, HybridAgent.listed(notes));
        check("unless the skill lists it", known.contains("Box - 2"));
        HybridAgent.sameObjects(List.of("WIN\t41\tSomething else"), Set.of("41"), known);
        check("a window with a known id is the same under any title", known.contains("Something else"));
        HybridAgent.sameObjects(List.of("WIN\t42\tAnother box"), Set.of("41"), known);
        check("another id proves nothing", !known.contains("Another box"));
        check("a window is listed once", HybridAgent.listing(notes, "Box").equals(notes));
    }

    /** A snapshot of windows only, each given as title@x. */
    static FormsSnapshot windows(String... at) {
        return FormsSnapshot.parse(Arrays.stream(at).map(w -> w.split("@"))
                .map(p -> String.join("\t", "WINDOW", p[0], p[0], "", p[1], "0", "400", "300", "true", "false", "x")).toList());
    }

    static void names() {
        List<String> real = List.of("Order Management Super User, Vision Operations (USA)",
                "Order Management Super User, Vision Services (USA)", "Purchasing, Vision Operations (USA)",
                "Inventory, Org M1", "Inventory, Org M2");
        for (String typed : new String[] {"Order Managment Super User, Vision Operations (USA)",
                "order management super user vision operations usa", "Order Management Supre User, Vision Opertions (USA)"})
            check(typed + " is corrected", Names.match(typed, real).equals(Optional.of(real.get(0))));
        for (String typed : new String[] {"Order Management Super User", "Inventory, Org M3", "Payables, Vision Operations (USA)"})
            check(typed + " is not guessed", Names.match(typed, real).isEmpty());
        List<String> rows = List.of("Assets, Vision Operations (USA) Security Group:Standard",
                "Application Developer Security Group:Standard", "Alert Manager, Vision Enterprises Security Group:Standard");
        check("the second column is recognized", Names.column(rows).equals("Security Group"));
        check("the second column is cut from a row", Names.firstColumn(List.of("Purchasing, Vision Operations (USA) Security Group:Standard"),
                Names.column(rows)).equals(List.of("Purchasing, Vision Operations (USA)")));
        check("rows of one column are left alone", Names.column(List.of("Sales Orders", "Customers:  Standard")).isEmpty()
                && Names.firstColumn(List.of("Sales Orders"), "").equals(List.of("Sales Orders")));
        check("two equally near names are not guessed", Names.match("Sales Ordes", List.of("Sales Order", "Sales Orders")).isEmpty());
        JsonObject skill = json("{'responsibility':'Purchasing, Vision Operatons (USA)','function':'Requisitons > Requisitions','window':'Requisitions'}");
        check("the skill's responsibility is corrected", Names.update(skill, new Names.Correction("responsibility",
                "Purchasing, Vision Operatons (USA)", "Purchasing, Vision Operations (USA)")).size() == 1
                && skill.get("responsibility").getAsString().equals("Purchasing, Vision Operations (USA)"));
        check("one level of a path is corrected", Names.update(skill, new Names.Correction("menu entry", "Requisitons", "Requisitions")).size() == 1
                && skill.get("function").getAsString().equals("Requisitions > Requisitions"));
        JsonObject arrow = json("{'menu':'Orders, Returns->Sales Orders'}");
        check("-> separates levels as > does", Names.update(arrow, new Names.Correction("menu entry", "Orders, Returns", "Orders, Returns")).size() == 1
                && arrow.get("menu").getAsString().equals("Orders, Returns > Sales Orders"));
        check("a name the skill lacks changes nothing", Names.update(skill, new Names.Correction("function", "Suppliers", "Supplier")).isEmpty());
        check("notes change only whole names", Names.renamed("Open Order, not Orders.", new Names.Correction("function", "Order", "Sales Order"))
                .equals("Open Sales Order, not Orders."));
        check("the likeliest is offered first", Names.closest("Order Management", real, 2).get(0).startsWith("Order Management"));
    }

    /** A verified plan keeps what a run needed beyond its steps, and is matched by what a request gives. */
    static void report() {
        try {
            Path folder = Files.createDirectories(Files.createTempDirectory("report").resolve("hybrid-20260101-101500"));
            Files.writeString(folder.resolve("run.log"), String.join("\n", "Task: orders | fill and save",
                    Report.runBy("tester", "", "host.example", "ops"), "Request: one <b> order",
                    "SHOT hybrid-20260101-101500/s001.png  Item = A", "[AGENT] 1. set Item = \"A\"   ok, 1.0 s",
                    "[AGENT] 2. click Save   FAILED, 2.0 s", "RUN FAILED: no button", "Who did each step:",
                    "[AGENT] 3. listed again   ok, 1.0 s", "SHOT hybrid-20260101-101500/s002.png  at the end"));
            Files.write(folder.resolve("s001.png"), new byte[] {1, 2, 3});
            Files.write(folder.resolve("s002.png"), new byte[] {4, 5, 6});
            String page = Report.html(List.of(folder));
            check("the report says who ran it, when and against what", page.contains("<td>tester</td>")
                    && page.contains("2026-01-01 10:15:00") && page.contains("host.example") && page.contains("not recorded"));
            check("the report shows each step once, passed or failed, with its picture", page.contains("data:image/png;base64,AQID")
                    && page.contains("data:image/png;base64,BAUG") && page.contains("class=\"fail\">FAILED") && !page.contains("<td>listed again"));
            check("the report of a failed run says so and does not let the log write markup",
                    page.contains("not completed") && page.contains("one &lt;b&gt; order") && !page.contains("one <b>"));
            for (String name : new String[] {"run.log", "s001.png", "s002.png"}) Files.delete(folder.resolve(name));
            Files.delete(folder);
            Files.delete(folder.getParent());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static void verified() {
        JsonObject open = json("{'op':'open','name':'Orders'}"), item = json("{'op':'set','field':'Item','line':'1','value':'A'}");
        JsonObject tab = json("{'op':'click','target':'Lines'}");
        JsonObject beyond = Verified.beyond(List.of(open, item), List.of(open, tab, item));
        JsonArray steps = new JsonArray();
        steps.add(open);
        steps.add(json("{'op':'set','field':'Item','line':'1','value':'B'}"));
        check("navigation a run needed goes before the same step, whatever its value",
                beyond.getAsJsonArray("cannot").isEmpty() && Verified.insert(steps, beyond.getAsJsonArray("corrections")) == 1
                        && steps.get(1).getAsJsonObject().get("target").getAsString().equals("Lines"));
        check("a kept step that is needed again is kept again", Verified.beyond(List.of(open, item),
                List.of(open, steps.get(1).getAsJsonObject(), item)).getAsJsonArray("corrections").size() == 1);
        check("another value set by a correction is said not to repeat", !Verified.beyond(List.of(open),
                List.of(open, json("{'op':'set','field':'Site','value':'x'}"))).getAsJsonArray("cannot").isEmpty());
        check("a step left out is said", !Verified.beyond(List.of(open, item), List.of(item)).getAsJsonArray("cannot").isEmpty());
        JsonArray samples = JsonParser.parseString("[{'name':'n','form':'skill:x','values':{'header':{'d':'1'},'lines':[{'item':'A'}]},"
                .concat("'verified':{'skill':'f','mode':'save','at':'now'}}]").replace('\'', '"')).getAsJsonArray();
        JsonObject same = json("{'header':{'d':'1'},'lines':[{'item':'A'}]}"), other = json("{'header':{'d':'2'},'lines':[{'item':'B'}]}");
        check("the same values are the same plan", Verified.match(samples, "x", same, "f").kind().equals("same"));
        check("other values are the same use case", Verified.match(samples, "x", other, "f").kind().equals("values"));
        check("another value given is only similar", Verified.match(samples, "x", json("{'header':{},'lines':[{'item':'A'}]}"), "f")
                .kind().equals("similar"));
        samples.get(0).getAsJsonObject().getAsJsonObject("verified").add("fresh", JsonParser.parseString("[\"header.d\"]"));
        check("a value made new for the run is still the same plan", Verified.match(samples, "x",
                json("{'header':{'d':'1 #260101-010101'},'lines':[{'item':'A'}]}"), "f").kind().equals("same"));
        check("a changed skill needs checking again", Verified.match(samples, "x", same, "g").stale());
        check("another skill has no match", Verified.match(samples, "y", same, "f") == null);
        java.time.LocalDate ran = java.time.LocalDate.of(2026, 12, 30);
        check("a date asked for by the day stays relative", Verified.relative("31-DEC-2026", "needed tomorrow", ran).equals("today+1"));
        check("an old date for \"tomorrow\" is not taken for today", Verified.relative("30-DEC-2026", "needed tomorrow", ran).equals("30-DEC-2026"));
        check("a written date stays", Verified.relative("31-DEC-2026", "needed 31 December", ran).equals("31-DEC-2026"));
        check("a new value replaces the earlier run time", Verified.renewed(Verified.renewed("PO 1", java.time.LocalDateTime.of(2026, 1, 1, 1, 1)),
                java.time.LocalDateTime.of(2026, 1, 2, 1, 1)).equals("PO 1 #260102-010100"));
        JsonObject old = json("{'name':'n','text':'t','values':{'a':'1'},'verified':{'mode':'save'}}");
        JsonObject kept = json("{'name':'n','text':'t','values':{'a':'1'}}"), changed = json("{'name':'n','text':'t','values':{'a':'2'}}");
        Verified.carry(old, kept);
        Verified.carry(old, changed);
        check("saving the same values keeps it verified", kept.has("verified"));
        check("saving other values keeps the verified one as earlier", !changed.has("verified") && changed.getAsJsonArray("earlier").size() == 1);
        check("a failed run cannot be verified", !AgentGui.finished(List.of("All steps done.", "RUN FAILED: x"))
                && AgentGui.finished(List.of("Stopping before save (--no-save). Check the form.")));
    }

    /** A saved plan with a data file: columns matched by name, rows grouped, one line per row, the rest kept. */
    static void dataFiles() throws Exception {
        var data = com.centroid.testautomation.core.data.DataSheet.read("a.csv",
                "PO Group,Description,Part,Qty\nA,First,X1,2\nB,Second,X2,3\nA,First,X3,4\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (String id : List.of("requisitions", "requisition-to-autocreate-po")) {
            boolean flow = id.startsWith("requisition-to");
            String line = "{'header':{'description':'old'},'lines':[{'item':'I','quantity':'1','supplier':'S'}]}";
            JsonObject base = AgentGui.clean(AgentGui.dictionary(id),
                    json(flow ? "{'parts':[" + line + ",{'header':{},'lines':[{}]}]}" : line));
            var targets = Batch.targets(id, base);
            String at = flow ? "1." : "";
            var mapping = Batch.suggest(data.columns(), targets);
            check(id + ": columns are matched by name and by other words",
                    mapping.equals(Map.of("Description", at + "header.description", "Part", at + "line.item", "Qty", at + "line.quantity")));
            check(id + ": a value handed from an earlier step is not offered",
                    targets.stream().noneMatch(t -> t.id().equals("2.header.requisition")));
            var groups = Batch.group(data, Batch.suggestGroup(data.columns()));
            check(id + ": rows of a group make one document", groups.equals(Map.of("A", List.of(0, 2), "B", List.of(1))));
            JsonObject made = Batch.values(base, targets, mapping, data, groups.get("A"));
            JsonObject own = flow ? made.getAsJsonArray("parts").get(0).getAsJsonObject() : made;
            var lines = own.getAsJsonArray("lines");
            check(id + ": each row is a line, and unmapped fields keep the saved value", lines.size() == 2
                    && lines.get(1).getAsJsonObject().get("item").getAsString().equals("X3")
                    && lines.get(1).getAsJsonObject().get("supplier").getAsString().equals("S")
                    && own.getAsJsonObject("header").get("description").getAsString().equals("First"));
            boolean refused = false;
            try {
                Batch.values(base, targets, mapping, data, Batch.group(data, Batch.WHOLE).get("All rows"));
            } catch (IllegalArgumentException e) {
                refused = true;
            }
            check(id + ": a header value that differs within a document is refused", refused);
        }
        check("each row can be its own document", Batch.group(data, Batch.EACH).size() == 3);
        var where = com.centroid.testautomation.core.data.DataSheet.read("b.csv",
                "Responsibility,Menu Path,Item,Quantity\nOther Resp,Folder > Requisitions,X1,1\n,,X2,1\n"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        JsonObject base = AgentGui.clean(AgentGui.dictionary("requisitions"), json("{'lines':[{'item':'I','quantity':'1'}]}"));
        var targets = Batch.targets("requisitions", base);
        var mapping = Batch.suggest(where.columns(), targets);
        for (int row : new int[] {0, 1}) {
            JsonObject request = json("{'form':'requisitions','mode':'fill'}");
            JsonObject values = Batch.values(base, targets, mapping, where, List.of(row));
            if (values.has("chosen")) request.add("chosen", values.remove("chosen"));
            request.add("values", values);
            String steps = AgentGui.plan(request).getAsJsonArray("steps").toString();
            check(row == 0 ? "a file's responsibility and menu path come before the skill's" : "a blank cell keeps the skill's",
                    row == 0 ? steps.contains("Other Resp") && steps.contains("Folder > Requisitions")
                            : steps.contains("Purchasing, Vision Operations (USA)") && !steps.contains("Other Resp"));
        }
    }

    static void expected() {
        JsonArray fields = JsonParser.parseString("[{'field':'Status','tab':'Order Information > Main','of':'header'},"
                .concat("{'field':'Status','tab':'Line Items > Main','of':'line'}]").replace('\'', '"')).getAsJsonArray();
        for (var given : Map.of("header", "Order Information > Main", "line", "Line Items > Main", "", "").entrySet()) {
            JsonObject read = json("{'lines':[{}],'expect':[{'field':'status','value':'Entered','where':'" + given.getKey() + "'}]}");
            JsonObject check = AgentGui.located(fields, read).get(0).getAsJsonObject();
            JsonArray problems = new JsonArray();
            JsonObject step = AgentGui.checkStep(check, fields, "", 1, problems);
            check("a check of the " + given.getKey() + " status reads its tab, or asks",
                    given.getKey().isEmpty() ? step == null && problems.size() == 1
                            : step != null && step.get("tab").getAsString().equals(given.getValue()) && step.has("line") == given.getKey().equals("line"));
        }
        check("a line check needs a line that exists", AgentGui.checkStep(
                json("{'field':'Status','value':'x','tab':'Line Items > Main','line':'3'}"), fields, "", 2, new JsonArray()) == null);
    }

    static com.centroid.testautomation.core.forms.FormsSnapshot.Element row(String label) {
        return new com.centroid.testautomation.core.forms.FormsSnapshot.Element("ROW", "List", label, "", 0, 0, 1, 1, true, false, "", "");
    }

    static void rows() {
        var list = java.util.List.of(row("Category:Adjustment Reversal Description:Adjustment Reversal"),
                row("Category:Adjustment Description:Adjusting Journal Entry"));
        check("a list row is found by its first column", HybridAgent.named(list, "adjustment") == list.get(1));
        check("and by its whole text", HybridAgent.named(list, list.get(0).label()) == list.get(0));
        check("part of a first column is not a row", HybridAgent.named(list, "Adjust") == null);
        check("a longer name is not taken for a shorter one",
                HybridAgent.named(java.util.List.of(list.get(0), row("Category:Other Description:Other")), "Adjustment") == null);
        check("a list of one column", HybridAgent.named(java.util.List.of(row("Name:Vision Operations")), "Vision Operations") != null);
    }

    static void ticks() {
        var s = FormsSnapshot.parse(List.of("CHECK\tFind Items\tShow Quantity alt Q\tfalse\t1\t2\t10\t10\ttrue\tfalse\t",
                "FIELD\tFind Items\tQuantity\t\t1\t30\t10\t10\ttrue\tfalse\t"));
        var box = s.elements().get(0);
        var qty = s.elements().get(1);
        check("a tick box is found by its name", HybridAgent.field(s, "Show Quantity", 0) == box);
        check("a field's name does not take a tick box", HybridAgent.field(s, "Quantity", 0) == qty);
        check("a tick box takes yes or no", HybridAgent.ticked("Yes") && !HybridAgent.ticked("unchecked") && HybridAgent.ticked("Sales") == null);
        check("and is read as such", HybridAgent.holdsTick(box, "no") && !HybridAgent.holdsTick(box, "yes"));
    }

    static void sheets() throws Exception {
        for (var e : AgentGui.files().entrySet()) if (e.getValue().has("parts")) {
            String sheet = Sheet.write(e.getValue());
            check("the sheet names " + e.getKey() + "'s steps with their namespace", sheet.contains("run skill:"));
            check("the sheet of " + e.getKey() + " reads back",
                    Sheet.read(sheet).getAsJsonArray("parts").equals(e.getValue().getAsJsonArray("parts")));
        }
    }
}
