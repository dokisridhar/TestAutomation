package com.centroid.testautomation.core.report;

import com.centroid.testautomation.core.config.AppProfile;
import com.centroid.testautomation.core.ScenarioContext;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import com.centroid.testautomation.core.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Generates a self-contained dark-theme HTML report from Cucumber's JSON output
 * ({@code target/cucumber-reports/cucumber.json}) into {@code target/cucumber-html-reports/index.html}.
 *
 * <p>Run during Maven {@code verify} after Surefire so the report is always built even when scenarios
 * fail, then fails the build when {@code --fail-on-error} is set and any scenario did not pass.
 */
public final class ModernHtmlReportGenerator {

    private static final Logger LOG = LoggerFactory.getLogger(ModernHtmlReportGenerator.class);
    private static final String TEMPLATE = "report/report-template.html";
    private static final String STYLESHEET = "report/report.css";
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private ModernHtmlReportGenerator() {
    }

    public static void main(String[] args) {
        Path input = Paths.get("target", "cucumber-reports", "cucumber.json");
        Path output = Paths.get("target", "cucumber-html-reports", "index.html");
        String projectName = AppProfile.current().displayName() + " Test Automation";
        boolean failOnError = false;
        boolean skip = false;
        Path historyDir = null;
        int historyKeep = 20;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--input" -> input = Paths.get(nextArg(args, ++i, "--input"));
                case "--output" -> output = Paths.get(nextArg(args, ++i, "--output"));
                case "--project" -> projectName = nextArg(args, ++i, "--project");
                case "--fail-on-error" -> failOnError = true;
                case "--history-dir" -> {
                    String v = nextArg(args, ++i, "--history-dir");
                    historyDir = v.isBlank() || v.equalsIgnoreCase("off") ? null : Paths.get(v);
                }
                case "--history-keep" -> historyKeep = Integer.parseInt(nextArg(args, ++i, "--history-keep"));
                case "--skip" -> skip = Boolean.parseBoolean(nextArg(args, ++i, "--skip"));
                default -> throw new IllegalArgumentException("Unknown argument: " + args[i]);
            }
        }

        if (skip) {
            LOG.info("Skipping HTML report generation (skip=true)");
            return;
        }
        if (!Files.isRegularFile(input)) {
            LOG.warn("Cucumber JSON not found at {} - skipping HTML report generation", input);
            return;
        }

        boolean hasFailures = generate(input, output, projectName);
        LOG.info("Modern HTML report generated: {}", output.toAbsolutePath());
        if (historyDir != null && output.toAbsolutePath().getParent() != null) {
            String id = ReportHistory.archive(output.toAbsolutePath().getParent(), historyDir, !hasFailures, "", historyKeep);
            LOG.info("Report archived as run {} in {}", id, historyDir.toAbsolutePath());
        }

        if (failOnError && hasFailures) {
            throw new IllegalStateException("One or more Cucumber scenarios failed. See report: " + output.toAbsolutePath());
        }
    }

    /** Generates the HTML report and returns {@code true} if any scenario has failed or non-passing steps. */
    public static boolean generate(Path inputJson, Path outputHtml, String projectName) {
        try {
            String rawJson = Files.readString(inputJson, StandardCharsets.UTF_8).trim();
            if (rawJson.isEmpty()) {
                rawJson = "[]";
            }

            Path outputDir = outputHtml.toAbsolutePath().getParent();
            if (outputDir != null) {
                Files.createDirectories(outputDir);
            }

            Object parsed = toMutable(new Json().toType(rawJson, Object.class));
            boolean hasFailures = hasFailures(parsed);
            addFailureSummaries(parsed);
            liftEbsMarkers(parsed);
            if (outputDir != null) {
                copyStylesheet(outputDir);
                externalizeImages(parsed, outputDir);
            }
            String lightweightJson = new Json().toJson(parsed);
            if (outputDir != null) {
                Files.writeString(outputDir.resolve(ReportHistory.TESTS_FILE), testNames(parsed), StandardCharsets.UTF_8);
            }

            String template = loadTemplate();
            String safeJson = lightweightJson.replace("</", "<\\/");
            String html = template
                    .replace("{{FLOW_JS}}", FlowScript.source())
                    .replace("{{PROJECT_NAME}}", escapeHtml(projectName))
                    .replace("{{GENERATED_AT}}", LocalDateTime.now().format(TS))
                    .replace("{{PLAYBACK_SETTINGS}}", playbackSettingsJson().replace("</", "<\\/"))
                    .replace("{{CUCUMBER_JSON}}", safeJson);

            Files.writeString(outputHtml, html, StandardCharsets.UTF_8);
            return hasFailures;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to generate HTML report from " + inputJson, e);
        }
    }

    /** The configuration that decides how Forms steps are replayed (agent, OCR, AI), for the report header. */
    static String playbackSettingsJson() {
        try {
            var c = com.centroid.testautomation.core.config.ConfigManager.getInstance();
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("formsAgent", c.getBoolean("forms.agent.enabled", true));
            m.put("ocrClick", c.getBoolean("forms.ocr.click", true));
            m.put("ai", c.getBoolean("ai.enabled", false));
            boolean copilot = com.centroid.testautomation.core.ai.AiProviders.copilotSelected();
            m.put("aiModel", copilot
                    ? "GitHub Copilot: " + com.centroid.testautomation.core.ai.CopilotService.textModel()
                    : c.get("ai.model", ""));
            m.put("vision", c.getBoolean("ai.vision.enabled", false));
            m.put("visionReplay", c.getBoolean("ai.vision.replay.enabled", false));
            m.put("headless", c.getBoolean("browser.headless", false));
            return new Json().toJson(m);
        } catch (RuntimeException e) {
            return "{}";
        }
    }

    static final String MIME_CLICKS = "application/x-ebs-clicks";
    static final String MIME_STEP = "application/x-ebs-step";
    static final String MIME_SUMMARY = "application/x-ebs-summary";
    static final String MIME_PLAYBACK = "application/x-ebs-playback";
    static final String MIME_CAPTURED = "application/x-ebs-captured";

    /**
     * Turns the framework's own embeddings into plain fields the template reads: {@code step.ebs_step} (not executed /
     * warning / error marker) and {@code scenario.ebs_summary} (per-item results with parameters). The embeddings are
     * removed so they never show up as attachments.
     */
    @SuppressWarnings("unchecked")
    static void liftEbsMarkers(Object root) {
        if (!(root instanceof List<?> features)) {
            return;
        }
        for (Object featureObj : features) {
            if (!(featureObj instanceof Map<?, ?> feature) || !(feature.get("elements") instanceof List<?> elements)) {
                continue;
            }
            for (Object elObj : elements) {
                if (!(elObj instanceof Map<?, ?> rawScenario)) {
                    continue;
                }
                Map<String, Object> scenario = (Map<String, Object>) rawScenario;
                for (String section : List.of("before", "steps", "after")) {
                    if (!(scenario.get(section) instanceof List<?> items)) {
                        continue;
                    }
                    for (Object itemObj : items) {
                        if (itemObj instanceof Map<?, ?> rawItem) {
                            liftEmbeddings((Map<String, Object>) rawItem, scenario);
                        }
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void liftEmbeddings(Map<String, Object> item, Map<String, Object> scenario) {
        if (!(item.get("embeddings") instanceof List<?> embeddings)) {
            return;
        }
        List<Object> keep = new ArrayList<>();
        for (Object e : embeddings) {
            String mime = e instanceof Map<?, ?> emb && emb.get("mime_type") != null ? emb.get("mime_type").toString() : "";
            if (MIME_STEP.equals(mime)) {
                Object parsed = parseEmbeddedJson(((Map<String, Object>) e).get("data"));
                if (parsed != null) {
                    item.put("ebs_step", parsed);
                }
            } else if (MIME_CLICKS.equals(mime)) {
                Object parsed = parseEmbeddedJson(((Map<String, Object>) e).get("data"));
                if (parsed != null) {
                    item.put("ebs_clicks", parsed);
                }
            } else if (MIME_PLAYBACK.equals(mime)) {
                Object parsed = parseEmbeddedJson(((Map<String, Object>) e).get("data"));
                if (parsed != null) {
                    scenario.put("ebs_playback", parsed);
                }
            } else if (MIME_CAPTURED.equals(mime)) {
                Object parsed = parseEmbeddedJson(((Map<String, Object>) e).get("data"));
                if (parsed != null) {
                    scenario.put("ebs_captured", parsed);
                }
            } else if (MIME_SUMMARY.equals(mime)) {
                Object parsed = parseEmbeddedJson(((Map<String, Object>) e).get("data"));
                if (parsed != null) {
                    scenario.put("ebs_summary", parsed);
                }
            } else {
                keep.add(e);
            }
        }
        item.put("embeddings", keep);
    }

    private static Object parseEmbeddedJson(Object data) {
        if (data == null) {
            return null;
        }
        String text = data.toString();
        try {
            text = new String(Base64.getDecoder().decode(text.replaceAll("\\s+", "")), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException notBase64) {
            // plain text already
        }
        try {
            return toMutable(new Json().toType(text, Object.class));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void externalizeImages(Object root, Path outputDir) throws IOException {
        Path imagesDir = outputDir.resolve("images");
        if (Files.exists(imagesDir)) {
            try (Stream<Path> walk = Files.walk(imagesDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
            }
        }
        Files.createDirectories(imagesDir);
        AtomicInteger counter = new AtomicInteger(0);
        visitEmbeddings(root, imagesDir, counter);
    }

    @SuppressWarnings("unchecked")
    private static void visitEmbeddings(Object node, Path imagesDir, AtomicInteger counter) throws IOException {
        if (node instanceof List<?> list) {
            for (Object item : list) {
                visitEmbeddings(item, imagesDir, counter);
            }
            return;
        }
        if (!(node instanceof Map<?, ?> rawMap)) {
            return;
        }
        Map<String, Object> map = (Map<String, Object>) rawMap;
        Object embObj = map.get("embeddings");
        if (embObj instanceof List<?> embeddings) {
            for (Object item : embeddings) {
                if (!(item instanceof Map<?, ?> rawEmb)) {
                    continue;
                }
                Map<String, Object> emb = (Map<String, Object>) rawEmb;
                Object mimeObj = emb.get("mime_type");
                Object dataObj = emb.get("data");
                if (mimeObj != null && dataObj != null && mimeObj.toString().startsWith("image/")) {
                    String mime = mimeObj.toString();
                    String ext = extensionFor(mime);
                    String name = emb.get("name") == null ? "screenshot" : emb.get("name").toString();
                    String fileName = String.format("%03d_%s.%s", counter.incrementAndGet(), ScenarioContext.sanitize(name), ext);
                    byte[] bytes = Base64.getDecoder().decode(dataObj.toString().replaceAll("\\s+", ""));
                    Files.write(imagesDir.resolve(fileName), bytes);
                    emb.remove("data");
                    emb.put("src", "images/" + fileName);
                }
            }
        }
        for (Object value : map.values()) {
            if (value instanceof List<?> || value instanceof Map<?, ?>) {
                visitEmbeddings(value, imagesDir, counter);
            }
        }
    }

    private static String extensionFor(String mime) {
        String lower = mime.toLowerCase(Locale.ROOT);
        if (lower.contains("jpeg") || lower.contains("jpg")) {
            return "jpg";
        }
        if (lower.contains("webp")) {
            return "webp";
        }
        return "png";
    }

    private static Object toMutable(Object value) {
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(toMutable(item));
            }
            return copy;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(String.valueOf(entry.getKey()), toMutable(entry.getValue()));
            }
            return copy;
        }
        return value;
    }

    /** Adds {@code result.failure_summary} (a one-line "what is missing") next to every {@code error_message}. */
    @SuppressWarnings("unchecked")
    static void addFailureSummaries(Object node) {
        if (node instanceof List<?> list) {
            list.forEach(ModernHtmlReportGenerator::addFailureSummaries);
        } else if (node instanceof Map<?, ?> raw) {
            Map<Object, Object> map = (Map<Object, Object>) raw;
            Object error = map.get("error_message");
            if (error instanceof String text && !text.isBlank() && !map.containsKey("failure_summary")) {
                map.put("failure_summary", FailureExplainer.explainText(text));
                map.put("diagnosis", diagnosisMap(text));
            }
            new java.util.ArrayList<>(map.values()).forEach(ModernHtmlReportGenerator::addFailureSummaries);
        }
    }

    static Map<String, Object> diagnosisMap(String errorText) {
        var d = com.centroid.testautomation.core.ai.FailureAnalyst.analyse(errorText);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("category", d.category().name());
        m.put("code", d.code());
        m.put("summary", d.summary());
        m.put("healing", d.healing());
        m.put("autoHealable", d.autoHealable());
        m.put("confidence", d.confidence().name());
        m.put("source", d.source());
        return m;
    }

    /** Feature names of the run, used to name it in the history list. */
    static String testNames(Object parsed) {
        List<String> names = new ArrayList<>();
        if (parsed instanceof List<?> features) {
            for (Object f : features) {
                if (f instanceof Map<?, ?> feature && feature.get("name") != null) {
                    names.add(String.valueOf(feature.get("name")).trim());
                }
            }
        }
        return String.join(", ", names).replaceAll("[\\r\\n]+", " ");
    }

    static boolean hasFailures(Object parsed) {
        if (!(parsed instanceof List<?> features)) {
            return false;
        }
        for (Object featureObj : features) {
            if (!(featureObj instanceof Map<?, ?> feature)) {
                continue;
            }
            Object elementsObj = feature.get("elements");
            if (!(elementsObj instanceof List<?> elements)) {
                continue;
            }
            for (Object scenarioObj : elements) {
                if (!(scenarioObj instanceof Map<?, ?> scenario)) {
                    continue;
                }
                if (anyNonPassing(scenario.get("before"))
                        || anyNonPassing(scenario.get("steps"))
                        || anyNonPassing(scenario.get("after"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean anyNonPassing(Object listObj) {
        if (!(listObj instanceof List<?> items)) {
            return false;
        }
        for (Object itemObj : items) {
            if (!(itemObj instanceof Map<?, ?> item)) {
                continue;
            }
            Object resultObj = item.get("result");
            if (!(resultObj instanceof Map<?, ?> result)) {
                continue;
            }
            Object statusObj = result.get("status");
            if (statusObj != null && List.of("failed", "undefined", "pending", "ambiguous").contains(statusObj.toString())) {
                return true;
            }
        }
        return false;
    }

    private static void copyStylesheet(Path outputDir) throws IOException {
        try (InputStream in = ModernHtmlReportGenerator.class.getClassLoader().getResourceAsStream(STYLESHEET)) {
            if (in != null) {
                Files.write(outputDir.resolve("report.css"), in.readAllBytes());
            }
        }
    }

    private static String loadTemplate() throws IOException {
        try (InputStream in = ModernHtmlReportGenerator.class.getClassLoader().getResourceAsStream(TEMPLATE)) {
            if (in == null) {
                throw new IllegalStateException("Report template not found on classpath: " + TEMPLATE);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String nextArg(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }
}
