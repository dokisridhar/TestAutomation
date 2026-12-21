package com.centroid.testautomation.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.learn.FailureClassifier.Kind;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

public class RunOrchestratorTest {

    @TempDir Path tmp;

    private static FailureRecord fail(String name, int line, Kind kind) {
        return new FailureRecord("classpath:features/a.feature", line, name, kind, "r");
    }

    /** Plays back a script of results and remembers which rerun files it was given. */
    private static final class Script implements AttemptRunner {
        final List<AttemptResult> results;
        final List<Optional<Path>> reruns = new ArrayList<>();

        Script(AttemptResult... results) {
            this.results = new ArrayList<>(List.of(results));
        }

        @Override
        public AttemptResult run(int attempt, RunRequest request, Optional<Path> rerunFile, RunListener listener) {
            reruns.add(rerunFile);
            return results.remove(0);
        }
    }

    private static AttemptResult result(int n, int exit, Set<String> learned, FailureRecord... failures) {
        return new AttemptResult(n, exit, List.of(failures), learned, null);
    }

    private RunSummary run(Script script, List<RunEvent> events) throws IOException {
        return new RunOrchestrator(script, tmp.toFile().toPath()).execute(RunRequest.tags("@x"), events::add);
    }

    @Test
    public void passingRunIsOneAttempt() throws IOException {
        Script s = new Script(result(1, 0, Set.of()));
        RunSummary summary = run(s, new ArrayList<>());
        assertEquals(1, summary.attempts().size());
        assertTrue(summary.passed());
    }

    @Test
    public void learnableFailureAfterLearningIsRerunOnlyForThatScenario() throws IOException {
        Script s = new Script(
                result(1, 1, Set.of("component-class|X=FIELD"), fail("A", 3, Kind.UNKNOWN_COMPONENT)),
                result(2, 0, Set.of()));
        List<RunEvent> events = new ArrayList<>();
        RunSummary summary = run(s, events);
        assertEquals(2, summary.attempts().size());
        assertTrue(summary.passed());
        Path rerun = s.reruns.get(1).orElseThrow();
        assertEquals(List.of("classpath:features/a.feature:3"), Files.readAllLines(rerun));
        assertTrue(events.stream().anyMatch(e -> e.type() == RunEvent.Type.RERUN));
        assertTrue(events.stream().anyMatch(e -> e.type() == RunEvent.Type.LEARNED));
    }

    @Test
    public void realFailuresAreNeverRerun() throws IOException {
        Script s = new Script(result(1, 1, Set.of("c|k=v"), fail("A", 3, Kind.NOT_LEARNABLE)));
        RunSummary summary = run(s, new ArrayList<>());
        assertEquals(1, summary.attempts().size());
        assertFalse(summary.passed());
        assertEquals(1, summary.finalFailures().size());
    }

    @Test
    public void learnableFailureWithNothingNewLearnedIsNotRerun() throws IOException {
        Script s = new Script(result(1, 1, Set.of(), fail("A", 3, Kind.LOCATOR)));
        assertEquals(1, run(s, new ArrayList<>()).attempts().size());
    }

    @Test
    public void sameChangeIsNotRetriedTwice() throws IOException {
        Script s = new Script(
                result(1, 1, Set.of("c|k=v"), fail("A", 3, Kind.LOCATOR)),
                result(2, 1, Set.of("c|k=v"), fail("A", 3, Kind.LOCATOR)));
        RunSummary summary = run(s, new ArrayList<>());
        assertEquals(2, summary.attempts().size());
        assertFalse(summary.passed());
    }

    @Test
    public void attemptsAreCappedAtThree() throws IOException {
        Script s = new Script(
                result(1, 1, Set.of("a=1"), fail("A", 3, Kind.LOCATOR)),
                result(2, 1, Set.of("b=1"), fail("A", 3, Kind.LOCATOR)),
                result(3, 1, Set.of("c=1"), fail("A", 3, Kind.LOCATOR)));
        assertEquals(3, run(s, new ArrayList<>()).attempts().size());
    }

    @Test
    public void mixedFailuresRerunOnlyLearnableOnesAndKeepTheRealOne() throws IOException {
        Script s = new Script(
                result(1, 1, Set.of("c|k=v"), fail("A", 3, Kind.LOCATOR), fail("B", 9, Kind.NOT_LEARNABLE)),
                result(2, 0, Set.of()));
        RunSummary summary = run(s, new ArrayList<>());
        assertEquals(List.of("classpath:features/a.feature:3"), Files.readAllLines(s.reruns.get(1).orElseThrow()));
        assertEquals(1, summary.finalFailures().size());
        assertEquals("B", summary.finalFailures().get(0).scenario());
        assertFalse(summary.passed());
    }

    @Test
    public void cancelStopsWithoutRerun() throws IOException {
        RunOrchestrator[] holder = new RunOrchestrator[1];
        AttemptRunner runner = (n, req, rerun, l) -> {
            holder[0].cancel();
            return result(n, 1, Set.of("c|k=v"), fail("A", 3, Kind.LOCATOR));
        };
        holder[0] = new RunOrchestrator(runner, tmp.toFile().toPath());
        RunSummary summary = holder[0].execute(RunRequest.tags("@x"), RunListener.NONE);
        assertTrue(summary.cancelled());
        assertEquals(1, summary.attempts().size());
    }
}
