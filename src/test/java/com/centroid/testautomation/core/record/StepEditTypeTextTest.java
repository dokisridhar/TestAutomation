package com.centroid.testautomation.core.record;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StepEditTypeTextTest {

    private static final RecordedEvent CLICK = new RecordedEvent(1, "FORMS", "CLICK", "LIST", "Requisitions - [New]", "Item", "", "");

    @Test
    void typedValueUsesTheFieldOfTheStepWhenNoneIsGiven() {
        RecordedEvent e = StepEdit.textEvent(CLICK, "Item", "|AS54888", 5);
        assertEquals("CHANGE", e.type());
        assertEquals("Item", e.label());
        assertEquals("AS54888", e.value());
        assertEquals("Requisitions - [New]", e.window());
    }

    @Test
    void explicitFieldWinsAndValueMayContainABar() {
        RecordedEvent e = StepEdit.textEvent(CLICK, "Item", "Description|a|b", 5);
        assertEquals("Description", e.label());
        assertEquals("a|b", e.value());
    }

    @Test
    void secretFieldsAndBadValuesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> StepEdit.textEvent(CLICK, "Item", "Password|x", 5));
        assertThrows(IllegalArgumentException.class, () -> StepEdit.textEvent(CLICK, "Item", "Item|say \"hi\"", 5));
        assertThrows(IllegalArgumentException.class, () -> StepEdit.textEvent(CLICK, "", "|x", 5));
        assertThrows(IllegalArgumentException.class, () -> StepEdit.textEvent(CLICK, "Item", "Item|", 5));
    }

    @Test
    void typeAfterAddsAnEnterStepAfterTheClick() {
        List<RecordedEvent> out = StepEdit.apply(List.of(CLICK), StepEdit.Op.INSERT_TEXT_AFTER, Rerecord.parse("1"), "|AS54888");
        assertEquals(2, out.size());
        assertEquals("CHANGE", out.get(1).type());
        List<RecordingAnalyzer.Step> steps = RecordingAnalyzer.steps(out);
        assertEquals(Action.Type.ENTER, steps.get(steps.size() - 1).action().type());
        assertEquals("AS54888", steps.get(steps.size() - 1).action().value());
    }

    @Test
    void typeReplaceSwapsTheClickForTheTypedValue() {
        RecordedEvent other = new RecordedEvent(2, "FORMS", "KEY", "", "Requisitions - [New]", "", "Tab", "");
        List<RecordedEvent> out = StepEdit.apply(List.of(CLICK, other), StepEdit.Op.REPLACE_WITH_TEXT, Rerecord.parse("1"), "|AS54888");
        assertEquals("CHANGE", out.get(0).type());
        assertEquals(2, out.size());
    }

    @Test
    void duplicateBelowAndAboveCopyTheStepAndKeepTimeOrder() {
        RecordedEvent key = new RecordedEvent(2000, "FORMS", "KEY", "", "Requisitions - [New]", "", "Tab", "");
        for (StepEdit.Op op : new StepEdit.Op[] {StepEdit.Op.DUPLICATE_BELOW, StepEdit.Op.DUPLICATE_ABOVE}) {
            List<RecordedEvent> out = StepEdit.apply(List.of(CLICK, key), op, Rerecord.parse("2"), "");
            assertEquals(3, out.size());
            assertEquals("Tab", out.get(op == StepEdit.Op.DUPLICATE_BELOW ? 2 : 1).value());
            for (int i = 1; i < out.size(); i++) {
                org.junit.jupiter.api.Assertions.assertTrue(out.get(i).ts() > out.get(i - 1).ts());
            }
        }
    }

    @Test
    void aSecretStepCannotBeDuplicated() {
        RecordedEvent secret = new RecordedEvent(1, "FORMS", "CHAR", "FIELD", "Login", "Password", "*", "");
        assertThrows(IllegalArgumentException.class,
                () -> StepEdit.apply(List.of(secret), StepEdit.Op.DUPLICATE_BELOW, Rerecord.parse("1"), ""));
    }
}
