package com.centroid.testautomation.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class JsonTest {

    @Test
    void parsesIntoPlainJavaValues() {
        Object parsed = new Json().toType("{\"a\":1,\"b\":1.5,\"c\":[true,null,\"x\"],\"d\":{\"e\":\"f\"}}", Object.class);
        Map<?, ?> m = (Map<?, ?>) parsed;
        assertEquals(1L, m.get("a"));
        assertEquals(1.5, m.get("b"));
        assertEquals(java.util.Arrays.asList(true, null, "x"), m.get("c"));
        assertEquals("f", ((Map<?, ?>) m.get("d")).get("e"));
    }

    @Test
    void writesAndRoundTrips() {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("text", "a<b>&\"q\"\n");
        in.put("n", 3L);
        in.put("list", List.of("x", "y"));
        in.put("none", null);
        String json = new Json().toJson(in);
        assertTrue(json.contains("a<b>&"), json);
        assertEquals(in, new Json().toType(json, Object.class));
    }

    @Test
    void emptyIsNullAndGarbageThrows() {
        assertNull(new Json().toType("", Object.class));
        assertThrows(RuntimeException.class, () -> new Json().toType("not json", Object.class));
        assertThrows(RuntimeException.class, () -> new Json().toType("{\"a\":", Object.class));
    }
}
