import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/**
 * How well a local model does this program's two jobs, to compare models and prompt changes. Nothing is run in EBS.
 * Requests come from samples.json and eval/cases.json; reviewer cases from eval/cases.json. Run from the project root
 * after "mvn compile", with Ollama running:
 * java -cp "target/classes:src/test/resources:target/lib/*" tools/vision-agent/Eval.java [--model name]
 */
public class Eval {
    public static void main(String[] args) throws Exception {
        for (int i = 0; i + 1 < args.length; i++) if (args[i].equals("--model")) VisionAgent.model = args[i + 1];
        JsonObject cases = JsonParser.parseString(Files.readString(Store.HOME.resolve("eval/cases.json"))).getAsJsonObject();
        List<JsonObject> requests = new ArrayList<>();
        JsonParser.parseString(Files.readString(Store.HOME.resolve("samples.json"))).getAsJsonArray().forEach(s -> requests.add(s.getAsJsonObject()));
        cases.getAsJsonArray("requests").forEach(s -> requests.add(s.getAsJsonObject()));
        System.out.println("Model " + VisionAgent.model);

        int passed = 0, total = 0;
        long began = System.currentTimeMillis();
        for (JsonObject c : requests) {
            total++;
            String name = VisionAgent.str(c, "name"), form = Ids.local(VisionAgent.str(c, "form"));
            try {
                JsonObject got = AgentGui.understand(VisionAgent.str(c, "text"));
                List<String> wrong = new ArrayList<>();
                String chosen = got.has("noSkill") ? "none" : VisionAgent.str(got, "form");
                if (!chosen.equals(form)) wrong.add("task " + chosen + " instead of " + form);
                else if (c.has("values")) compare("", c.get("values"), got, wrong);
                if (wrong.isEmpty()) passed++;
                System.out.println((wrong.isEmpty() ? "ok     " : "WRONG  ") + name + (wrong.isEmpty() ? "" : ": " + String.join("; ", wrong)));
            } catch (Exception e) {
                System.out.println("ERROR  " + name + ": " + e.getMessage());
            }
        }
        for (JsonElement e : cases.getAsJsonArray("reviews")) {
            total++;
            JsonObject c = e.getAsJsonObject(), failed = c.getAsJsonObject("failed");
            String name = VisionAgent.str(c, "name");
            try {
                Review.forget();
                Review.Answer a = Review.ask(VisionAgent.str(c, "goal"), failed, VisionAgent.str(c, "problem"), "[]",
                        VisionAgent.str(c, "view"), "", List.of(), null);
                String gave = a.refused() != null ? a.refused() : a.steps().toString();
                boolean ok = a.refused() == null && (c.has("click") ? a.steps().stream().anyMatch(s ->
                        VisionAgent.str(s, "op").equals("click") && VisionAgent.str(s, "target").equalsIgnoreCase(VisionAgent.str(c, "click")))
                        : !a.ask().isEmpty());
                if (ok) passed++;
                System.out.println((ok ? "ok     " : "WRONG  ") + name + (ok ? "" : ": " + gave + " " + a.ask()));
            } catch (Exception x) {
                System.out.println("ERROR  " + name + ": " + x.getMessage());
            }
        }
        System.out.println(passed + " of " + total + " right in %.0f s".formatted((System.currentTimeMillis() - began) / 1000.0));
        System.exit(0);
    }

    /** Every expected value must be read, and none that is expected empty may be made up. */
    static void compare(String at, JsonElement expected, JsonElement got, List<String> wrong) {
        if (expected.isJsonObject()) {
            JsonObject g = got != null && got.isJsonObject() ? got.getAsJsonObject() : new JsonObject();
            expected.getAsJsonObject().asMap().forEach((k, v) -> compare(at.isEmpty() ? k : at + "." + k, v, g.get(k), wrong));
        } else if (expected.isJsonArray()) {
            JsonArray g = got != null && got.isJsonArray() ? got.getAsJsonArray() : new JsonArray();
            for (int i = 0; i < expected.getAsJsonArray().size(); i++)
                compare(at + "[" + i + "]", expected.getAsJsonArray().get(i), i < g.size() ? g.get(i) : null, wrong);
        } else {
            String want = expected.getAsString(), has = got != null && got.isJsonPrimitive() ? got.getAsString() : "";
            if (!want.equalsIgnoreCase(has)) wrong.add(at + " is \"" + has + "\", expected \"" + want + "\"");
        }
    }
}
