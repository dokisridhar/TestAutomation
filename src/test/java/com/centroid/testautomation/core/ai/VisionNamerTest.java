package com.centroid.testautomation.core.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

public class VisionNamerTest {
    @Test
    public void readsTheLabelFromTheModelsJson() {
        assertEquals(Optional.of("Find button"), VisionNamer.parse("{\"label\": \"Find button\", \"kind\": \"button\"}"));
    }

    @Test
    public void rejectsValuesLongTextAndNonJson() {
        assertTrue(VisionNamer.parse("{\"label\": \"18-DEC-2026 00:00:00\"}").isEmpty());
        assertTrue(VisionNamer.parse("{\"label\": \"" + "x".repeat(60) + "\"}").isEmpty());
        assertTrue(VisionNamer.parse("The control is a button").isEmpty());
        assertTrue(VisionNamer.parse("{\"label\": \"\"}").isEmpty());
    }

    @Test
    public void readsModelCapabilitiesFromOllamaShow() {
        assertEquals(java.util.List.of("completion", "vision", "tools"),
                OllamaClient.parseCapabilities("{\"capabilities\": [\"completion\", \"vision\", \"tools\"]}"));
        assertTrue(OllamaClient.parseCapabilities("{}").isEmpty());
    }

    @org.junit.jupiter.api.Test
    void parseLocationAcceptsOnlyFoundInsideThePicture() {
        org.junit.jupiter.api.Assertions.assertArrayEquals(new double[]{0.5, 0.25},
                VisionNamer.parseLocation("{\"found\":true,\"x\":0.5,\"y\":0.25}").orElseThrow());
        org.junit.jupiter.api.Assertions.assertTrue(VisionNamer.parseLocation("{\"found\":false,\"x\":0.5,\"y\":0.5}").isEmpty());
        org.junit.jupiter.api.Assertions.assertTrue(VisionNamer.parseLocation("{\"found\":true,\"x\":4,\"y\":0.5}").isEmpty());
        org.junit.jupiter.api.Assertions.assertTrue(VisionNamer.parseLocation("nonsense").isEmpty());
    }
}
