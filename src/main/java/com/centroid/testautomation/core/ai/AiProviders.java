package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.config.ConfigManager;

import java.util.Optional;

/**
 * Which AI is in use. One choice for every AI feature (step helper, failure analysis, vision naming):
 * {@code ai.enabled} switches AI on, {@code ai.provider} is {@code ollama} (this computer) or {@code copilot}
 * (GitHub Copilot through its SDK, a cloud service: what is asked leaves this machine).
 */
public final class AiProviders {

    private AiProviders() {
    }

    /** @return {@code off}, {@code ollama} or {@code copilot} */
    public static String selected() {
        ConfigManager c = ConfigManager.getInstance();
        if (!c.getBoolean("ai.enabled", false)) {
            return "off";
        }
        String p = c.get("ai.provider", "ollama").strip().toLowerCase(java.util.Locale.ROOT);
        return "copilot".equals(p) ? p : "ollama";
    }

    /** Name of the chosen provider for messages: {@code Ollama} or {@code GitHub Copilot} (Ollama when AI is off). */
    public static String displayName() {
        return switch (selected()) {
            case "copilot" -> "GitHub Copilot";
            default -> "Ollama";
        };
    }

    public static boolean copilotSelected() {
        return "copilot".equals(selected());
    }

    /** True when what is asked leaves this machine. */
    public static boolean cloudSelected() {
        return copilotSelected();
    }

    /**
     * The text model of the chosen provider, or empty when AI is off.
     *
     * @throws IllegalArgumentException for an unusable setting,
     */
    public static Optional<ChatJson> text() {
        return switch (selected()) {
            case "copilot" -> Optional.of(CopilotChatClient.text());
            case "ollama" -> Optional.of(new OllamaClient(AiSettings.fromConfig()));
            default -> Optional.empty();
        };
    }
}
