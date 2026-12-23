package com.centroid.testautomation.core.run;

import com.centroid.testautomation.core.learn.RetryPolicy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Runs the tests and, when a failure was learnable and the framework learned something new during the attempt,
 * reruns only those scenarios (AGENTS.md rule 12). Bounded by {@link RetryPolicy}: one retry per distinct learned
 * change, three attempts at most. Failures that are real (assertions, application errors) are never rerun.
 */
public final class RunOrchestrator {

    private final AttemptRunner runner;
    private final Path workDir;
    private final AtomicBoolean cancelled = new AtomicBoolean();

    public RunOrchestrator(AttemptRunner runner, Path workDir) {
        this.runner = runner;
        this.workDir = workDir;
    }

    public void cancel() {
        cancelled.set(true);
    }

    public RunSummary execute(RunRequest request, RunListener listener) throws IOException {
        return execute(request, listener, Optional.empty());
    }

    /** @param firstRerunFile when set, the first attempt runs only the scenarios listed there (a rerun the user chose) */
    public RunSummary execute(RunRequest request, RunListener listener, Optional<Path> firstRerunFile) throws IOException {
        RetryPolicy policy = new RetryPolicy();
        List<AttemptResult> attempts = new ArrayList<>();
        Optional<Path> rerunFile = firstRerunFile;
        List<FailureRecord> stillFailing = List.of();
        listener.onEvent(new RunEvent(RunEvent.Type.STARTED, "Run started: " + request.tags()));
        while (true) {
            int n = attempts.size() + 1;
            listener.onEvent(new RunEvent(RunEvent.Type.ATTEMPT, "Attempt " + n + (rerunFile.isPresent() ? " (rerun)" : "")));
            AttemptResult result = runner.run(n, request, rerunFile, listener);
            attempts.add(result);
            stillFailing = merge(stillFailing, result, rerunFile.isPresent());
            result.learned().forEach(l -> listener.onEvent(new RunEvent(RunEvent.Type.LEARNED, l)));
            if (cancelled.get()) {
                listener.onEvent(new RunEvent(RunEvent.Type.FINISHED, "Cancelled"));
                return new RunSummary(attempts, stillFailing, true);
            }
            List<FailureRecord> learnable = result.failures().stream().filter(FailureRecord::learnable).toList();
            String changeId = new TreeSet<>(result.learned()).stream().collect(Collectors.joining(";"));
            // a data file run creates documents: rerunning one by itself could create it twice
            if (request.extra().contains("-Ddata.run=true") || stillFailing.isEmpty() || !policy.shouldRetry(!learnable.isEmpty(), changeId)) {
                break;
            }
            rerunFile = Optional.of(writeRerunFile(n + 1, learnable));
            listener.onEvent(new RunEvent(RunEvent.Type.RERUN, "Rerunning " + learnable.size()
                    + " scenario(s) after learning: " + changeId));
        }
        listener.onEvent(new RunEvent(RunEvent.Type.FINISHED,
                stillFailing.isEmpty() ? "All scenarios passed" : stillFailing.size() + " scenario(s) failed"));
        return new RunSummary(attempts, stillFailing, false);
    }

    /**
     * Failures that remain after this attempt. After a partial rerun, scenarios that were rerun and did not fail
     * again are fixed; failures that were not rerun (not learnable) stay.
     */
    static List<FailureRecord> merge(List<FailureRecord> previous, AttemptResult result, boolean wasRerun) {
        if (!wasRerun) {
            return result.failures();
        }
        List<FailureRecord> out = new ArrayList<>(previous.stream().filter(p -> !p.learnable()).toList());
        out.addAll(result.failures());
        return out;
    }

    private Path writeRerunFile(int attempt, List<FailureRecord> failures) throws IOException {
        return writeRerunFile(workDir, attempt, failures);
    }

    public static Path writeRerunFile(Path workDir, int attempt, List<FailureRecord> failures) throws IOException {
        Files.createDirectories(workDir);
        Path file = workDir.resolve("rerun-" + attempt + ".txt");
        Files.write(file, failures.stream().map(FailureRecord::location).distinct().toList(), StandardCharsets.UTF_8);
        return file;
    }
}
