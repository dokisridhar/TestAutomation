package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.Json;
import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsRecorder;
import com.centroid.testautomation.core.web.DriverManager;
import com.centroid.testautomation.pages.forms.RecordedFormsFlow;
import com.centroid.testautomation.pages.web.RecordedWebFlow;
import com.centroid.testautomation.pages.web.ebs.OafLoginPage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a saved recording one step at a time, at the pace of the person in the GUI: next, skip, back, run again, and
 * re-record from the current step in the same session. Commands arrive in {@code STEP_CMD} in the recording folder
 * and the position is written to {@code STEP_STATE}. Going back only moves the pointer: nothing is undone in EBS.
 */
public final class StepThrough {

    private static final Logger LOG = LoggerFactory.getLogger(StepThrough.class);

    /** One thing that can be run: {@code action} covers the recording's steps {@code from} to {@code to} (1-based). */
    record Unit(Action action, int from, int to) {
    }

    private final String name;
    private final Path folder;
    private final OafLoginPage login;
    private List<Unit> units = List.of();
    private final Set<Integer> ran = new LinkedHashSet<>();
    private RecordedWebFlow web;
    private RecordedFormsFlow forms;
    private int at;
    private String message = "Ready. Run steps from the login page, or move to the step that matches your screen.";

    private StepThrough(String name, Path folder, OafLoginPage login) {
        this.name = name;
        this.folder = folder;
        this.login = login;
    }

    /** The replayable actions of a recording, each with the step numbers the GUI shows for it. */
    static List<Unit> units(List<Action> steps) {
        List<Action> collapsed = RecordingGenerator.collapseLauncher(steps);
        int launched = steps.size() - collapsed.size(); // launcher clicks folded into one "open Forms" action
        List<Integer> starts = new ArrayList<>(); // index into collapsed where each unit begins
        List<Action> out = List.of();
        for (int i = 0; i < collapsed.size(); i++) {
            out = RecordingGenerator.menuShortcuts(collapsed.subList(0, i + 1));
            while (starts.size() > out.size()) {
                starts.remove(starts.size() - 1);
            }
            if (starts.size() < out.size()) {
                starts.add(i);
            }
        }
        List<Unit> units = new ArrayList<>();
        for (int k = 0; k < out.size(); k++) {
            int first = starts.get(k);
            int next = k + 1 < starts.size() ? starts.get(k + 1) : collapsed.size();
            units.add(new Unit(out.get(k), rawIndex(collapsed, first, launched) + 1, rawIndex(collapsed, next, launched)));
        }
        return units;
    }

    private static int rawIndex(List<Action> collapsed, int index, int launched) {
        for (int i = 0; i < collapsed.size() && i < index; i++) {
            if (collapsed.get(i).type() == Action.Type.OPEN_FORMS) {
                return index + launched;
            }
        }
        return index;
    }

    public static void main(String[] args) {
        int exit = 0;
        try {
            System.setProperty("browser.headless", "false");
            ConfigManager.reload();
            String name = args[0];
            Path folder = RecordSession.folderFor(name);
            for (String f : List.of("STOP", "STEP_CMD", "STEP_STATE", "REC_STOP", "PAUSE", "UNDO")) {
                Files.deleteIfExists(folder.resolve(f));
            }
            DriverManager.getPage();
            OafLoginPage login = new OafLoginPage();
            login.openLoginPage();
            try {
                new StepThrough(name, folder, login).serve();
            } finally {
                Files.deleteIfExists(folder.resolve("STEP_STATE"));
                Files.deleteIfExists(folder.resolve("STOP"));
                DriverManager.quitDriver();
            }
        } catch (IOException | RuntimeException | Error e) {
            e.printStackTrace();
            exit = 1;
        }
        System.exit(exit); // AWT and Playwright threads would otherwise keep the JVM alive
    }

    private List<RecordedEvent> saved() throws IOException {
        return Recording.load(name, folder.resolve("recording.tsv")).events();
    }

    private void load() throws IOException {
        units = units(RecordingAnalyzer.analyze(saved()));
        List<Action> actions = units.stream().map(Unit::action).toList();
        web = new ReplayWebFlow(actions);
        forms = actions.stream().anyMatch(Action::isForms) ? new ReplayFormsFlow() : null;
    }

    private void serve() throws IOException {
        load();
        publish("ready");
        Path command = folder.resolve("STEP_CMD");
        while (!Files.exists(folder.resolve("STOP")) && DriverManager.hasOpenPage()) {
            if (Files.exists(command)) {
                String[] words = Files.readString(command).trim().split(" ");
                Files.delete(command);
                handle(words[0], words.length > 1 ? Integer.parseInt(words[1]) : 0);
                publish("ready");
            }
            Waits.pause(Duration.ofMillis(250));
        }
    }

    /** @param number a unit number, 1-based, for runto and goto; the last step to replace for record */
    private void handle(String command, int number) throws IOException {
        switch (command) {
            case "next" -> runNext();
            case "again" -> {
                if (at > 0) {
                    at--;
                    runNext();
                }
            }
            case "skip" -> {
                if (at < units.size()) {
                    at++;
                    message = "Skipped without running it.";
                }
            }
            case "back" -> {
                if (at > 0) {
                    at--;
                    message = "Moved back. Nothing was changed in the application.";
                }
            }
            case "goto" -> {
                at = Math.max(0, Math.min(units.size(), number - 1));
                message = "Moved to step " + (at + 1) + ".";
            }
            case "runto" -> {
                while (at < Math.min(units.size(), number - 1) && runNext() && !Files.exists(folder.resolve("STOP"))) {
                    publish("running");
                }
            }
            case "record" -> rerecord(number);
            default -> message = "Unknown command: " + command;
        }
    }

    private boolean runNext() throws IOException {
        if (at >= units.size()) {
            message = "That was the last step.";
            return false;
        }
        Action a = units.get(at).action();
        publish("running");
        try {
            PrefixReplayer.run(NameUtil.slug(name), a, web, forms, login);
        } catch (RuntimeException | AssertionError e) {
            message = "Step " + (at + 1) + " failed: " + e.getMessage() + "  Fix the screen and run it again, or do it by hand and press Skip.";
            LOG.warn("{}", message);
            return false;
        }
        ran.add(at);
        at++;
        message = "Ran: " + Rerecord.describe(a);
        return true;
    }

    /** Records over the steps from the current one through {@code toStep} (the recording's own step number). */
    private void rerecord(int toStep) throws IOException {
        if (at >= units.size()) {
            message = "There is no step to replace here.";
            return;
        }
        List<RecordedEvent> original = saved();
        Rerecord.Range range = new Rerecord.Range(units.get(at).from(), Math.max(units.get(at).to(), toStep));
        Rerecord.eventSpan(original, range);
        int stepsBefore = RecordingAnalyzer.steps(original).size();
        publish("recording");
        Path target = folder.resolve("rerecord.tsv");
        new Recording(name, List.of()).save(target);
        List<RecordedEvent> events = new ArrayList<>();
        FormsRecorder recorder = new FormsRecorder(FormsAgentClient.getInstance());
        try {
            RecordSession.recordLive(name, folder, target, events, recorder, folder.resolve("REC_STOP"));
        } finally {
            recorder.stop();
            Files.deleteIfExists(folder.resolve("REC_STOP"));
        }
        if (events.isEmpty()) {
            message = "Nothing was recorded, so the steps were left as they were.";
            return;
        }
        List<RecordedEvent> merged = Rerecord.apply(original, range, events);
        Rerecord.save(name, folder.resolve("recording.tsv"), merged);
        Files.deleteIfExists(target);
        RecordSession.writeDraft(name, folder, merged);
        load();
        ran.clear();
        // carry on with the first step after the ones just recorded
        int resumeAt = range.to() + 1 + RecordingAnalyzer.steps(merged).size() - stepsBefore;
        at = (int) units.stream().filter(u -> u.from() < resumeAt).count();
        message = "Re-recorded steps " + range + ". The old version is kept as a backup.";
    }

    private void publish(String state) throws IOException {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("state", state);
        json.put("at", at + 1);
        json.put("message", message);
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < units.size(); i++) {
            Unit u = units.get(i);
            list.add(Map.of("text", Rerecord.describe(u.action()), "from", u.from(), "to", u.to(), "ran", ran.contains(i)));
        }
        json.put("steps", list);
        Path tmp = folder.resolve("STEP_STATE.tmp");
        Files.writeString(tmp, new Json().toJson(json));
        Files.move(tmp, folder.resolve("STEP_STATE"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
