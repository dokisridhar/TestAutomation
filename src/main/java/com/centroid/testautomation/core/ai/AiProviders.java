package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.config.ConfigManager;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which AI is in use. One choice for every AI feature (step helper, failure analysis, vision naming):
 * {@code ai.enabled} switches AI on, {@code ai.provider} is {@code ollama} (this computer) or {@code copilot}
 * (GitHub Copilot through its SDK, a cloud service: what is asked leaves this machine).
 */
public final class AiProviders {

    private static final Logger LOG = LoggerFactory.getLogger(AiProviders.class);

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

    private static final long RECHECK_MS = 30_000;
    private static final Map<String, Check> CHECKS = new ConcurrentHashMap<>();

    private record Check(long at, Optional<String> problem) {
    }

    /**
     * Why the chosen provider cannot answer with {@code model}: AI is off, Copilot is not signed in, or Ollama is not
     * running or does not have the model. Empty when it can be used. The answer is kept for 30 seconds.
     */
    public static Optional<String> problem(String model) {
        String provider = selected();
        if ("off".equals(provider)) {
            return Optional.of("AI is off (ai.enabled=false)");
        }
        if ("ollama".equals(provider)) {
            AiSettings.fromConfig(); // throws for a non-loopback URL before anything is sent to it
        }
        String key = provider + " " + model + " " + ("ollama".equals(provider) ? AiSettings.configuredUrl() : "");
        Check known = CHECKS.get(key);
        long now = System.currentTimeMillis();
        if (known != null && now - known.at() < RECHECK_MS) {
            return known.problem();
        }
        Optional<String> problem = "copilot".equals(provider) ? copilotProblem(CopilotService.get().status())
                : ollamaProblem(model, new OllamaClient(new AiSettings(true, AiSettings.configuredUrl(), model,
                        Duration.ofSeconds(3), 0)).listModels());
        CHECKS.put(key, new Check(now, problem));
        problem.ifPresent(p -> LOG.warn("AI is not used: {}", p));
        return problem;
    }

    static Optional<String> copilotProblem(CopilotService.Status status) {
        return status.signedIn() ? Optional.empty() : Optional.of("GitHub Copilot is not signed in. " + status.message());
    }

    /** @param installed the model tags Ollama lists, empty when it cannot be reached */
    static Optional<String> ollamaProblem(String model, Optional<List<String>> installed) {
        if (installed.isEmpty()) {
            return Optional.of("Ollama is not reachable");
        }
        return installed.get().contains(model) || installed.get().contains(model + ":latest") ? Optional.empty()
                : Optional.of("Ollama does not have the model '" + model + "'");
    }

    /** The configured text model of the chosen provider. */
    public static String textModel() {
        return copilotSelected() ? CopilotService.textModel()
                : ConfigManager.getInstance().get("ai.model", AiSettings.DEFAULT_MODEL).strip();
    }

    /**
     * The text model of the chosen provider, or empty when AI is off or the provider cannot be used.
     *
     * @throws IllegalArgumentException for an unusable setting,
     */
    public static Optional<ChatJson> text() {
        if ("off".equals(selected()) || problem(textModel()).isPresent()) {
            return Optional.empty();
        }
        return switch (selected()) {
            case "copilot" -> Optional.of(CopilotChatClient.text());
            case "ollama" -> Optional.of(new OllamaClient(AiSettings.fromConfig()));
            default -> Optional.empty();
        };
    }
}
