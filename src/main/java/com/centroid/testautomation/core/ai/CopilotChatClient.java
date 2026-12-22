package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.config.ConfigManager;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** The {@code copilot} provider as a {@link ChatJson}: what is asked goes to GitHub Copilot (cloud) through {@link CopilotService}. */
public final class CopilotChatClient implements ChatJson {

    private static final String JSON_ONLY = "\n\nReply with one JSON object and nothing else: no prose, no code fence.";

    private final String model;
    private final Duration timeout;

    CopilotChatClient(String model, Duration timeout) {
        this.model = model;
        this.timeout = timeout;
    }

    public static CopilotChatClient text() {
        ConfigManager c = ConfigManager.getInstance();
        return new CopilotChatClient(CopilotService.textModel(), Duration.ofSeconds(Math.max(1, c.getInt("ai.timeout.seconds", 60))));
    }

    public static CopilotChatClient vision() {
        ConfigManager c = ConfigManager.getInstance();
        return new CopilotChatClient(CopilotService.visionModel(), Duration.ofSeconds(Math.max(1, c.getInt("ai.vision.timeout.seconds", 90))));
    }

    public String model() {
        return model;
    }

    @Override
    public Optional<String> chatJson(String system, String user) {
        return chatJson(system, user, List.of());
    }

    @Override
    public Optional<String> chatJson(String system, String user, List<String> imagesBase64) {
        return CopilotService.get().ask(model, system + JSON_ONLY, user, imagesBase64, timeout).map(CopilotService::jsonOf);
    }

    @Override
    public String label() {
        return "GitHub Copilot (" + model + ", cloud)";
    }
}
