package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Launches downloaded {@code .jnlp} files with the Forms client launcher and cleans up afterwards.
 *
 * <p>Java 17 has no {@code javaws}. The Forms client therefore runs in its own JVM, started by
 * OpenWebStart (preferred, OpenJDK-based) or Oracle JRE 8 {@code javaws} (fallback).
 * Resolution order: {@code forms.launcher.path} -> OpenWebStart install paths ->
 * {@code JAVA8_HOME}/Oracle JRE 8 paths -> {@code javaws} on PATH.
 */
public final class JnlpLauncher {

    private static final Logger LOG = LoggerFactory.getLogger(JnlpLauncher.class);
    private static final List<Process> LAUNCHED = new ArrayList<>();
    private static final Set<String> LAUNCHED_JNLP_NAMES = new LinkedHashSet<>();
    private static volatile boolean externalLaunchDetected;
    private static volatile boolean java8Preferred;

    public enum Os { WINDOWS, MAC, LINUX }

    private JnlpLauncher() {
    }

    public static Os currentOs() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return Os.WINDOWS;
        }
        if (os.contains("mac")) {
            return Os.MAC;
        }
        return Os.LINUX;
    }

    /** Returns the launcher that will be used, or a descriptive error listing every location tried. */
    public static Path resolveLauncher() {
        List<Path> candidates = java8Preferred ? java8Launchers() : candidateLaunchers();
        return candidates.stream()
                .filter(p -> Files.isRegularFile(p) && Files.isExecutable(p))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "No Java Web Start launcher found. Install OpenWebStart (https://openwebstart.com) or set "
                                + "forms.launcher.path / FORMS_LAUNCHER_PATH. Locations tried:\n  "
                                + String.join("\n  ", candidates.stream().map(Path::toString).toList())));
    }

    /** Makes {@link #launch(Path)} use Oracle Java 8 {@code javaws} instead of OpenWebStart (fallback mode). */
    public static void preferJava8(boolean enabled) {
        java8Preferred = enabled;
    }

    /** Oracle Java 8 {@code javaws}, if installed ({@code JAVA8_HOME}, Oracle JRE 8 paths, macOS plug-in). */
    public static Optional<Path> findJava8Launcher() {
        return java8Launchers().stream().filter(p -> Files.isRegularFile(p) && Files.isExecutable(p)).findFirst();
    }

    public static Optional<Path> findLauncher() {
        try {
            return Optional.of(resolveLauncher());
        } catch (IllegalStateException e) {
            return Optional.empty();
        }
    }

    public static synchronized Process launch(Path jnlpFile) {
        if (!Files.isRegularFile(jnlpFile)) {
            throw new IllegalArgumentException("JNLP file does not exist: " + jnlpFile);
        }
        Path launcher = resolveLauncher();
        List<String> command = new ArrayList<>();
        command.add(launcher.toString());
        command.addAll(ConfigManager.getInstance().getList("forms.launcher.args"));
        List<String> learnedFlags = com.centroid.testautomation.core.learn.Learned.formsJvmFlags();
        if (!learnedFlags.isEmpty()) {
            LOG.info("Applying learned Forms JVM flags (auto-discovered, see .ta-profile/learned.properties): {}", learnedFlags);
            learnedFlags.forEach(flag -> command.add("-J" + flag));
        }
        command.add(jnlpFile.toAbsolutePath().toString());

        Path log = ConfigManager.getInstance().getPath("forms.launcher.log", "target/logs/forms-launcher.log");
        try {
            Files.createDirectories(log.getParent());
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
                    .start();
            LAUNCHED.add(process);
            LAUNCHED_JNLP_NAMES.add(jnlpFile.getFileName().toString());
            LOG.info("Launched Forms client: {} (pid {}, output -> {})", command, process.pid(), log);
            return process;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to start Forms launcher " + launcher, e);
        }
    }

    public static synchronized boolean hasLaunched() {
        return !LAUNCHED.isEmpty() || externalLaunchDetected;
    }

    /** Waits for launched Forms processes to end on their own (after a graceful exit); returns false on timeout. */
    public static boolean awaitFormsExit(java.time.Duration timeout) {
        long end = System.nanoTime() + timeout.toNanos();
        List<ProcessHandle> watched;
        synchronized (JnlpLauncher.class) {
            List<String> patterns = new ArrayList<>(ConfigManager.getInstance().getList("forms.cleanup.process.patterns"));
            patterns.addAll(LAUNCHED_JNLP_NAMES);
            ProcessHandle self = ProcessHandle.current();
            watched = ProcessHandle.allProcesses().filter(ph -> ph.pid() != self.pid())
                    .filter(ph -> commandLineMatches(ph, patterns)).toList();
        }
        for (ProcessHandle ph : watched) {
            long left = end - System.nanoTime();
            if (left <= 0) {
                LOG.warn("Forms did not exit within {}s; it will be terminated", timeout.toSeconds());
                return false;
            }
            try {
                ph.onExit().get(left, TimeUnit.NANOSECONDS);
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                LOG.warn("Forms process {} still alive after graceful exit; it will be terminated", ph.pid());
                return false;
            }
        }
        LOG.info("Forms exited gracefully");
        return true;
    }

    /** Records that the browser launched Java Web Start directly (e.g. via {@code jnlps://} protocol). */
    public static synchronized void markExternalLaunch() {
        externalLaunchDetected = true;
    }

    /** True when a Forms or Java Web Start process matching {@code forms.cleanup.process.patterns} or {@code javaws} is alive. */
    public static boolean isFormsProcessRunning() {
        List<String> patterns = new ArrayList<>(ConfigManager.getInstance().getList("forms.cleanup.process.patterns"));
        patterns.add("javaws");
        patterns.add("jp2launcher");
        ProcessHandle self = ProcessHandle.current();
        return ProcessHandle.allProcesses()
                .filter(ph -> ph.pid() != self.pid())
                .anyMatch(ph -> commandLineMatches(ph, patterns));
    }

    /** {@code reuse.forms.session}: keep an open Forms client for the instance under test instead of relaunching. */
    public static boolean reuseEnabled() {
        return ConfigManager.getInstance().getBoolean("reuse.forms.session", false);
    }

    /**
     * Finds a running Forms client that belongs to the instance under test ({@code app.base.url} host).
     * A process matches when its command line, or a {@code .jnlp} file it references, names the host. When no
     * process exposes that evidence, {@code reuse.forms.require.instance.match=false} accepts any running Forms client.
     */
    public static Optional<ProcessHandle> findReusableFormsProcess() {
        ConfigManager config = ConfigManager.getInstance();
        List<String> patterns = new ArrayList<>(config.getList("forms.cleanup.process.patterns"));
        patterns.add("javaws");
        patterns.add("jp2launcher");
        ProcessHandle self = ProcessHandle.current();
        List<ProcessHandle> running = ProcessHandle.allProcesses()
                .filter(ph -> ph.pid() != self.pid())
                .filter(ProcessHandle::isAlive)
                .filter(ph -> commandLineMatches(ph, patterns))
                .toList();
        if (running.isEmpty()) {
            return Optional.empty();
        }
        Optional<String> host = config.find("app.base.url").map(JnlpLauncher::hostOf).filter(h -> !h.isEmpty());
        if (host.isPresent()) {
            Optional<ProcessHandle> match = running.stream()
                    .filter(ph -> referencesHost(ph, host.get())).findFirst();
            if (match.isPresent()) {
                return match;
            }
        }
        if (!config.getBoolean("reuse.forms.require.instance.match", true)) {
            LOG.warn("Running Forms client has no visible link to {} - reusing it anyway "
                    + "(reuse.forms.require.instance.match=false)", host.orElse("the configured instance"));
            return Optional.of(running.get(0));
        }
        LOG.info("A Forms client is running but cannot be tied to {} - not reusing it "
                + "(set reuse.forms.require.instance.match=false to reuse it anyway)", host.orElse("app.base.url"));
        return Optional.empty();
    }

    /** Like {@link #cleanupOrphans()} but leaves a reusable Forms client for the current instance running. */
    public static synchronized void cleanupOrphansUnlessReusable() {
        if (reuseEnabled() && findReusableFormsProcess().isPresent()) {
            LOG.info("reuse.forms.session=true - keeping the open Forms client for this instance");
            return;
        }
        cleanupOrphans();
    }

    private static String hostOf(String url) {
        try {
            String host = java.net.URI.create(url.trim()).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static boolean referencesHost(ProcessHandle handle, String host) {
        String cmd = handle.info().commandLine().orElse("");
        if (cmd.toLowerCase(Locale.ROOT).contains(host)) {
            return true;
        }
        for (String token : cmd.split("\\s+")) {
            if (token.toLowerCase(Locale.ROOT).endsWith(".jnlp")) {
                try {
                    Path file = Paths.get(token);
                    if (Files.isRegularFile(file) && Files.readString(file).toLowerCase(Locale.ROOT).contains(host)) {
                        return true;
                    }
                } catch (IOException | RuntimeException e) {
                    LOG.debug("Cannot inspect {}: {}", token, e.getMessage());
                }
            }
        }
        return false;
    }

    private static final String ACTIVATE_JXA = String.join("\n",
            "ObjC.import('AppKit');",
            "var apps = $.NSWorkspace.sharedWorkspace.runningApplications;",
            "var out = [];",
            "for (var i = 0; i < apps.count; i++) {",
            "  var a = apps.objectAtIndex(i);",
            "  var n = ObjC.unwrap(a.localizedName) || '';",
            "  var b = ObjC.unwrap(a.bundleIdentifier) || '';",
            "  var u = ObjC.unwrap(a.bundleURL.path) || '';",
            "  var hay = (n + ' ' + b + ' ' + u).toLowerCase();",
            "  if (a.activationPolicy === 2 && !/java|forms/.test(hay)) continue;",
            "  if (a.activationPolicy !== 0 || /safariplatformsupport|forkedbooter/.test(hay)) continue;",
            "  if (/java web start|e-business|openwebstart|oracle forms|jnlp|javaws|com.oracle.java/.test(hay)) {",
            "    a.activateWithOptions(3);",
            "    out.push(a.processIdentifier + ':' + n + ':' + b + ':policy' + a.activationPolicy);",
            "  }",
            "}",
            "out.join(',');");
    private static String lastRaised = "";

    /**
     * On macOS, brings the Forms / Java application to the foreground so the browser does not cover it.
     * Uses AppKit via JXA, which needs no Accessibility permission. Best effort: returns false when no
     * matching GUI app exists, the OS is not macOS, or the call fails.
     */
    public static boolean bringFormsToFront() {
        if (!System.getProperty("os.name", "").toLowerCase().contains("mac")) {
            return false;
        }
        try {
            Process p = new ProcessBuilder("osascript", "-l", "JavaScript", "-e", ACTIVATE_JXA)
                    .redirectErrorStream(true).start();
            if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
            if (p.exitValue() != 0 || out.isEmpty()) {
                LOG.debug("No Forms/Java GUI app to raise (exit {}, output '{}')", p.exitValue(), out);
                return false;
            }
            if (!out.equals(lastRaised)) {
                LOG.info("Activated Forms/Java GUI app(s): {}", out);
                lastRaised = out;
            }
            return true;
        } catch (java.io.IOException e) {
            LOG.debug("Could not raise Forms window: {}", e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Diagnostic: sends SIGQUIT (kill -3) to Forms / Java Web Start JVMs so each prints a thread dump to its
     * stdout (for the macOS router this is {@code ~/Library/Logs/FormsJava8/javaws.log}). Best effort, non-macOS safe.
     */
    public static void dumpFormsThreads() {
        List<String> patterns = new ArrayList<>(ConfigManager.getInstance().getList("forms.cleanup.process.patterns"));
        patterns.add("javaws");
        patterns.add("jp2launcher");
        ProcessHandle self = ProcessHandle.current();
        ProcessHandle.allProcesses()
                .filter(ph -> ph.pid() != self.pid())
                .filter(ph -> commandLineMatches(ph, patterns))
                .forEach(ph -> {
                    try {
                        new ProcessBuilder("kill", "-3", Long.toString(ph.pid())).start().waitFor(2,
                                java.util.concurrent.TimeUnit.SECONDS);
                        LOG.warn("Requested thread dump from Forms JVM pid {} (see its stdout log, e.g. "
                                + "~/Library/Logs/FormsJava8/javaws.log)", ph.pid());
                    } catch (java.io.IOException e) {
                        LOG.debug("kill -3 failed for {}: {}", ph.pid(), e.getMessage());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
    }

    /**
     * Diagnostic for a Forms window that never appeared: logs which Forms / Java Web Start processes exist (query
     * strings stripped) and the tail of the launcher logs, so the report shows whether the client never started,
     * died, or is running but did not match the anchor. Best effort; output is passed through the secret masker.
     */
    public static void logLaunchDiagnostics() {
        List<String> patterns = new ArrayList<>(ConfigManager.getInstance().getList("forms.cleanup.process.patterns"));
        patterns.add("javaws");
        patterns.add("jp2launcher");
        ProcessHandle self = ProcessHandle.current();
        List<ProcessHandle> matches = ProcessHandle.allProcesses()
                .filter(ph -> ph.pid() != self.pid())
                .filter(ph -> commandLineMatches(ph, patterns))
                .toList();
        if (matches.isEmpty()) {
            LOG.warn("Forms diagnostics: no Forms/Java Web Start process is running (the client never started or already exited)");
        }
        for (ProcessHandle ph : matches) {
            String cmd = ph.info().commandLine().orElse("?");
            int query = cmd.indexOf('?');
            if (query > 0) {
                cmd = cmd.substring(0, query) + "?<query stripped>";
            }
            LOG.warn("Forms diagnostics: pid {} alive={} cmd={}", ph.pid(), ph.isAlive(),
                    com.centroid.testautomation.core.report.SecretMasker.mask(cmd.length() > 300 ? cmd.substring(0, 300) : cmd));
        }
        logTail("forms.launcher.log", "target/logs/forms-launcher.log");
        logTail("forms.javaws.log", System.getProperty("user.home") + "/Library/Logs/FormsJava8/javaws.log");
    }

    private static void logTail(String key, String defaultPath) {
        Path file = ConfigManager.getInstance().getPath(key, defaultPath);
        if (!Files.isRegularFile(file)) {
            LOG.warn("Forms diagnostics: {} not found", file);
            return;
        }
        try {
            List<String> lines = Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8);
            List<String> tail = lines.subList(Math.max(0, lines.size() - 25), lines.size());
            LOG.warn("Forms diagnostics: last {} line(s) of {} (modified {}):", tail.size(), file,
                    Files.getLastModifiedTime(file));
            for (String line : tail) {
                LOG.warn("  | {}", com.centroid.testautomation.core.report.SecretMasker.mask(line));
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("Cannot read {}: {}", file, e.getMessage());
        }
    }

    /** Terminates any stray Forms / Java Web Start processes matching {@code forms.cleanup.process.patterns}. */
    public static synchronized void cleanupOrphans() {
        List<String> patterns = new ArrayList<>(ConfigManager.getInstance().getList("forms.cleanup.process.patterns"));
        if (patterns.isEmpty()) {
            return;
        }
        ProcessHandle self = ProcessHandle.current();
        ProcessHandle.allProcesses()
                .filter(ph -> ph.pid() != self.pid())
                .filter(ph -> commandLineMatches(ph, patterns))
                .forEach(JnlpLauncher::terminate);
    }

    /**
     * Terminates launched processes and their descendants, plus detached Forms JVMs whose command line
     * references a launched JNLP or a {@code forms.cleanup.process.patterns} fragment.
     * Call after any graceful Forms exit has been attempted.
     */
    public static synchronized void cleanup() {
        if (LAUNCHED.isEmpty() && !externalLaunchDetected) {
            return;
        }
        List<String> patterns = new ArrayList<>(ConfigManager.getInstance().getList("forms.cleanup.process.patterns"));
        patterns.addAll(LAUNCHED_JNLP_NAMES);
        if (externalLaunchDetected) {
            patterns.add("javaws");
            patterns.add("jp2launcher");
        }

        for (Process process : LAUNCHED) {
            process.descendants().forEach(JnlpLauncher::terminate);
            terminate(process.toHandle());
        }
        ProcessHandle self = ProcessHandle.current();
        ProcessHandle.allProcesses()
                .filter(ph -> ph.pid() != self.pid())
                .filter(ph -> commandLineMatches(ph, patterns))
                .forEach(JnlpLauncher::terminate);

        LAUNCHED.clear();
        LAUNCHED_JNLP_NAMES.clear();
        externalLaunchDetected = false;
    }

    static List<Path> java8Launchers() {
        List<Path> candidates = new ArrayList<>();
        Os os = currentOs();
        String exe = os == Os.WINDOWS ? "javaws.exe" : "javaws";
        Optional.ofNullable(System.getenv("JAVA8_HOME")).filter(s -> !s.isBlank())
                .ifPresent(j8 -> candidates.add(Paths.get(j8, "bin", exe)));
        if (os == Os.WINDOWS) {
            candidates.addAll(oracleJre8Windows());
        } else if (os == Os.MAC) {
            candidates.add(Paths.get("/Library/Internet Plug-Ins/JavaAppletPlugin.plugin/Contents/Home/bin/javaws"));
        }
        return candidates;
    }

    static List<Path> candidateLaunchers() {
        List<Path> candidates = new ArrayList<>();
        ConfigManager.getInstance().find("forms.launcher.path").map(Paths::get).ifPresent(candidates::add);

        String home = System.getProperty("user.home", "");
        Os os = currentOs();
        switch (os) {
            case WINDOWS -> {
                for (String pf : List.of(envOr("ProgramFiles", "C:\\Program Files"),
                        envOr("ProgramFiles(x86)", "C:\\Program Files (x86)"))) {
                    candidates.add(Paths.get(pf, "OpenWebStart", "javaws.exe"));
                }
                candidates.add(Paths.get(envOr("LOCALAPPDATA", home + "\\AppData\\Local"), "Programs", "OpenWebStart", "javaws.exe"));
            }
            case MAC -> {
                candidates.add(Paths.get("/Applications/Open WebStart/javaws.app/Contents/MacOS/javaws"));
                candidates.add(Paths.get("/Applications/OpenWebStart/javaws.app/Contents/MacOS/javaws"));
                candidates.add(Paths.get(home, "Applications/Open WebStart/javaws.app/Contents/MacOS/javaws"));
            }
            case LINUX -> {
                candidates.add(Paths.get("/opt/openwebstart/javaws"));
                candidates.add(Paths.get(home, "openwebstart/javaws"));
            }
            default -> throw new IllegalStateException("Unknown OS " + os);
        }

        String exe = os == Os.WINDOWS ? "javaws.exe" : "javaws";
        Optional.ofNullable(System.getenv("JAVA8_HOME")).filter(s -> !s.isBlank())
                .ifPresent(j8 -> candidates.add(Paths.get(j8, "bin", exe)));
        if (os == Os.WINDOWS) {
            candidates.addAll(oracleJre8Windows());
        } else if (os == Os.MAC) {
            candidates.add(Paths.get("/Library/Internet Plug-Ins/JavaAppletPlugin.plugin/Contents/Home/bin/javaws"));
        }

        String path = Optional.ofNullable(System.getenv("PATH")).orElse("");
        for (String dir : path.split(java.io.File.pathSeparator)) {
            // macOS /usr/bin/javaws is an Apple stub, not a real Web Start launcher.
            if (!dir.isBlank() && !(os == Os.MAC && dir.equals("/usr/bin"))) {
                candidates.add(Paths.get(dir, exe));
            }
        }
        return candidates;
    }

    private static List<Path> oracleJre8Windows() {
        List<Path> found = new ArrayList<>();
        for (String base : List.of(envOr("ProgramFiles", "C:\\Program Files") + "\\Java",
                envOr("ProgramFiles(x86)", "C:\\Program Files (x86)") + "\\Java")) {
            Path dir = Paths.get(base);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> children = Files.list(dir)) {
                children.filter(p -> p.getFileName().toString().matches("jre1\\.8.*|jdk1\\.8.*"))
                        .sorted((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString()))
                        .forEach(p -> {
                            found.add(p.resolve("bin").resolve("javaws.exe"));
                            found.add(p.resolve("jre").resolve("bin").resolve("javaws.exe"));
                        });
            } catch (IOException e) {
                LOG.debug("Cannot scan {}: {}", dir, e.getMessage());
            }
        }
        return found;
    }

    private static boolean commandLineMatches(ProcessHandle handle, List<String> patterns) {
        String cmd = handle.info().commandLine().orElse("");
        if (cmd.isEmpty()) {
            return false;
        }
        return patterns.stream().anyMatch(cmd::contains);
    }

    private static void terminate(ProcessHandle handle) {
        if (!handle.isAlive()) {
            return;
        }
        LOG.info("Stopping Forms-related process pid {} ({})", handle.pid(), handle.info().command().orElse("?"));
        handle.destroy();
        try {
            handle.onExit().get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            handle.destroyForcibly();
        }
    }

    private static String envOr(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }

    /** Exposed for diagnostics (DesktopAgentHelper info). */
    public static Duration defaultLaunchTimeout() {
        return Duration.ofSeconds(ConfigManager.getInstance().getInt("forms.timeout.seconds", 45));
    }
}
