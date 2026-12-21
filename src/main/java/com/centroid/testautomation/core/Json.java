package com.centroid.testautomation.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The framework's one JSON entry point (Gson). Parsing a document into {@code Object.class} yields plain
 * {@link Map} / {@link List} / {@link String} / {@link Boolean} / {@link Long} (whole numbers) / {@link Double}
 * values, so callers can pattern-match on them without a model class.
 */
public final class Json {

    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    /**
     * @param type {@code Object.class} for the generic tree, or any class Gson can bind
     * @return {@code null} for an empty document or JSON {@code null}
     * @throws RuntimeException when the text is not valid JSON
     */
    public <T> T toType(String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            return null;
        }
        JsonElement tree = JsonParser.parseString(json);
        if (type == Object.class) {
            return type.cast(plain(tree));
        }
        return GSON.fromJson(tree, type);
    }

    public String toJson(Object value) {
        return GSON.toJson(value);
    }

    private static Object plain(JsonElement e) {
        if (e == null || e.isJsonNull()) {
            return null;
        }
        if (e instanceof JsonObject o) {
            Map<String, Object> map = new LinkedHashMap<>();
            o.entrySet().forEach(en -> map.put(en.getKey(), plain(en.getValue())));
            return map;
        }
        if (e instanceof JsonArray a) {
            List<Object> list = new ArrayList<>();
            a.forEach(x -> list.add(plain(x)));
            return list;
        }
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (p.isBoolean()) {
            return p.getAsBoolean();
        }
        if (p.isNumber()) {
            String text = p.getAsString();
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException notWhole) {
                return p.getAsDouble();
            }
        }
        return p.getAsString();
    }
}
