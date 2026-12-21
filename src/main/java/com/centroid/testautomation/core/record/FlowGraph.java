package com.centroid.testautomation.core.record;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A node-to-node view of a recording: consecutive steps on the same screen become one node, a skip or stop condition
 * becomes a decision with yes/no branches. Built from the same steps the feature file is generated from, so the flow
 * and the test cannot drift apart. Pure logic: no browser, no Forms.
 *
 * @param nodes in flow order (start first)
 * @param edges the arrows between nodes
 */
public record FlowGraph(List<Node> nodes, List<Edge> edges) {

    /** kind is start, screen, decision or end; steps are the readable step texts; from/to are 1-based step numbers (0 = none). */
    public record Node(String id, String kind, String title, String subtitle, List<String> steps, int from, int to) {
    }

    public record Edge(String from, String to, String label) {
    }

    private static final Pattern CONDITION = Pattern.compile(
            "the user (skips the rest of the item|stops the scenario) if \"([^\"]*)\" (is empty|is not empty|equals|does not equal|contains|does not contain)(?: \"([^\"]*)\")?");

    public static FlowGraph from(List<RecordingAnalyzer.Step> steps) {
        List<Node> nodes = new ArrayList<>();
        List<Edge> edges = new ArrayList<>();
        nodes.add(new Node("n0", "start", "Start", "", List.of(), 0, 0));
        String previous = "n0";
        String pendingLabel = "";
        int counter = 1;

        // The screen node being filled
        String screenKey = null;
        String screenId = null;
        String screenTitle = "";
        String screenSub = "";
        List<String> screenSteps = new ArrayList<>();
        int screenFrom = 0;
        int screenTo = 0;

        for (int i = 0; i < steps.size(); i++) {
            Action a = steps.get(i).action();
            int number = i + 1;
            Matcher c = a.type() == Action.Type.LOGIC ? CONDITION.matcher(a.value()) : null;
            boolean decision = c != null && c.find();
            String key = a.type() == Action.Type.LOGIN ? "login" : a.source() + "|" + a.window();
            if (!decision && key.equals(screenKey)) {
                screenSteps.add(Rerecord.describe(a));
                screenTo = number;
                continue;
            }
            // Close the open screen node, then start the next node
            if (screenKey != null) {
                nodes.add(new Node(screenId, "screen", screenTitle, screenSub, List.copyOf(screenSteps), screenFrom, screenTo));
                edges.add(new Edge(previous, screenId, pendingLabel));
                previous = screenId;
                pendingLabel = "";
                screenKey = null;
            }
            if (decision) {
                boolean skip = c.group(1).startsWith("skips");
                String id = "n" + counter++;
                String operand = c.group(4) == null ? "" : " \"" + c.group(4) + "\"";
                nodes.add(new Node(id, "decision", c.group(2) + " " + c.group(3) + operand + "?", "", List.of(a.value()), number, number));
                edges.add(new Edge(previous, id, pendingLabel));
                String endId = "n" + counter++;
                nodes.add(new Node(endId, "end", skip ? "Skip rest of item" : "Stop scenario", skip ? "item skipped" : "scenario stopped", List.of(), 0, 0));
                edges.add(new Edge(id, endId, "Yes"));
                previous = id;
                pendingLabel = "No";
                continue;
            }
            screenKey = key;
            screenId = "n" + counter++;
            boolean login = a.type() == Action.Type.LOGIN;
            screenTitle = login ? "Log in" : a.window().isBlank() ? "Screen" : a.window();
            screenSub = login ? "" : a.isForms() ? "Oracle Forms" : "Web page";
            screenSteps = new ArrayList<>();
            screenSteps.add(Rerecord.describe(a));
            screenFrom = number;
            screenTo = number;
        }
        if (screenKey != null) {
            nodes.add(new Node(screenId, "screen", screenTitle, screenSub, List.copyOf(screenSteps), screenFrom, screenTo));
            edges.add(new Edge(previous, screenId, pendingLabel));
            previous = screenId;
            pendingLabel = "";
        }
        String endId = "n" + counter;
        nodes.add(new Node(endId, "end", "End", "", List.of(), 0, 0));
        edges.add(new Edge(previous, endId, pendingLabel));
        return new FlowGraph(nodes, edges);
    }

    /** The graph as plain maps, ready for JSON. */
    public Map<String, Object> toMap() {
        List<Map<String, Object>> n = new ArrayList<>();
        for (Node node : nodes) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", node.id());
            m.put("kind", node.kind());
            m.put("title", node.title());
            m.put("subtitle", node.subtitle());
            m.put("steps", node.steps());
            m.put("from", node.from());
            m.put("to", node.to());
            n.add(m);
        }
        List<Map<String, Object>> e = new ArrayList<>();
        for (Edge edge : edges) {
            e.add(Map.of("from", edge.from(), "to", edge.to(), "label", edge.label()));
        }
        return Map.of("nodes", n, "edges", e);
    }

    /** The same graph as Mermaid text, to paste into docs or a pull request. */
    public String toMermaid() {
        StringBuilder s = new StringBuilder("flowchart TD\n");
        for (Node n : nodes) {
            String label = n.title().replace("\"", "'") + (n.steps().isEmpty() || "decision".equals(n.kind()) ? "" : "<br/>" + n.steps().size() + " steps");
            s.append("    ").append(n.id()).append(switch (n.kind()) {
                case "decision" -> "{\"" + label + "\"}";
                case "start", "end" -> "([\"" + label + "\"])";
                default -> "[\"" + label + "\"]";
            }).append('\n');
        }
        for (Edge e : edges) {
            s.append("    ").append(e.from()).append(e.label().isEmpty() ? " --> " : " -->|" + e.label() + "| ").append(e.to()).append('\n');
        }
        return s.toString();
    }
}
