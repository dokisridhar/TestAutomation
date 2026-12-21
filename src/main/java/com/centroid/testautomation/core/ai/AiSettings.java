package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.config.ConfigManager;

import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;

/**
 * Optional local-LLM settings (AGENTS.md rule 15). Off by default; the URL must be loopback so failure text never
 * leaves the machine.
 */
public record AiSettings(boolean enabled, URI url, String model, Duration timeout, int maxCalls) {

    public static final String DEFAULT_URL = "http://localhost:11434";
    public static final String DEFAULT_MODEL = "gpt-oss";

    public static AiSettings disabled() {
        return new AiSettings(false, URI.create(DEFAULT_URL), DEFAULT_MODEL, Duration.ofSeconds(60), 0);
    }

    /** @throws IllegalArgumentException when enabled with a non-loopback URL */
    public static AiSettings fromConfig() {
        ConfigManager c = ConfigManager.getInstance();
        URI url = configuredUrl();
        boolean on = c.getBoolean("ai.enabled", false) && "ollama".equalsIgnoreCase(c.get("ai.provider", "ollama"));
        if (on && !isLoopback(url)) {
            throw new IllegalArgumentException("ai.ollama.url must be a loopback address (localhost/127.0.0.1): " + url);
        }
        return new AiSettings(on, url, c.get("ai.model", DEFAULT_MODEL).strip(),
                Duration.ofSeconds(Math.max(1, c.getInt("ai.timeout.seconds", 60))),
                Math.max(0, c.getInt("ai.max.calls", 10)));
    }

    public static URI configuredUrl() {
        return URI.create(ConfigManager.getInstance().get("ai.ollama.url", DEFAULT_URL).strip());
    }

    public static boolean isLoopback(URI url) {
        String host = url.getHost();
        if (host == null || !("http".equals(url.getScheme()) || "https".equals(url.getScheme()))) {
            return false;
        }
        if (host.equalsIgnoreCase("localhost")) {
            return true;
        }
        try {
            return host.matches("[0-9.]+|\\[[0-9a-fA-F:]+]") && InetAddress.getByName(host).isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }
}
