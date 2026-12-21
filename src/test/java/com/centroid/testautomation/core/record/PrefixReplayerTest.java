package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class PrefixReplayerTest {

    private static RecordedEvent click(long ts, String label) {
        return new RecordedEvent(ts, RecordedEvent.OAF, "CLICK", "LINK", "Home", label, "", "link:" + label);
    }

    private static final List<RecordedEvent> EVENTS = List.of(click(1, "A"), click(2, "B"), click(3, "C"), click(4, "D"));

    @Test
    void prefixIsTheStepsBeforeTheRangeOnly() {
        List<Action> prefix = PrefixReplayer.prefix(EVENTS, Rerecord.parse("3-4"));
        assertEquals(List.of("A", "B"), prefix.stream().map(Action::label).toList());
    }

    @Test
    void rangeStartingAtStepOneHasNothingToReplay() {
        assertTrue(PrefixReplayer.prefix(EVENTS, Rerecord.parse("1-2")).isEmpty());
    }

    @Test
    void aLogicStepBeforeTheRangeBlocksTheReplay() {
        List<Action> withLogic = List.of(new Action(Action.Type.LOGIC, "OAF", "", "", "And exit", "", false));
        assertEquals("And exit", PrefixReplayer.firstUnreplayable(withLogic).trim().split("   ")[0]);
        assertEquals(null, PrefixReplayer.firstUnreplayable(PrefixReplayer.prefix(EVENTS, Rerecord.parse("3"))));
    }
}
