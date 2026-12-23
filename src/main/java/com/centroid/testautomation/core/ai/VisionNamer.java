package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.config.ConfigManager;

import com.centroid.testautomation.core.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.imageio.ImageIO;

/**
 * Last-resort name for a Forms control that the agent and OCR could not name: a vision model (Ollama, or GitHub Copilot when
 * {@code ai.provider=copilot}) is shown a small picture around the click and says what is at its centre. Opt-in
 * ({@code ai.vision.enabled=true}). With Ollama the URL must be loopback, so the picture never leaves the machine;
 * with GitHub Copilot the picture is sent to GitHub. Used at record time only, never during replay.
 *
 * <p>The model is told not to return data values, and the answer is dropped when it still looks like one. Any failure
 * returns empty and the click is replayed by image or position as before.
 */
public final class VisionNamer {

    private static final Logger LOG = LoggerFactory.getLogger(VisionNamer.class);
    private static final String SYSTEM = "You look at a small screenshot of an Oracle E-Business Suite Forms window. "
            + "The user clicked at the exact centre of the picture. Name the control that is at the centre: a tab, button, "
            + "field, checkbox, icon or menu. Use the control's own visible text when it has one; for an icon with no text "
            + "give a short description such as 'Save icon'. For a field give its prompt or column heading, never what is "
            + "typed in it. Never return a date, number, item code or other data value. "
            + "Answer only JSON: {\"label\": \"<name>\", \"kind\": \"tab|button|field|checkbox|icon|menu|other\"}.";

    private static VisionNamer instance;

    private final ChatJson client;
    private final String model;
    private final int maxCalls;
    private int calls;

    VisionNamer(ChatJson client, String model, int maxCalls) {
        this.client = client;
        this.model = model;
        this.maxCalls = maxCalls;
    }

    /** The shared namer, or empty when {@code ai.vision.enabled} or AI as a whole is off. @throws IllegalArgumentException for an unusable setting */
    public static synchronized Optional<VisionNamer> get() {
        ConfigManager c = ConfigManager.getInstance();
        if (!c.getBoolean("ai.vision.enabled", false) || "off".equals(AiProviders.selected())) {
            return Optional.empty();
        }
        String visionModel = AiProviders.copilotSelected() ? CopilotService.visionModel()
                : c.get("ai.vision.model", "gemma4").strip();
        if (AiProviders.problem(visionModel).isPresent()) {
            return Optional.empty();
        }
        if (instance == null) {
            int maxCalls = Math.max(0, c.getInt("ai.vision.max.calls", 30));
            if (AiProviders.copilotSelected()) {
                CopilotChatClient cp = CopilotChatClient.vision();
                instance = new VisionNamer(cp, cp.model(), maxCalls);
            } else {
                var url = AiSettings.configuredUrl();
                if (!AiSettings.isLoopback(url)) {
                    throw new IllegalArgumentException("ai.ollama.url must be a loopback address (localhost/127.0.0.1): " + url);
                }
                String model = c.get("ai.vision.model", "gemma4").strip();
                var settings = new AiSettings(true, url, model, Duration.ofSeconds(Math.max(1, c.getInt("ai.vision.timeout.seconds", 90))), maxCalls);
                instance = new VisionNamer(new OllamaClient(settings), model, maxCalls);
            }
        }
        return Optional.of(instance);
    }

    /** @return a short control name, or empty when the model could not give a usable one */
    public synchronized Optional<String> name(BufferedImage around) {
        if (calls >= maxCalls) {
            LOG.warn("Vision naming stopped: ai.vision.max.calls ({}) reached", maxCalls);
            return Optional.empty();
        }
        calls++;
        try {
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            ImageIO.write(around, "png", png);
            Optional<String> reply = client.chatJson(SYSTEM, "What control is at the centre of this picture?",
                    List.of(Base64.getEncoder().encodeToString(png.toByteArray())));
            if (reply.isEmpty()) {
                LOG.warn("Vision model '{}' gave no answer ({})", model, AiProviders.cloudSelected()
                        ? "check the GitHub sign-in and that the model accepts pictures"
                        : "is Ollama running and the model pulled with vision support?");
                return Optional.empty();
            }
            return parse(reply.get());
        } catch (Exception e) {
            LOG.warn("Vision naming failed: {}", e.toString());
            return Optional.empty();
        }
    }

    private static final String LOCATE_SYSTEM = "You look at a screenshot of part of an Oracle E-Business Suite Forms window. "
            + "Find the single control (tab, button, field prompt, checkbox, icon or menu) whose visible text or name matches the "
            + "requested label. Answer only JSON: {\"found\": true|false, \"x\": <0..1>, \"y\": <0..1>} where x and y are the "
            + "centre of that control as fractions of the picture width and height. If it is not clearly visible, found is false.";

    /**
     * Asks where the control called {@code label} is in {@code area}.
     *
     * @return the centre as fractions {x, y} of the picture, or empty when the model does not see it
     */
    public synchronized Optional<double[]> locate(BufferedImage area, String label) {
        if (calls >= maxCalls) {
            LOG.warn("Vision stopped: ai.vision.max.calls ({}) reached", maxCalls);
            return Optional.empty();
        }
        calls++;
        try {
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            ImageIO.write(area, "png", png);
            Optional<String> reply = client.chatJson(LOCATE_SYSTEM, "Label to find: " + label,
                    List.of(Base64.getEncoder().encodeToString(png.toByteArray())));
            return reply.flatMap(VisionNamer::parseLocation);
        } catch (Exception e) {
            LOG.warn("Vision locate failed: {}", e.toString());
            return Optional.empty();
        }
    }

    static Optional<double[]> parseLocation(String json) {
        try {
            if (new Json().toType(json, Object.class) instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("found"))
                    && m.get("x") instanceof Number x && m.get("y") instanceof Number y) {
                double fx = x.doubleValue();
                double fy = y.doubleValue();
                if (fx >= 0 && fx <= 1 && fy >= 0 && fy <= 1) {
                    return Optional.of(new double[]{fx, fy});
                }
            }
        } catch (RuntimeException e) {
            // not JSON: not found
        }
        return Optional.empty();
    }

    /** Reads {@code {"label": ...}} from the model's answer; rejects blank, long and number-like labels. */
    static Optional<String> parse(String json) {
        try {
            if (new Json().toType(json, Object.class) instanceof Map<?, ?> m && m.get("label") instanceof String label) {
                String s = label.strip();
                long digits = s.chars().filter(Character::isDigit).count();
                long letters = s.chars().filter(Character::isLetter).count();
                if (s.isEmpty() || s.length() > 40 || (digits > 0 && digits >= letters)) {
                    return Optional.empty();
                }
                return Optional.of(s);
            }
        } catch (RuntimeException e) {
            // not JSON: no name
        }
        return Optional.empty();
    }
}
