package com.centroid.testautomation.ui;

import com.centroid.testautomation.core.config.AppProfile;
import com.centroid.testautomation.core.report.ReportHistory;
import com.centroid.testautomation.core.learn.Learned;
import com.centroid.testautomation.core.record.NameUtil;
import com.centroid.testautomation.core.record.Rerecord;
import com.centroid.testautomation.core.report.SecretMasker;
import com.centroid.testautomation.core.run.MavenAttemptRunner;
import com.centroid.testautomation.core.run.ReportAssembler;
import com.centroid.testautomation.core.run.RunEvent;
import com.centroid.testautomation.core.run.FailureLog;
import com.centroid.testautomation.core.run.FailureRecord;
import com.centroid.testautomation.core.run.RunOrchestrator;
import com.centroid.testautomation.core.run.RunRequest;
import com.centroid.testautomation.core.run.RunSummary;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs at most one job at a time (AGENTS.md rule 9: one desktop, one keyboard). A job is a test run, the client
 * discovery probe, or a recording session. Everything the GUI shows comes from {@link #status()} and {@link #log}.
 */
public final class JobManager {

    private static final Logger LOG = LoggerFactory.getLogger(JobManager.class);

    public enum Kind { NONE, RUN, PROBE, RECORD }

    public enum State { IDLE, RUNNING, STOPPING, DONE, FAILED }

    public record Status(Kind kind, State state, String title, int attempt, String message, long startedAtMillis,
                         List<String> learned, boolean reportAvailable, long logSeq) {
    }

    private final Path projectDir;
    private final JobLog log;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ebs-job");
        t.setDaemon(true);
        return t;
    });

    private Kind kind = Kind.NONE;
    private State state = State.IDLE;
    private String title = "";
    private int attempt;
    private String message = "";
    private long startedAt;
    private final List<String> learned = new ArrayList<>();
    private boolean reportAvailable;
    private RunOrchestrator orchestrator;
    private MavenAttemptRunner mavenRunner;
    private Process recorder;
    private String recordingSlug = "";
    private boolean stopRequested;

    public JobManager(Path projectDir) {
        this.projectDir = projectDir.toAbsolutePath().normalize();
        com.centroid.testautomation.core.learn.LegacyLayout.migrate(this.projectDir.resolve(".ta-profile"));
        this.log = new JobLog(4000, this.projectDir.resolve(".ta-profile/last-job.log"));
    }

    public synchronized boolean busy() {
        return state == State.RUNNING || state == State.STOPPING;
    }

    public synchronized Status status() {
        return new Status(kind, state, title, attempt, message, startedAt, List.copyOf(learned),
                reportAvailable || Files.isRegularFile(projectDir.resolve("target/cucumber-html-reports/index.html")), log.nextSeq());
    }

    public List<String> log(long since) {
        return log.since(since);
    }

    public long logSeq() {
        return log.nextSeq();
    }

    // ------------------------------------------------------------------ test run / probe

    /** @return false when another job is running */
    private volatile boolean debugDecisions;

    /** When on, recording and playback print a DECISION line per step: which layer was used and why. */
    public void setDebugDecisions(boolean on) {
        debugDecisions = on;
    }

    public boolean debugDecisions() {
        return debugDecisions;
    }

    public synchronized boolean startRun(Kind jobKind, RunRequest request) {
        if (busy()) {
            return false;
        }
        begin(jobKind, jobKind == Kind.PROBE ? "Discover client" : "Run " + request.tags());
        if (jobKind == Kind.RUN) {
            lastRequest = request;
        }
        mavenRunner = new MavenAttemptRunner(projectDir);
        orchestrator = new RunOrchestrator(mavenRunner, projectDir.resolve("target/run"));
        RunOrchestrator current = orchestrator;
        executor.submit(() -> {
            try {
                RunSummary summary = current.execute(request, this::onEvent);
                Path html = projectDir.resolve("target/cucumber-html-reports/index.html");
                ReportAssembler.assemble(summary, projectDir.resolve("target/run"), html, AppProfile.current().displayName() + " Test Automation");
                if (jobKind == Kind.RUN) {
                    rememberFailures(summary);
                    String runId = ReportHistory.archive(html.getParent(), historyDir(), summary.passed(), request.tags(), 20);
                    saveRunLog(runId);
                }
                Learned.reset();
                finish(summary.cancelled() ? State.DONE : summary.passed() ? State.DONE : State.FAILED,
                        summary.cancelled() ? "Stopped" : summary.passed() ? "All scenarios passed"
                                : summary.finalFailures().size() + " scenario(s) failed", true);
            } catch (IOException | RuntimeException e) {
                LOG.warn("Run failed", e);
                if (jobKind == Kind.RUN) {
                    saveRunLog(null);
                }
                finish(State.FAILED, "Run could not complete: " + e.getMessage(), false);
            }
        });
        return true;
    }

    /** What the user may do about the failures of the last run. */
    public enum RerunMode { INTERMITTENT, ALL }

    private RunRequest lastRequest;

    private FailureLog lastFailureLog() {
        return new FailureLog(projectDir.resolve("target/run/last-failures.tsv"));
    }

    /** Failures left by the last run (kept on disk, so they survive a GUI restart). */
    public List<FailureRecord> lastFailures() {
        try {
            return lastFailureLog().read();
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * Runs again only the scenarios that failed last time. {@code INTERMITTENT} takes just the ones the classifier thinks
     * were environment hiccups; {@code ALL} takes every failure. Values captured by earlier scenarios are reused.
     *
     * @return false when another job is running, or there is nothing to rerun
     */
    public synchronized boolean startRerun(RerunMode mode) {
        List<FailureRecord> failures = lastFailures().stream()
                .filter(f -> mode == RerunMode.ALL || f.retryable()).toList();
        if (busy() || failures.isEmpty() || lastRequest == null) {
            return false;
        }
        RunRequest request = lastRequest;
        begin(Kind.RUN, "Rerun " + failures.size() + " failed scenario(s)");
        mavenRunner = new MavenAttemptRunner(projectDir);
        orchestrator = new RunOrchestrator(mavenRunner, projectDir.resolve("target/run"));
        RunOrchestrator current = orchestrator;
        executor.submit(() -> {
            try {
                Path file = RunOrchestrator.writeRerunFile(projectDir.resolve("target/run"), 1, failures);
                RunSummary summary = current.execute(request, this::onEvent, Optional.of(file));
                Path html = projectDir.resolve("target/cucumber-html-reports/index.html");
                ReportAssembler.assemble(summary, projectDir.resolve("target/run"), html, AppProfile.current().displayName() + " Test Automation");
                rememberFailures(summary);
                Learned.reset();
                finish(summary.cancelled() ? State.DONE : summary.passed() ? State.DONE : State.FAILED,
                        summary.cancelled() ? "Stopped" : summary.passed() ? "Rerun passed"
                                : summary.finalFailures().size() + " scenario(s) still failing", true);
            } catch (IOException | RuntimeException e) {
                LOG.warn("Rerun failed", e);
                finish(State.FAILED, "Rerun could not complete: " + e.getMessage(), false);
            }
        });
        return true;
    }

    private void rememberFailures(RunSummary summary) throws IOException {
        FailureLog log = lastFailureLog();
        log.clear();
        for (FailureRecord f : summary.finalFailures()) {
            log.append(f);
        }
    }

    /** Keeps this run's console log with its archived report so it can be read later (already secret-masked by JobLog). */
    private void saveRunLog(String runId) {
        if (runId == null) {
            // No report to archive with (the run was stopped before any scenario finished): keep the log anyway.
            try {
                Files.createDirectories(projectDir.resolve("target/run"));
                Files.writeString(projectDir.resolve("target/run/last-run.log"),
                        String.join("\n", log.since(0)) + "\n", StandardCharsets.UTF_8);
            } catch (IOException e) {
                LOG.warn("Could not save the run log", e);
            }
            return;
        }
        try {
            Files.writeString(historyDir().resolve(runId).resolve("run.log"),
                    String.join("\n", log.since(0)) + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.warn("Could not save the run log for {}", runId, e);
        }
    }

    public Path historyDir() {
        return projectDir.resolve(".ta-profile/report-history");
    }

    private void onEvent(RunEvent e) {
        synchronized (this) {
            switch (e.type()) {
                case ATTEMPT -> {
                    attempt++;
                    message = e.message();
                }
                case LEARNED -> {
                    if (!learned.contains(e.message())) {
                        learned.add(e.message());
                    }
                }
                case RERUN, STARTED, FINISHED -> message = e.message();
                case LOG -> { }
            }
        }
        log.add(e.type() == RunEvent.Type.LOG ? e.message() : "[" + e.type() + "] " + e.message());
    }

    // ------------------------------------------------------------------ recording

    public synchronized boolean startRecording(String name) {
        return startRecording(name, false);
    }

    /** @param resume append to the saved recording of that name instead of starting it over */
    public synchronized boolean startRecording(String name, boolean resume) {
        return startRecording(name, resume, null);
    }

    /**
     * @param steps when set ({@code "4"} or {@code "4-7"}), re-record just those steps of the saved recording and splice
     *              the new events over them. Validated here, because it ends up on a command line.
     */
    public synchronized boolean startRecording(String name, boolean resume, String steps) {
        return startRecording(name, resume, steps, false);
    }

    /** @param replayBefore with {@code steps}: replay the steps before them first (browser and Forms), then record */
    public synchronized boolean startRecording(String name, boolean resume, String steps, boolean replayBefore) {
        return startRecording(name, resume, steps, replayBefore, List.of());
    }

    /** @param after recordings (slugs) replayed first, in order, so recording starts mid-session; empty = none */
    public synchronized boolean startRecording(String name, boolean resume, String steps, boolean replayBefore, List<String> after) {
        if (busy()) {
            return false;
        }
        String range = steps == null || steps.isBlank() ? null : Rerecord.parse(steps).toString();
        String slug = NameUtil.slug(name);
        begin(Kind.RECORD, (range != null ? (replayBefore ? "Replaying, then re-recording steps " : "Re-recording steps ") + range + " of " : resume ? "Continuing " : "Recording ") + slug);
        recordingSlug = slug;
        executor.submit(() -> runRecorder(name, slug, resume, range, replayBefore, after));
        return true;
    }

    private void runRecorder(String name, String slug, boolean resume, String range, boolean replayBefore, List<String> after) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<String> cmd = new java.util.ArrayList<>(List.of(java, "-Dlogback.configurationFile=src/main/resources/ui/logback-ui.xml",
                "-Ddebug.decisions=" + debugDecisions,
                "-cp", System.getProperty("java.class.path"), "com.centroid.testautomation.core.record.RecordSession", name));
        if (range != null) {
            cmd.add("--rerecord");
            cmd.add(range);
            if (replayBefore) {
                cmd.add("--replay-before");
            }
        } else if (resume) {
            cmd.add("--continue");
        }
        if (!after.isEmpty()) { // slugs only (validated by the caller), so nothing odd reaches the command line
            cmd.add("--after");
            cmd.add(String.join(",", after.stream().map(NameUtil::slug).toList()));
        }
        try {
            Process p = new ProcessBuilder(cmd).directory(projectDir.toFile()).redirectErrorStream(true).start();
            synchronized (this) {
                recorder = p;
                message = "Recording - use the application, then press Stop";
                if (stopRequested) {
                    p.destroy();
                }
            }
            try (BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = out.readLine()) != null) {
                    log.add(SecretMasker.mask(line));
                }
            }
            int exit = p.waitFor();
            boolean saved = Files.isRegularFile(projectDir.resolve("recordings").resolve(slug).resolve("recording.tsv"));
            finish(exit == 0 && saved ? State.DONE : State.FAILED,
                    exit == 0 && saved ? "Recording saved - review the draft and promote it" : "Recording failed (exit " + exit + ")", false);
        } catch (IOException e) {
            finish(State.FAILED, "Cannot start the recorder: " + e.getMessage(), false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finish(State.FAILED, "Interrupted", false);
        } finally {
            synchronized (this) {
                recorder = null;
            }
        }
    }

    // ------------------------------------------------------------------ stop

    /** Asks the current job to stop. Only processes this manager started are ever stopped. */
    public synchronized void stop() {
        if (!busy()) {
            return;
        }
        state = State.STOPPING;
        message = "Stopping...";
        if (kind == Kind.RECORD && recorder == null) {
            stopRequested = true;
        } else if (kind == Kind.RECORD) {
            try {
                Files.createDirectories(projectDir.resolve("recordings").resolve(recordingSlug));
                Files.writeString(projectDir.resolve("recordings").resolve(recordingSlug).resolve("STOP"), "stop");
            } catch (IOException e) {
                recorder.destroy();
            }
            Process p = recorder;
            executor.submit(() -> {
                try {
                    if (!p.waitFor(60, TimeUnit.SECONDS)) {
                        p.descendants().forEach(ProcessHandle::destroy);
                        p.destroy();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        } else if (orchestrator != null) {
            orchestrator.cancel();
            if (mavenRunner != null) {
                mavenRunner.stop();
            }
        }
    }

    // ------------------------------------------------------------------ internals

    private void begin(Kind jobKind, String jobTitle) {
        kind = jobKind;
        state = State.RUNNING;
        title = jobTitle;
        attempt = 0;
        message = "Starting...";
        startedAt = System.currentTimeMillis();
        learned.clear();
        reportAvailable = false;
        stopRequested = false;
        log.clear();
    }

    private synchronized void finish(State finalState, String finalMessage, boolean report) {
        state = finalState;
        message = finalMessage;
        reportAvailable = report;
        log.add("[" + finalState + "] " + finalMessage);
    }

    public void shutdown() {
        stop();
        executor.shutdownNow();
    }
}
