package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class FlowGraphTest {

    private static RecordingAnalyzer.Step step(Action a, int i) {
        return new RecordingAnalyzer.Step(a, i, i);
    }

    @Test
    void groupsScreensAndSplitsOnCondition() {
        var steps = List.of(
                step(new Action(Action.Type.LOGIN, "OAF", "Login", "", "", "", false), 0),
                step(new Action(Action.Type.SELECT, "OAF", "Home", "Items", "", "", false), 1),
                step(new Action(Action.Type.SELECT, "OAF", "Home", "Master Items", "", "", false), 2),
                step(new Action(Action.Type.LOGIC, "", "Home", "", "the user skips the rest of the item if \"{item}\" is empty", "", false), 3),
                step(new Action(Action.Type.ENTER, "OAF", "Search", "Item", "A1", "", false), 4));
        FlowGraph g = FlowGraph.from(steps);
        // start, login, home, decision, skip end, search, end
        assertEquals(List.of("start", "screen", "screen", "decision", "end", "screen", "end"),
                g.nodes().stream().map(FlowGraph.Node::kind).toList());
        assertEquals(2, g.nodes().get(2).steps().size());
        assertTrue(g.edges().stream().anyMatch(e -> e.label().equals("Yes")));
        assertTrue(g.edges().stream().anyMatch(e -> e.label().equals("No")));
        assertTrue(g.toMermaid().startsWith("flowchart TD"));
    }
}
