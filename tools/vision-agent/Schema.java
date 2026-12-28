import com.google.gson.*;
import java.util.Collection;

/**
 * JSON Schemas for the model's answers. Ollama holds the reply to the schema, so a step, a task name or a button name
 * that is not listed cannot be answered. The program still checks what comes back.
 */
final class Schema {
    static JsonObject type(String name) {
        JsonObject s = new JsonObject();
        s.addProperty("type", name);
        return s;
    }

    static JsonObject text() {
        return type("string");
    }

    static JsonObject number() {
        return type("integer");
    }

    static JsonObject bool() {
        return type("boolean");
    }

    static JsonObject oneOf(Collection<String> values) {
        JsonObject s = text();
        JsonArray all = new JsonArray();
        values.forEach(all::add);
        s.add("enum", all);
        return s;
    }

    static JsonObject oneOf(String... values) {
        return oneOf(java.util.List.of(values));
    }

    static JsonObject list(JsonObject items) {
        JsonObject s = type("array");
        s.add("items", items);
        return s;
    }

    static JsonObject anyOf(JsonObject... choices) {
        JsonObject s = new JsonObject();
        JsonArray all = new JsonArray();
        for (JsonObject c : choices) all.add(c);
        s.add("anyOf", all);
        return s;
    }

    /** An object of exactly these properties, each given as name then schema. All are required. */
    static JsonObject object(Object... pairs) {
        JsonObject properties = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) properties.add((String) pairs[i], (JsonObject) pairs[i + 1]);
        return object(properties, properties.keySet());
    }

    static JsonObject object(JsonObject properties, Collection<String> required) {
        JsonObject s = type("object");
        s.add("properties", properties);
        JsonArray must = new JsonArray();
        required.forEach(must::add);
        s.add("required", must);
        s.addProperty("additionalProperties", false);
        return s;
    }

    /** One step of a plan, told apart by its "op". */
    static JsonObject step(String op, Object... pairs) {
        Object[] all = new Object[pairs.length + 2];
        all[0] = "op";
        all[1] = oneOf(op);
        System.arraycopy(pairs, 0, all, 2, pairs.length);
        return object(all);
    }
}
