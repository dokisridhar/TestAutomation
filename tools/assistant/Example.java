import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A sample request made from a skill or workflow: its values and a sentence asking for them.
 * The values come from the skill's fields and the saved samples, never from the model, which only words the sentence.
 */
final class Example {

    /** {values, text, missing: titles nothing is known for}. */
    static JsonObject build(String id, Map<String, JsonObject> forms, JsonArray samples) {
        JsonObject form = forms.get(id);
        if (form == null) throw new IllegalArgumentException("There is no skill called " + id + ".");
        Set<String> said = new LinkedHashSet<>(), missing = new LinkedHashSet<>();
        JsonObject values;
        if (form.has("parts")) {
            JsonArray parts = new JsonArray();
            JsonArray steps = form.getAsJsonArray("parts");
            for (int i = 0; i < steps.size(); i++) {
                JsonObject step = steps.get(i).getAsJsonObject();
                String skill = Ids.local(Assistant.str(step, "skill"));
                JsonObject of = forms.get(skill);
                if (of == null) throw new IllegalArgumentException("There is no skill called " + skill + ".");
                Set<String> passed = new LinkedHashSet<>();
                if (step.has("pass")) step.getAsJsonArray("pass").forEach(p -> passed.add(Assistant.str(p.getAsJsonObject(), "to")));
                // What a saved sample of this workflow holds for the step comes first, then the step's own samples.
                List<JsonObject> known = new ArrayList<>();
                for (JsonObject s : ordered(samples)) {
                    if (!Assistant.str(s, "form").equals(id)) continue;
                    JsonObject v = s.getAsJsonObject("values");
                    if (v.has("parts") && i < v.getAsJsonArray("parts").size()) known.add(v.getAsJsonArray("parts").get(i).getAsJsonObject());
                }
                known.addAll(of(skill, forms, samples));
                parts.add(one(of, known, others(forms, samples), passed, said, missing));
            }
            values = new JsonObject();
            values.add("parts", parts);
        } else values = one(form, of(id, forms, samples), others(forms, samples), Set.of(), said, missing);
        String about = Assistant.str(form, "about").strip();
        if (about.isEmpty()) about = id;
        JsonObject out = new JsonObject();
        out.add("values", values);
        out.addProperty("text", Character.toUpperCase(about.charAt(0)) + about.substring(1)
                + (said.isEmpty() ? "" : " with " + String.join(", ", said)) + ".");
        JsonArray lacking = new JsonArray();
        missing.forEach(lacking::add);
        out.add("missing", lacking);
        JsonArray wanted = new JsonArray();
        said.forEach(wanted::add);
        out.add("said", wanted);
        return out;
    }

    /** Saved samples with values, the verified and unchanged ones first. */
    private static List<JsonObject> ordered(JsonArray samples) {
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement e : samples)
            if (e.getAsJsonObject().has("values")) out.add(e.getAsJsonObject());
        out.sort(java.util.Comparator.comparing(s -> s.has("verified") && !Assistant.str(s, "stale").equals("true") ? 0 : 1));
        return out;
    }

    /** What the saved samples hold for one skill, alone or as a step of a workflow. */
    private static List<JsonObject> of(String skill, Map<String, JsonObject> forms, JsonArray samples) {
        List<JsonObject> alone = new ArrayList<>(), within = new ArrayList<>();
        for (JsonObject s : ordered(samples)) {
            String id = Assistant.str(s, "form");
            JsonObject form = forms.get(id), v = s.getAsJsonObject("values");
            if (id.equals(skill)) alone.add(v);
            else if (form != null && form.has("parts") && v.has("parts")) {
                JsonArray steps = form.getAsJsonArray("parts");
                for (int i = 0; i < steps.size() && i < v.getAsJsonArray("parts").size(); i++)
                    if (Ids.local(Assistant.str(steps.get(i).getAsJsonObject(), "skill")).equals(skill))
                        within.add(v.getAsJsonArray("parts").get(i).getAsJsonObject());
            }
        }
        alone.addAll(within);
        return alone;
    }

    /** Every skill's sample values with the field titles they belong to, for a field its own samples lack. */
    private static List<String[]> others(Map<String, JsonObject> forms, JsonArray samples) {
        List<String[]> out = new ArrayList<>();
        forms.forEach((id, form) -> {
            if (form.has("parts")) return;
            for (JsonObject v : of(id, forms, samples))
                for (String block : new String[] {"header", "line"})
                    for (var f : form.getAsJsonObject(block).entrySet()) {
                        String value = value(v, block, f.getKey());
                        if (!value.isEmpty()) out.add(new String[] {Assistant.str(f.getValue().getAsJsonObject(), "title"), value});
                    }
        });
        return out;
    }

    private static String value(JsonObject values, String block, String key) {
        JsonElement in = values.get(block.equals("header") ? "header" : "lines");
        if (in != null && in.isJsonArray()) in = in.getAsJsonArray().isEmpty() ? null : in.getAsJsonArray().get(0);
        return in == null || !in.isJsonObject() ? "" : Assistant.str(in.getAsJsonObject(), key).strip();
    }

    /**
     * One skill's header and first line. Optional fields come from one sample only, so that they belong together; a
     * required field that sample lacks is looked for in the others. An optional button is left alone, as it acts.
     */
    private static JsonObject one(JsonObject form, List<JsonObject> known, List<String[]> others, Set<String> passed,
                                  Set<String> said, Set<String> missing) {
        JsonObject header = new JsonObject(), line = new JsonObject();
        JsonArray either = form.has("requireOne") ? form.getAsJsonArray("requireOne") : new JsonArray();
        boolean oneGiven = false;
        for (JsonElement key : either) oneGiven |= passed.contains("header." + key.getAsString())
                || !known.isEmpty() && !value(known.get(0), "header", key.getAsString()).isEmpty();
        for (String block : new String[] {"header", "line"})
            for (var f : form.getAsJsonObject(block).entrySet()) {
                String key = f.getKey();
                JsonObject field = f.getValue().getAsJsonObject();
                if (passed.contains(block + "." + key)) continue;
                String title = Assistant.str(field, "title"), type = Assistant.str(field, "type");
                boolean required = Assistant.str(field, "required").equals("true");
                if (!oneGiven && block.equals("header")) for (JsonElement e : either) required |= e.getAsString().equals(key);
                if (type.equals("button")) {
                    if (Assistant.str(field, "required").equals("true")) {
                        (block.equals("header") ? header : line).addProperty(key, "yes");
                        said.add(title);
                    }
                    continue;
                }
                String value = known.isEmpty() ? "" : value(known.get(0), block, key);
                if (value.isEmpty() && required) {
                    for (JsonObject v : known) if (value.isEmpty()) value = value(v, block, key);
                    for (String[] o : others) if (value.isEmpty() && o[0].equalsIgnoreCase(title)) value = o[1];
                }
                // A saved calendar date goes out of date; a relative one stays right.
                if (type.equals("date") && (required || !value.isEmpty()) && !value.toLowerCase().matches("(today|tomorrow|yesterday).*"))
                    value = "today+1";
                if (value.isEmpty() && required && type.equals("number")) value = "1";
                if (value.isEmpty()) {
                    if (required) missing.add(title);
                    continue;
                }
                (block.equals("header") ? header : line).addProperty(key, value);
                said.add(title + " " + (value.equalsIgnoreCase("today+1") ? "tomorrow" : value));
            }
        // One of several is enough: what was found for one of them settles it.
        boolean settled = oneGiven;
        for (JsonElement key : either) settled |= header.has(key.getAsString());
        for (JsonElement key : either) {
            JsonObject field = form.getAsJsonObject("header").getAsJsonObject(key.getAsString());
            if (settled && field != null && !Assistant.str(field, "required").equals("true")) missing.remove(Assistant.str(field, "title"));
        }
        JsonObject out = new JsonObject();
        out.add("header", header);
        JsonArray lines = new JsonArray();
        lines.add(line);
        out.add("lines", lines);
        return out;
    }

    /** The model's wording of the request, or "" when it leaves out or changes a value. */
    static String worded(String reply, JsonObject values) {
        String text = reply.strip(), lower = text.toLowerCase();
        List<JsonObject> all = new ArrayList<>();
        if (values.has("parts")) values.getAsJsonArray("parts").forEach(p -> all.add(p.getAsJsonObject()));
        else all.add(values);
        for (JsonObject v : all) {
            List<JsonObject> blocks = new ArrayList<>(List.of(v.getAsJsonObject("header")));
            v.getAsJsonArray("lines").forEach(l -> blocks.add(l.getAsJsonObject()));
            for (JsonObject block : blocks)
                for (var e : block.entrySet()) {
                    String value = e.getValue().getAsString().toLowerCase();
                    if (value.equals("yes")) continue; // a button is named, not quoted
                    if (value.equals("today+1")) value = "tomorrow";
                    if (!lower.contains(value)) return "";
                }
        }
        return text;
    }
}
