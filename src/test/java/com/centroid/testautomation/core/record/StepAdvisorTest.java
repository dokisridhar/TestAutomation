package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.record.StepAdvisor.Change;
import com.centroid.testautomation.core.record.StepAdvisor.Suggestion;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StepAdvisorTest {

    private static final String W = "Requisitions - [New]";

    private static List<RecordedEvent> pastedItemRecording() {
        List<RecordedEvent> e = new ArrayList<>();
        e.add(new RecordedEvent(1000, "FORMS", "CLICK", "LIST", W, "ItemList of Values", "", ""));
        for (int i = 0; i < 3; i++) {
            e.add(new RecordedEvent(2000 + i * 1000, "FORMS", "KEY", "", W, "", "Tab", ""));
        }
        e.add(new RecordedEvent(9000, "FORMS", "KEY", "", W, "", "Ctrl+S", ""));
        return e;
    }

    @Test
    void findsAClickedListFieldWithNoValueAndMissingChecks() {
        List<Suggestion> s = StepAdvisor.advise(pastedItemRecording());
        assertTrue(s.stream().anyMatch(x -> x.op().equals("type-after") && x.step() == 1 && !x.prompt().isBlank()));
        assertTrue(s.stream().anyMatch(x -> x.op().equals("check-after") && x.step() == 2));
        assertTrue(s.stream().anyMatch(x -> x.op().equals("check-after") && x.step() == 5), "after Save");
    }

    @Test
    void previewShowsOnlyTheAddedLinesAndChangesNothing() {
        List<RecordedEvent> before = pastedItemRecording();
        var lines = StepAdvisor.preview(before, List.of(new Change(1, "type-after", "AS54888")));
        assertTrue(lines.stream().anyMatch(l -> l.kind().equals("add") && l.text().contains("AS54888")));
        assertTrue(lines.stream().noneMatch(l -> l.kind().equals("del")));
        assertEquals(5, before.size());
    }

    @Test
    void applyingBothChangesKeepsTheOrderAndTheSuggestionGoesAway() {
        List<RecordedEvent> before = pastedItemRecording();
        List<RecordedEvent> after = StepAdvisor.apply(before, List.of(new Change(1, "type-after", "AS54888"), new Change(2, "check-after", "")));
        List<String> text = RecordingAnalyzer.steps(Recording.sorted(after)).stream().map(s -> Rerecord.describe(s.action())).toList();
        assertTrue(text.get(1).contains("AS54888"), text.toString());
        assertTrue(text.get(3).contains("status bar should show no error"), text.toString());
        assertTrue(StepAdvisor.advise(after).stream().noneMatch(x -> x.op().equals("check-after") && x.step() == 4),
                "a check that is already there is not suggested again");
    }

    @Test
    void aValueIsRequiredAndUnknownOperationsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> StepAdvisor.apply(pastedItemRecording(), List.of(new Change(1, "type-after", " "))));
        assertThrows(IllegalArgumentException.class, () -> StepAdvisor.apply(pastedItemRecording(), List.of(new Change(1, "rename", ""))));
    }
}
