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
import java.util.Set;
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

    public enum Kind { NONE, RUN, PROBE, RECORD, STEP }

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
        DataResults.clear(projectDir);
        mavenRunner = new MavenAttemptRunner(projectDir);
        orchestrator = new RunOrchestrator(mavenRunner, projectDir.resolve("target/run"));
        RunOrchestrator current = orchestrator;
        executor.submit(() -> {
            try {
                RunSummary summary = current.execute(request, this::onEvent);
                Path html = projectDir.resolve("target/cucumber-html-reports/index.html");
                ReportAssembler.assemble(summary, projectDir.resolve("target/run"), html, AppProfile.current().displayName() + " Test Automation");
                Set<Integer> saved = DataResults.write(projectDir, request, summary);
                saveDataRun(request, summary);
                if (jobKind == Kind.RUN) {
                    rememberFailures(summary, saved);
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
                Set<Integer> saved = DataResults.write(projectDir, request, summary);
                saveDataRun(request, summary);
                rememberFailures(summary, saved);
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

    private void saveDataRun(RunRequest request, RunSummary summary) {
        if (!summary.passed() || !request.extra().contains("-Ddata.run=true")) {
            return;
        }
        try {
            LOG.info("Data run details saved in {}", new DataRunFiles(projectDir).saveSuccess(request.env(), request.headless()));
        } catch (IOException | RuntimeException e) {
            LOG.warn("The run passed, but its details could not be saved", e); // the result itself stands
        }
    }

    /** @param saved scenario lines of data groups already saved in EBS: they are not offered for a rerun */
    private void rememberFailures(RunSummary summary, Set<Integer> saved) throws IOException {
        FailureLog log = lastFailureLog();
        log.clear();
        for (FailureRecord f : summary.finalFailures()) {
            if (f.uri().contains("_data.feature") && (saved.contains(f.line())
                    || lastRequest != null && lastRequest.toString().contains("-Dreuse.forms.session=true"))) {
                continue; // a saved group would be created again; a later group cannot run without the earlier sign-in
            }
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
        return startRecording(name, resume, steps, replayBefore, after, false);
    }

    /** @param useOpen record in the browser tab and Forms client that are already open, when there are any */
    public synchronized boolean startRecording(String name, boolean resume, String steps, boolean replayBefore, List<String> after,
            boolean useOpen) {
        if (busy()) {
            return false;
        }
        String range = steps == null || steps.isBlank() ? null : Rerecord.parse(steps).toString();
        String slug = NameUtil.slug(name);
        begin(Kind.RECORD, (range != null ? (replayBefore ? "Replaying, then re-recording steps " : "Re-recording steps ") + range + " of " : resume ? "Continuing " : "Recording ") + slug);
        recordingSlug = slug;
        executor.submit(() -> runRecorder(name, slug, resume, range, replayBefore, after, useOpen));
        return true;
    }

    /** Opens a browser and runs the saved recording one step at a time, as the GUI asks. */
    public synchronized boolean startStepThrough(String name) {
        if (busy()) {
            return false;
        }
        String slug = NameUtil.slug(name);
        if (!Files.isRegularFile(recordingFolder(slug).resolve("recording.tsv"))) {
            throw new IllegalArgumentException("No recording named '" + slug + "'");
        }
        begin(Kind.STEP, "Step through " + slug);
        recordingSlug = slug;
        executor.submit(() -> runRecorder(slug, slug, false, null, false, List.of(), false));
        return true;
    }

    private Path recordingFolder(String slug) {
        return projectDir.resolve("recordings").resolve(slug);
    }

    private static final java.util.regex.Pattern STEP_COMMAND =
            java.util.regex.Pattern.compile("next|skip|back|again|(goto|runto|record) \\d{1,5}");

    /** Pause, step and undo buttons of the GUI; what an action means depends on the job that is running. */
    public synchronized void control(String action) {
        if (!busy()) {
            throw new IllegalArgumentException("Nothing is running");
        }
        try {
            if (kind == Kind.RUN) {
                com.centroid.testautomation.core.PlaybackControl.request(projectDir.resolve("target/run/control"), action);
                return;
            }
            Path folder = recordingFolder(recordingSlug);
            Files.createDirectories(folder);
            switch (action) {
                case "pause" -> Files.writeString(folder.resolve("PAUSE"), "x");
                case "resume" -> Files.deleteIfExists(folder.resolve("PAUSE"));
                case "undo" -> Files.writeString(folder.resolve("UNDO"), "x");
                case "finish" -> Files.writeString(folder.resolve("REC_STOP"), "x");
                default -> {
                    if (kind != Kind.STEP || !STEP_COMMAND.matcher(action).matches()) {
                        throw new IllegalArgumentException("Unknown action: " + action);
                    }
                    Files.writeString(folder.resolve("STEP_CMD"), action);
                }
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not send '" + action + "': " + e.getMessage());
        }
    }

    /** What the pause and step-through panel of the GUI shows. */
    public synchronized java.util.Map<String, Object> live() {
        java.util.Map<String, Object> live = new java.util.LinkedHashMap<>();
        live.put("kind", busy() ? kind.name() : Kind.NONE.name());
        if (!busy()) {
            return live;
        }
        if (kind == Kind.RUN) {
            Path control = projectDir.resolve("target/run/control");
            live.put("paused", Files.exists(control.resolve("PAUSE")));
            live.put("waiting", read(control.resolve("STATE")));
        } else if (kind == Kind.RECORD || kind == Kind.STEP) {
            live.put("paused", Files.exists(recordingFolder(recordingSlug).resolve("PAUSE")));
            if (kind == Kind.STEP) {
                live.put("step", read(recordingFolder(recordingSlug).resolve("STEP_STATE")));
            }
        }
        return live;
    }

    private static String read(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.readString(file) : "";
        } catch (IOException e) {
            return "";
        }
    }

    private void runRecorder(String name, String slug, boolean resume, String range, boolean replayBefore, List<String> after,
            boolean useOpen) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<String> cmd = new java.util.ArrayList<>(List.of(java, "-Dlogback.configurationFile=src/main/resources/ui/logback-ui.xml",
                "-Ddebug.decisions=" + debugDecisions,
                "-Dta.run.dir=target/" + (kind == Kind.STEP ? "step" : "run"),
                "-cp", System.getProperty("java.class.path"),
                "com.centroid.testautomation.core.record." + (kind == Kind.STEP ? "StepThrough" : "RecordSession"), name));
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
            cmd.add(String.join(",", after.stream().map(a -> com.centroid.testautomation.core.record.FeatureSetup.isFeature(a) ? a : NameUtil.slug(a)).toList()));
        }
        if (useOpen) {
            cmd.add("--use-open");
            // a JVM option, so it goes before the class name
            com.centroid.testautomation.core.web.ReuseChrome.attachOption().ifPresent(o -> cmd.add(1, o));
        }
        try {
            Process p = new ProcessBuilder(cmd).directory(projectDir.toFile()).redirectErrorStream(true).start();
            synchronized (this) {
                recorder = p;
                message = kind == Kind.STEP ? "Use the step buttons; press Stop to end" : "Recording - use the application, then press Stop";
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
            String what = kind == Kind.STEP ? "Step-through" : "Recording";
            finish(exit == 0 && saved ? State.DONE : State.FAILED, exit != 0 || !saved ? what + " failed (exit " + exit + ")"
                    : kind == Kind.STEP ? "Step-through ended" : "Recording saved - review the draft and promote it", false);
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
        boolean session = kind == Kind.RECORD || kind == Kind.STEP;
        if (session && recorder == null) {
            stopRequested = true;
        } else if (session) {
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
