package com.centroid.testautomation.core.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CopilotServiceTest {

    @Test
    void jsonOfStripsCodeFenceAndProse() {
        assertEquals("{\"a\":1}", CopilotService.jsonOf("```json\n{\"a\":1}\n```"));
        assertEquals("{\"a\":{\"b\":2}}", CopilotService.jsonOf("Here you go: {\"a\":{\"b\":2}} Hope that helps."));
    }

    @Test
    void jsonOfLeavesPlainTextAlone() {
        assertEquals("no json here", CopilotService.jsonOf("  no json here "));
    }
}
