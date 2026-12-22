package com.centroid.testautomation.core.ai;

import com.centroid.testautomation.core.Json;
import com.centroid.testautomation.core.record.Action;
import com.centroid.testautomation.core.record.Rerecord;
import com.centroid.testautomation.core.record.StepAdvisor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Optional extra suggestions from the AI model (Ollama on loopback, or GitHub Copilot; off unless {@code ai.enabled=true}). The model
 * sees the step list with secrets already masked, may only use the operations in {@link StepAdvisor#OPS}, and its
 * answers are checked: anything else is dropped. Every suggestion still needs the user's approval after a preview.
 */
public final class AiStepAdvisor {

    static final String SYSTEM = String.join("\n",
            "You review a recorded Oracle E-Business Suite R12.2 test and point out steps that are missing.",
            "",
            "CONTEXT",
            "- The recording becomes a Cucumber (Gherkin) feature file: every numbered step below is one Given/When/Then line. "
                    + "Steps are either Oracle Forms steps (a Java applet, driven by screen position and keys) or OAF web page steps (a browser).",
            "- You never write step text. You only choose an operation and a step number; the tool writes the exact Gherkin line "
                    + "from a fixed list of existing step definitions, so a suggestion can never be an invalid step.",
            "- A suggestion adds exactly one new step right after step N. It never edits, moves or deletes an existing step, "
                    + "and the user must preview and accept it.",
            "",
            "VARIABLES AND DATA",
            "- Values in braces are variables: {name} is a value captured earlier in the run, {today+1} is a date, {req+1} is arithmetic on a captured value. "
                    + "Steps are data driven, so a braced value stands for different data on each run. Never replace one with a literal.",
            "- A value shown as (secret) is hidden on purpose. Never ask for it, guess it or repeat it.",
            "- Captured names can be used by later conditions, for example stop the scenario if \"{msg.severity}\" equals \"ERROR\".",
            "- Forms steps type into a field and press keys (Tab, Ctrl+S, F9 for a list of values). A list of values (LOV) rejects "
                    + "a wrong value with a message in the status bar (FRM-, APP-, ORA-, or no records found).",
            "- Web steps click, type and choose on OAF pages. Errors show as an Error box or an APP-/ORA- message in the page text.",
            "",
            "OPERATIONS (use no others)",
            "- check-after: after step N, stop the run if an error is showing (Forms status bar for a Forms step, the page for a web step). "
                    + "Use it after a value that must be accepted (a list of values, a date, a quantity), after Save, Apply, Submit, Approve or "
                    + "Next, and after an action that creates a document.",
            "- type-after: a value was probably entered but not recorded after step N (a field is clicked and Tab is pressed straight away).",
            "- delete: step N is dead or irrelevant to the goal in the summary: a click or entry recorded twice, a click that changes "
                    + "nothing, a value typed and then typed again, a screen opened and closed with nothing done. Never delete login, navigation, "
                    + "Save, or a step that enters or chooses a value the flow needs. When unsure, do not suggest it.",
            "- capture-after: after step N, keep the status bar or page message under a name so later steps can test it or report it. "
                    + "Use it after Save or after an action that returns a document number or a confirmation.",
            "",
            "RULES",
            "- Suggest only what is clearly missing or dead; none is fine. Never invent a value or a name.",
            "- You are also given the checks that already exist or are already suggested: never repeat them or suggest a step next to them.",
            "- One check-after per value or action. A value that is typed, accepted with Tab and checked counts once: do not also check the "
                    + "steps just before or after it (within 2 steps of an existing, suggested or your own check-after).",
            "- Do not suggest check-after after merely opening a list of values or clicking a field. Check after the step that submits or accepts the value.",
            "- At most one suggestion per step and operation. Prefer fewer, well-placed suggestions over covering every step.",
            "- Give one short, specific reason that names the field or action.",
            "Answer with JSON only: {\"suggestions\":[{\"step\":<number>,\"op\":\"check-after\" or \"type-after\" or \"capture-after\" or \"delete\",\"reason\":\"<one sentence>\"}]}. "
                    + "Base every suggestion on the summary of the flow you are given.");

    static final String SUMMARY_SYSTEM = String.join("\n",
            "You read recorded Oracle E-Business Suite R12.2 test steps (a Cucumber feature: Oracle Forms steps and OAF web steps).",
            "Describe what the recording does so a reviewer can find gaps later. Do not suggest anything yet.",
            "Values in braces such as {name} or {today+1} are variables; (secret) is a hidden value.",
            "Answer with JSON only: {\"goal\":\"<one sentence: the business task>\",\"phases\":[{\"from\":<step>,\"to\":<step>,\"what\":\"<short>\"}],"
                    + "\"values_to_be_accepted\":[<step numbers where a value must be accepted, such as a list of values>],"
                    + "\"creates_or_saves\":[<step numbers that save or create a record or document>]}.");

    /** What the model understood of the flow, and what it suggests. */
    public record Result(String summary, List<StepAdvisor.Suggestion> suggestions) {
    }

    private final Function<String, Optional<String>> model;
    private final Function<String, Optional<String>> summarizer;

    AiStepAdvisor(Function<String, Optional<String>> model) {
        this(model, p -> Optional.empty());
    }

    AiStepAdvisor(Function<String, Optional<String>> model, Function<String, Optional<String>> summarizer) {
        this.model = model;
        this.summarizer = summarizer;
    }

    private String label = "Ollama";
    private boolean cloud;

    /** Where the questions go, for the page: "Ollama (gpt-oss)" or "GitHub Copilot (..., cloud)". */
    public String label() {
        return label;
    }

    /** True when the steps leave this machine (GitHub Copilot). */
    public boolean isCloud() {
        return cloud;
    }

    /**
     * @return a working advisor, or empty when AI is off
     * @throws IllegalArgumentException for an unusable setting (a non-loopback Ollama URL)
     */
    public static Optional<AiStepAdvisor> fromConfig() {
        Optional<ChatJson> chosen = AiProviders.text();
        if (chosen.isEmpty()) {
            return Optional.empty();
        }
        ChatJson client = chosen.get();
        AiStepAdvisor advisor = new AiStepAdvisor(prompt -> client.chatJson(SYSTEM, prompt), prompt -> client.chatJson(SUMMARY_SYSTEM, prompt));
        advisor.label = client.label();
        advisor.cloud = client instanceof CopilotChatClient;
        return Optional.of(advisor);
    }

    public List<StepAdvisor.Suggestion> advise(List<Action> steps, List<StepAdvisor.Suggestion> alreadyKnown) {
        return adviseWithSummary(steps, alreadyKnown).suggestions();
    }

    /**
     * Two passes: first the model describes the flow, then it is asked for suggestions with that description in front
     * of it. If the first pass gives nothing usable, the second still runs on the steps alone.
     */
    public Result adviseWithSummary(List<Action> steps, List<StepAdvisor.Suggestion> alreadyKnown) {
        String stepText = stepList(steps);
        String summary = summarizer.apply(stepText).map(AiStepAdvisor::readSummary).orElse("");
        StringBuilder prompt = new StringBuilder();
        if (!summary.isBlank()) {
            prompt.append("Summary of the flow (from the first pass):\n").append(summary).append("\n\n");
        }
        prompt.append(stepText);
        if (!alreadyKnown.isEmpty()) {
            prompt.append("\nAlready suggested (do not repeat):\n");
            for (StepAdvisor.Suggestion k : alreadyKnown) {
                prompt.append("- ").append(k.op()).append(" after step ").append(k.step()).append('\n');
            }
        }
        return new Result(summary, model.apply(prompt.toString()).map(a -> parse(a, steps.size(), alreadyKnown)).orElse(List.of()));
    }

    private static String stepList(List<Action> steps) {
        StringBuilder prompt = new StringBuilder("Steps (each tagged Forms or Web):\n");
        for (int i = 0; i < steps.size(); i++) {
            Action a = steps.get(i);
            prompt.append(i + 1).append(". [").append(a.isForms() ? "Forms" : "Web").append("] ")
                    .append(a.type() == Action.Type.LOGIC ? "Existing step: " + a.value() : Rerecord.describe(a)).append('\n');
        }
        return prompt.toString();
    }

    /** The model's description as plain lines; blank when the answer is not usable. Shown to the user as well. */
    @SuppressWarnings("unchecked")
    static String readSummary(String answer) {
        try {
            Map<String, Object> root = new Json().toType(answer, Map.class);
            StringBuilder out = new StringBuilder();
            Object goal = root.get("goal");
            if (goal != null && !String.valueOf(goal).isBlank()) {
                out.append("Goal: ").append(clip(String.valueOf(goal))).append('\n');
            }
            if (root.get("phases") instanceof List<?> phases) {
                int count = 0;
                for (Object ph : phases) {
                    if (ph instanceof Map<?, ?> m && count++ < 20) {
                        out.append("- steps ").append(m.get("from")).append("-").append(m.get("to")).append(": ")
                                .append(clip(String.valueOf(m.get("what")))).append('\n');
                    }
                }
            }
            for (String key : new String[] {"values_to_be_accepted", "creates_or_saves"}) {
                if (root.get(key) instanceof List<?> l && !l.isEmpty()) {
                    out.append(key.replace('_', ' ')).append(": ").append(l.stream().limit(30).map(String::valueOf)
                            .collect(java.util.stream.Collectors.joining(", "))).append('\n');
                }
            }
            return out.toString().strip();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String clip(String t) {
        return t.length() > 300 ? t.substring(0, 300) : t;
    }

    /** Scales with the recording: one per five steps, never below 8. Only a safety net against a noisy model. */
    static int maxSuggestions(int stepCount) {
        return Math.max(8, stepCount / 5);
    }

    /**
     * A status-bar check from the model repeats a rule check when the rule's check sits on the same step or the one
     * right after it (a value is accepted with Tab, so the rule checks after the Tab).
     */
    public static String titleFor(String op, int step) {
        return switch (op) {
            case "type-after" -> "Type a value after step " + step;
            case "capture-after" -> "Keep the message after step " + step;
            case "delete" -> "Remove step " + step;
            default -> "Check for an error after step " + step;
        };
    }

    public static String askFor(String op, int step) {
        return switch (op) {
            case "type-after" -> "Value to type after step " + step;
            case "capture-after" -> "Name to keep the message under, for example msg";
            default -> "";
        };
    }

    /** A check within this many steps of another one is treated as the same check. */
    static final int NEAR = 2;

    /** Bumped into the helper cache key, so a changed prompt does not serve answers made with the old one. */
    public static int promptVersion() {
        return SYSTEM.hashCode();
    }

    private static boolean coversSame(StepAdvisor.Suggestion known, String op, int step) {
        return "check-after".equals(op) && "check-after".equals(known.op())
                && Math.abs(known.step() - step) <= NEAR;
    }

    @SuppressWarnings("unchecked")
    static List<StepAdvisor.Suggestion> parse(String answer, int stepCount, List<StepAdvisor.Suggestion> known) {
        List<StepAdvisor.Suggestion> out = new ArrayList<>();
        try {
            Map<String, Object> root = new Json().toType(answer, Map.class);
            Object list = root.get("suggestions");
            if (!(list instanceof List<?> items)) {
                return out;
            }
            for (Object item : items) {
                if (!(item instanceof Map<?, ?> m) || out.size() >= maxSuggestions(stepCount)) {
                    continue;
                }
                String op = String.valueOf(m.get("op"));
                int step = m.get("step") instanceof Number n ? n.intValue() : -1;
                String id = op + ":" + step;
                if (!StepAdvisor.OPS.contains(op) || step < 1 || step > stepCount
                        || known.stream().anyMatch(k -> k.id().equals(id) || coversSame(k, op, step))
                        || out.stream().anyMatch(k -> k.id().equals(id) || coversSame(k, op, step))) {
                    continue;
                }
                String why = String.valueOf(m.get("reason"));
                why = why.length() > 300 ? why.substring(0, 300) : why;
                out.add(new StepAdvisor.Suggestion(id, "ai", step, op, titleFor(op, step), why, askFor(op, step)));
            }
        } catch (RuntimeException e) {
            return List.of();
        }
        return out;
    }
}
