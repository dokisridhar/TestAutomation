package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.learn.FailureDiagnoser;
import com.centroid.testautomation.core.learn.FailureDiagnoser.Category;
import com.centroid.testautomation.core.report.SecretMasker;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailureAnalystTest {

    @Test
    void catalogClassifiesEbsMessages() {
        var noRows = FailureDiagnoser.diagnoseText("FormsApplicationErrorException: FRM-40350: Query caused no records");
        assertEquals(Category.TEST_DATA, noRows.category());
        assertEquals("FRM-40350", noRows.code());
        assertFalse(noRows.autoHealable());

        assertEquals(Category.PROBABLE_DEFECT,
                FailureDiagnoser.diagnoseText("FRM-40735: WHEN-VALIDATE-ITEM trigger raised unhandled exception").category());
        assertEquals(Category.ENVIRONMENT, FailureDiagnoser.diagnoseText("ORA-12541: TNS:no listener").category());
        assertEquals(Category.APPLICATION_ERROR, FailureDiagnoser.diagnoseText("APP-PO-14094 something").category());
        var drift = FailureDiagnoser.diagnoseText("org.openqa.selenium.NoSuchElementException: no such element");
        assertEquals(Category.LOCATOR_DRIFT, drift.category());
        assertTrue(drift.autoHealable());
        assertEquals(Category.PROBABLE_DEFECT,
                FailureDiagnoser.diagnoseText("java.lang.AssertionError: expected:<Approved> but was:<Rejected>").category());
    }

    @Test
    void promptIsMaskedAndLlmAnswerIsOnlyASuggestion() {
        SecretMasker.register("S3cretPwd!");
        List<String> prompts = new ArrayList<>();
        var analyst = new FailureAnalyst(p -> {
            prompts.add(p);
            return Optional.of("{\"category\":\"locator_drift\",\"summary\":\"Button moved.\",\"healing\":\"Use Alt+S.\"}");
        }, "ollama:gpt-oss:20b", 5);

        var d = analyst.analyseText("weird failure while typing S3cretPwd!");

        assertFalse(prompts.get(0).contains("S3cretPwd!"));
        assertEquals(Category.LOCATOR_DRIFT, d.category());
        assertEquals("ollama:gpt-oss:20b", d.source());
        assertFalse(d.autoHealable());
    }

    @Test
    void fallsBackToRulesOnBadAnswerOutageOrConfidentRule() {
        List<String> prompts = new ArrayList<>();
        var garbage = new FailureAnalyst(p -> {
            prompts.add(p);
            return Optional.of("not json");
        }, "m", 5);
        assertEquals("rules", garbage.analyseText("weird failure").source());

        var down = new FailureAnalyst(p -> Optional.empty(), "m", 5);
        assertEquals("rules", down.analyseText("weird failure").source());

        garbage.analyseText("FRM-40350 no records");
        assertEquals(1, prompts.size(), "high-confidence catalog hits must not call the LLM");

        var capped = new FailureAnalyst(p -> {
            prompts.add(p);
            return Optional.empty();
        }, "m", 0);
        capped.analyseText("another failure");
        assertEquals(1, prompts.size(), "ai.max.calls caps LLM calls");
    }

    @Test
    void ollamaUrlMustBeLoopbackAndResponseIsParsed() {
        assertTrue(AiSettings.isLoopback(URI.create("http://localhost:11434")));
        assertTrue(AiSettings.isLoopback(URI.create("http://127.0.0.1:11434")));
        assertFalse(AiSettings.isLoopback(URI.create("http://ollama.example.com:11434")));
        assertFalse(AiSettings.isLoopback(URI.create("http://10.0.0.5:11434")));

        assertEquals(Optional.of("{\"a\":1}"),
                OllamaClient.extractContent("{\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"a\\\":1}\"},\"done\":true}"));
        assertEquals(Optional.empty(), OllamaClient.extractContent("{\"error\":\"model not found\"}"));
        assertEquals(Optional.empty(), OllamaClient.extractContent("<html>"));

        assertEquals(List.of("gemma4:latest", "gpt-oss:latest"), OllamaClient.parseModels(
                "{\"models\":[{\"name\":\"gpt-oss:latest\"},{\"name\":\"gemma4:latest\"},{\"size\":1}]}"));
        assertEquals(List.of(), OllamaClient.parseModels("oops"));
    }
}
