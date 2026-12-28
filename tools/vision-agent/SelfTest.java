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
        review();
        fixes();
        namespaces();
        sheets();
        System.out.println(failed == 0 ? "All " + checks + " checks passed." : failed + " of " + checks + " checks failed.");
        System.exit(failed == 0 ? 0 : 1);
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

    static void sheets() throws Exception {
        for (var e : AgentGui.files().entrySet()) if (e.getValue().has("parts")) {
            String sheet = Sheet.write(e.getValue());
            check("the sheet names " + e.getKey() + "'s steps with their namespace", sheet.contains("run skill:"));
            check("the sheet of " + e.getKey() + " reads back",
                    Sheet.read(sheet).getAsJsonArray("parts").equals(e.getValue().getAsJsonArray("parts")));
        }
    }
}
