import com.google.gson.*;
import java.util.Map;

/**
 * Namespaces for skills and workflows, so that one is never taken for the other. The files are JSON-LD: context.jsonld
 * declares the prefixes "skill:" and "workflow:", a definition names itself with "@id" and "@type", and a workflow step
 * names what it runs under "ref". The model sees the same prefixed names. Inside the program and on the page the id is
 * the bare name.
 */
final class Ids {
    static final String SKILL = "skill:", WORKFLOW = "workflow:";
    static final String CONTEXT = "../context.jsonld";

    private static String type(boolean workflow) {
        return workflow ? "Workflow" : "Skill";
    }

    static String qualify(String id, boolean workflow) {
        return (workflow ? WORKFLOW : SKILL) + id;
    }

    /** The bare name, whichever namespace it is written in. */
    static String local(String ref) {
        return ref.startsWith(SKILL) ? ref.substring(SKILL.length())
                : ref.startsWith(WORKFLOW) ? ref.substring(WORKFLOW.length()) : ref;
    }

    /**
     * A definition as the program uses it: without the "@" keys, and each step's "ref" as a bare "skill". What is wrong is
     * noted under "problem", which stops that workflow without hiding the other skills.
     *
     * @param workflows bare id to whether it is a workflow, for every definition there is
     */
    static JsonObject read(JsonObject file, String id, boolean workflow, Map<String, Boolean> workflows) {
        JsonObject form = file.deepCopy();
        form.remove("@context");
        JsonElement own = form.remove("@id"), type = form.remove("@type");
        if (own != null && !own.getAsString().equals(qualify(id, workflow)))
            form.addProperty("problem", "Its \"@id\" is " + own.getAsString() + " but the file is " + qualify(id, workflow) + ".");
        if (type != null && !type.getAsString().equals(type(workflow)))
            form.addProperty("problem", "Its \"@type\" is " + type.getAsString() + " but the file is a " + type(workflow) + ".");
        if (!form.has("parts")) return form;
        for (JsonElement e : form.getAsJsonArray("parts")) {
            if (!e.isJsonObject()) continue;
            JsonObject part = e.getAsJsonObject();
            if (!part.has("ref")) continue;
            String ref = part.remove("ref").getAsString(), name = local(ref);
            part.addProperty("skill", name);
            Boolean is = workflows.get(name);
            if (is != null && !ref.equals(name) && !ref.equals(qualify(name, is)))
                form.addProperty("problem", "It refers to " + ref + ", but " + name + " is " + qualify(name, is) + ".");
        }
        return form;
    }

    /** A definition as its file has it. */
    static JsonObject write(JsonObject form, String id, Map<String, Boolean> workflows) {
        JsonObject file = new JsonObject();
        file.addProperty("@context", CONTEXT);
        file.addProperty("@id", qualify(id, form.has("parts")));
        file.addProperty("@type", type(form.has("parts")));
        form.asMap().forEach((key, value) -> {
            if (!key.equals("problem") && !key.startsWith("@")) file.add(key, value.deepCopy());
        });
        if (file.has("parts")) {
            JsonArray parts = new JsonArray();
            for (JsonElement e : file.getAsJsonArray("parts")) {
                JsonObject part = e.getAsJsonObject(), out = new JsonObject();
                if (part.has("skill")) {
                    String name = local(part.get("skill").getAsString());
                    out.addProperty("ref", qualify(name, workflows.getOrDefault(name, false)));
                }
                part.asMap().forEach((key, value) -> {
                    if (!key.equals("skill")) out.add(key, value);
                });
                parts.add(out);
            }
            file.add("parts", parts);
        }
        return file;
    }
}
