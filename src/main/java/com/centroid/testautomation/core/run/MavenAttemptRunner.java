package com.centroid.testautomation.core.run;

import com.centroid.testautomation.core.learn.ChangeJournal;
import com.centroid.testautomation.core.report.SecretMasker;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs one attempt as a Maven child process (the same thing a person would type) and collects what the test JVM
 * wrote: failed scenarios, learned changes and the Cucumber JSON. Only the process started here is ever stopped.
 */
public final class MavenAttemptRunner implements AttemptRunner {

    private static final Logger LOG = LoggerFactory.getLogger(MavenAttemptRunner.class);

    private final Path projectDir;
    private final Path runDir;
    private volatile Process current;

    public MavenAttemptRunner(Path projectDir) {
        this.projectDir = projectDir;
        this.runDir = projectDir.resolve("target").resolve("run");
    }

    @Override
    public AttemptResult run(int attempt, RunRequest request, Optional<Path> rerunFile, RunListener listener)
            throws IOException {
        Files.createDirectories(runDir);
        FailureLog failureLog = new FailureLog(runDir.resolve("failures.tsv"));
        ChangeJournal journal = new ChangeJournal(runDir.resolve("changes.txt"));
        failureLog.clear();
        journal.clear();

        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> command = MavenCommand.build(request, rerunFile.map(Path::toAbsolutePath), windows);
        LOG.info("Attempt {}: {}", attempt, String.join(" ", command));
        Process process = new ProcessBuilder(command).directory(projectDir.toFile()).redirectErrorStream(true).start();
        current = process;
        try (BufferedReader out = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = out.readLine()) != null) {
                listener.onEvent(new RunEvent(RunEvent.Type.LOG, SecretMasker.mask(line)));
            }
        }
        int exit;
        try {
            exit = process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop();
            exit = -1;
        } finally {
            current = null;
        }

        Path json = null;
        Path produced = projectDir.resolve("target/cucumber-reports/cucumber.json");
        if (Files.isRegularFile(produced)) {
            json = runDir.resolve("attempt-" + attempt + ".json");
            Files.copy(produced, json, StandardCopyOption.REPLACE_EXISTING);
        }
        Set<String> learned = journal.read();
        return new AttemptResult(attempt, exit, failureLog.read(), learned, json);
    }

    /** Stops the Maven process this runner started, including the test JVM it forked. */
    public void stop() {
        Process p = current;
        if (p != null) {
            p.descendants().forEach(ProcessHandle::destroy);
            p.destroy();
        }
    }
}
