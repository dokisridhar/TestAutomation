package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.record.StepAdvisor.Suggestion;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AiStepAdvisorTest {

    @Test
    void onlyKnownOperationsOnRealStepsAreKept() {
        String answer = "{\"suggestions\":[{\"step\":2,\"op\":\"check-after\",\"reason\":\"LOV\"},"
                + "{\"step\":3,\"op\":\"rename\",\"reason\":\"no\"},{\"step\":99,\"op\":\"check-after\",\"reason\":\"no\"},"
                + "{\"step\":1,\"op\":\"type-after\",\"reason\":\"pasted\"},{\"step\":2,\"op\":\"check-after\",\"reason\":\"dup\"}]}";
        List<Suggestion> out = AiStepAdvisor.parse(answer, 5, List.of());
        assertEquals(List.of("check-after:2", "type-after:1"), out.stream().map(Suggestion::id).toList());
        assertEquals("ai", out.get(0).source());
    }

    @Test
    void garbageAndKnownSuggestionsGiveNothing() {
        assertEquals(0, AiStepAdvisor.parse("not json", 5, List.of()).size());
        Suggestion known = new Suggestion("check-after:2", "rule", 2, "check-after", "t", "r", "");
        assertEquals(0, AiStepAdvisor.parse("{\"suggestions\":[{\"step\":2,\"op\":\"check-after\",\"reason\":\"x\"}]}", 5, List.of(known)).size());
    }

    @Test
    void checkNextToARuleCheckIsADuplicate() {
        Suggestion rule = new Suggestion("check-after:16", "rule", 16, "check-after", "t", "r", "");
        String answer = "{\"suggestions\":[{\"step\":15,\"op\":\"check-after\",\"reason\":\"x\"},"
                + "{\"step\":39,\"op\":\"check-after\",\"reason\":\"y\"}]}";
        assertEquals(List.of("check-after:39"), AiStepAdvisor.parse(answer, 40, List.of(rule)).stream().map(Suggestion::id).toList());
    }

    @Test
    void promptListsWhatIsAlreadySuggested() {
        String[] seen = new String[1];
        AiStepAdvisor advisor = new AiStepAdvisor(p -> {
            seen[0] = p;
            return java.util.Optional.of("{\"suggestions\":[]}");
        });
        Suggestion rule = new Suggestion("check-after:16", "rule", 16, "check-after", "t", "r", "");
        advisor.advise(List.of(), List.of(rule));
        org.junit.jupiter.api.Assertions.assertTrue(seen[0].contains("check-after after step 16"));
    }

    @Test
    void captureSuggestionAsksForAName() {
        List<Suggestion> out = AiStepAdvisor.parse("{\"suggestions\":[{\"step\":3,\"op\":\"capture-after\",\"reason\":\"doc number\"}]}", 5, List.of());
        assertEquals("capture-after:3", out.get(0).id());
        org.junit.jupiter.api.Assertions.assertTrue(out.get(0).prompt().contains("Name"));
    }

    @Test
    void summaryIsAskedFirstAndPassedToTheSecondPrompt() {
        String[] second = new String[1];
        AiStepAdvisor advisor = new AiStepAdvisor(p -> {
            second[0] = p;
            return java.util.Optional.of("{\"suggestions\":[{\"step\":1,\"op\":\"delete\",\"reason\":\"dup\"}]}");
        }, p -> java.util.Optional.of("{\"goal\":\"Create a requisition\",\"phases\":[{\"from\":1,\"to\":2,\"what\":\"enter\"}]}"));
        var r = advisor.adviseWithSummary(List.of(), List.of());
        org.junit.jupiter.api.Assertions.assertTrue(r.summary().contains("Goal: Create a requisition"));
        org.junit.jupiter.api.Assertions.assertTrue(second[0].contains("Summary of the flow"));
    }

    @Test
    void failedSummaryStillAllowsSuggestions() {
        AiStepAdvisor advisor = new AiStepAdvisor(p -> java.util.Optional.of("{\"suggestions\":[]}"), p -> java.util.Optional.empty());
        assertEquals("", advisor.adviseWithSummary(List.of(), List.of()).summary());
    }
}
