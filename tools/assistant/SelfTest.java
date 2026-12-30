import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/**
 * Checks the rules that must not depend on a model, without Forms or Ollama. Run from the project root after
 * "mvn compile": java -cp "target/classes:src/test/resources:target/lib/*" tools/vision-agent/SelfTest.java
 */
public class SelfTest {
    static int checks, failed;

    static void check(String what, boolean ok) {
        checks++;
        if (ok) return;
        failed++;
        System.out.println("FAILED: " + what);
    }

    static JsonObject json(String text) {
        return JsonParser.parseString(text.replace('\'', '"')).getAsJsonObject();
    }

    public static void main(String[] args) throws Exception {
        var menu = List.of("Window", "Window > Cascade", "Window > 1 Navigator - A", "Window > 2 Orders (B) - [New]");
        check("an open window is found by its numbered entry in the Window menu",
                "Window > 2 Orders (B) - [New]".equals(HybridAgent.windowEntry(menu, "Orders (B) - [New]")));
        check("a window the menu does not list is not chosen", HybridAgent.windowEntry(menu, "Orders") == null);
        review();
        fixes();
        namespaces();
        sheets();
        expected();
        names();
        titles();
        forms();
        dates();
        flatReply();
        webPages();
        signOut();
        demo();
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
        check("parts can be joined", Demo.draft(e, Set.of(), Map.of(), saved, Set.of(2)).getAsJsonArray("parts").size() == 1);
        check("the draft is a sheet that reads back", Sheet.read(one.get("sheet").getAsString()).getAsJsonObject("header").has("customer"));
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

    static void sheets() throws Exception {
        for (var e : AgentGui.files().entrySet()) if (e.getValue().has("parts")) {
            String sheet = Sheet.write(e.getValue());
            check("the sheet names " + e.getKey() + "'s steps with their namespace", sheet.contains("run skill:"));
            check("the sheet of " + e.getKey() + " reads back",
                    Sheet.read(sheet).getAsJsonArray("parts").equals(e.getValue().getAsJsonArray("parts")));
        }
    }
}
