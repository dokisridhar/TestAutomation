package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.learn.FailureDiagnoser;
import com.centroid.testautomation.core.learn.FailureDiagnoser.Category;
import com.centroid.testautomation.core.learn.FailureDiagnoser.Confidence;
import com.centroid.testautomation.core.learn.FailureDiagnoser.Diagnosis;
import com.centroid.testautomation.core.report.SecretMasker;
import com.centroid.testautomation.core.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Healing analysis: rule-based first, then, only if {@code ai.enabled=true} and the rules are not confident, a local
 * LLM explanation. LLM output is a suggestion: it is never auto-healable and never changes an assertion. If the AI provider is
 * off, unreachable or answers nonsense, the rule-based diagnosis is returned unchanged.
 */
public final class FailureAnalyst {

    private static final Logger LOG = LoggerFactory.getLogger(FailureAnalyst.class);
    private static final int MAX_INPUT = 4000;
    static final String SYSTEM_PROMPT = """
            You are an Oracle E-Business Suite R12.2 test-failure analyst. Classify the failure and suggest a fix. \
            Reply with JSON only: {"category": one of LOCATOR_DRIFT|APPLICATION_ERROR|TEST_DATA|ENVIRONMENT|\
            PROBABLE_DEFECT|UNKNOWN, "summary": one sentence, "healing": one or two sentences}.""";

    private static volatile FailureAnalyst instance;

    private final Function<String, Optional<String>> llm;
    private final String model;
    private final int maxCalls;
    private final AtomicInteger calls = new AtomicInteger();
    private final Map<String, Diagnosis> cache = new ConcurrentHashMap<>();

    FailureAnalyst(Function<String, Optional<String>> llm, String model, int maxCalls) {
        this.llm = llm;
        this.model = model;
        this.maxCalls = maxCalls;
    }

    public static Diagnosis analyse(String errorText) {
        return get().analyseText(errorText);
    }

    private static FailureAnalyst get() {
        if (instance == null) {
            synchronized (FailureAnalyst.class) {
                if (instance == null) {
                    instance = create();
                }
            }
        }
        return instance;
    }

    private static FailureAnalyst create() {
        try {
            Optional<ChatJson> chosen = AiProviders.text();
            if (chosen.isEmpty()) {
                return new FailureAnalyst(null, "", 0);
            }
            ChatJson client = chosen.get();
            LOG.info("Healing analysis may use {}", client.label());
            String source = client instanceof CopilotChatClient cp ? "copilot:" + cp.model() : "ollama:" + AiSettings.fromConfig().model();
            return new FailureAnalyst(p -> client.chatJson(SYSTEM_PROMPT, p), source,
                    Math.max(0, com.centroid.testautomation.core.config.ConfigManager.getInstance().getInt("ai.max.calls", 10)));
        } catch (RuntimeException e) {
            LOG.warn("AI disabled for healing analysis: {}", e.getMessage());
            return new FailureAnalyst(null, "", 0);
        }
    }

    Diagnosis analyseText(String errorText) {
        Diagnosis base = FailureDiagnoser.diagnoseText(errorText);
        if (llm == null || base.confidence() == Confidence.HIGH) {
            return base;
        }
        return cache.computeIfAbsent(prompt(errorText), p -> {
            if (calls.incrementAndGet() > maxCalls) {
                return base;
            }
            Optional<Diagnosis> answer = llm.apply(p).flatMap(a -> parse(a, base));
            if (answer.isEmpty()) {
                LOG.debug("{} gave no usable answer; using rule-based diagnosis", AiProviders.displayName());
            }
            return answer.orElse(base);
        });
    }

    static String prompt(String errorText) {
        String masked = SecretMasker.mask(errorText == null ? "" : errorText);
        return masked.length() > MAX_INPUT ? masked.substring(0, MAX_INPUT) : masked;
    }

    Optional<Diagnosis> parse(String answer, Diagnosis base) {
        try {
            if (!(new Json().toType(answer, Object.class) instanceof Map<?, ?> m)) {
                return Optional.empty();
            }
            Category category = Category.valueOf(String.valueOf(m.get("category")).strip().toUpperCase(Locale.ROOT));
            String summary = clean(m.get("summary"));
            String healing = clean(m.get("healing"));
            if (summary.isEmpty() || healing.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new Diagnosis(category, base.code(), summary, healing, false, Confidence.LOW,
                    model));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static String clean(Object value) {
        if (!(value instanceof String s)) {
            return "";
        }
        String one = SecretMasker.mask(s).replaceAll("\\s+", " ").strip();
        return one.length() > 400 ? one.substring(0, 400) + "..." : one;
    }
}
