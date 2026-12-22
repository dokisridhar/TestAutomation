package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.Json;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Minimal Ollama {@code /api/chat} client on the JDK HttpClient. Any failure returns empty; it never throws. */
public class OllamaClient implements ChatJson {

    private final AiSettings settings;
    private final HttpClient http;

    public OllamaClient(AiSettings settings) {
        this.settings = settings;
        this.http = HttpClient.newBuilder().connectTimeout(settings.timeout()).build();
    }

    @Override
    public String label() {
        return "Ollama (" + settings.model() + ")";
    }

    /** Sends one system + user message, asks for a JSON answer and returns the assistant content. */
    @Override
    public Optional<String> chatJson(String system, String user) {
        return chatJson(system, user, List.of());
    }

    /** As {@link #chatJson(String, String)}, attaching base64 PNG pictures to the user message (vision models only). */
    @Override
    public Optional<String> chatJson(String system, String user, List<String> imagesBase64) {
        try {
            Map<String, Object> userMessage = new java.util.LinkedHashMap<>();
            userMessage.put("role", "user");
            userMessage.put("content", user);
            if (!imagesBase64.isEmpty()) {
                userMessage.put("images", imagesBase64);
            }
            String body = new Json().toJson(Map.of(
                    "model", settings.model(),
                    "stream", false,
                    "format", "json",
                    "messages", List.of(Map.of("role", "system", "content", system), userMessage)));
            HttpRequest request = HttpRequest.newBuilder(settings.url().resolve("/api/chat"))
                    .timeout(settings.timeout())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? extractContent(response.body()) : Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** Model tags installed in Ollama ({@code /api/tags}); empty when Ollama is not reachable. */
    public Optional<List<String>> listModels() {
        try {
            HttpRequest request = HttpRequest.newBuilder(settings.url().resolve("/api/tags"))
                    .timeout(settings.timeout()).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? Optional.of(parseModels(response.body())) : Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** Capabilities Ollama reports for a model ({@code /api/show}), e.g. {@code completion}, {@code vision}; empty when unknown. */
    public Optional<List<String>> capabilities(String model) {
        try {
            HttpRequest request = HttpRequest.newBuilder(settings.url().resolve("/api/show"))
                    .timeout(settings.timeout()).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(new Json().toJson(Map.of("model", model)))).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? Optional.of(parseCapabilities(response.body())) : Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    static List<String> parseCapabilities(String showBody) {
        List<String> caps = new ArrayList<>();
        try {
            if (new Json().toType(showBody, Object.class) instanceof Map<?, ?> root && root.get("capabilities") instanceof List<?> list) {
                for (Object c : list) {
                    if (c instanceof String name) {
                        caps.add(name);
                    }
                }
            }
        } catch (RuntimeException e) {
            // unreadable: no capabilities
        }
        return caps;
    }

    static List<String> parseModels(String tagsBody) {
        List<String> names = new ArrayList<>();
        try {
            if (new Json().toType(tagsBody, Object.class) instanceof Map<?, ?> root
                    && root.get("models") instanceof List<?> models) {
                for (Object m : models) {
                    if (m instanceof Map<?, ?> model && model.get("name") instanceof String name && !name.isBlank()) {
                        names.add(name);
                    }
                }
            }
        } catch (RuntimeException e) {
            // invalid JSON: no models
        }
        names.sort(String::compareTo);
        return names;
    }

    static Optional<String> extractContent(String responseBody) {
        try {
            if (new Json().toType(responseBody, Object.class) instanceof Map<?, ?> root
                    && root.get("message") instanceof Map<?, ?> msg
                    && msg.get("content") instanceof String content && !content.isBlank()) {
                return Optional.of(content);
            }
        } catch (RuntimeException e) {
            // invalid JSON: treated as no answer
        }
        return Optional.empty();
    }
}
