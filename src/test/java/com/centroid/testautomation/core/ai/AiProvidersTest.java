package com.centroid.testautomation.core.ai;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiProvidersTest {

    @Test
    void copilotIsUsableOnlyWhenSignedIn() {
        assertTrue(AiProviders.copilotProblem(new CopilotService.Status(false, "", "")).isPresent());
        assertFalse(AiProviders.copilotProblem(new CopilotService.Status(true, "me", "")).isPresent());
    }

    @Test
    void ollamaIsUsableOnlyWhenRunningWithTheModel() {
        assertTrue(AiProviders.ollamaProblem("gpt-oss", Optional.empty()).isPresent());
        assertTrue(AiProviders.ollamaProblem("gpt-oss", Optional.of(List.of("gpt-oss:20b"))).isPresent());
        assertFalse(AiProviders.ollamaProblem("gpt-oss", Optional.of(List.of("gpt-oss:latest"))).isPresent());
    }
}
