package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.learn.AgentErrorAdvisor;
import com.centroid.testautomation.core.learn.Learned;
import com.centroid.testautomation.core.learn.LearnedEntry.State;
import com.centroid.testautomation.core.report.AuditScreenshotManager;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.tools.attach.VirtualMachine;
import com.sun.tools.attach.VirtualMachineDescriptor;

/**
 * Reads, and where allowed acts on, the live Oracle Forms UI through a small agent injected into the Forms client JVM.
 *
 * <p>Controlled by {@code forms.agent.enabled}. When disabled, or whenever the agent cannot be attached
 * (Forms not running, attach refused, agent not built), {@link #snapshot()} returns empty. Only steps with their own
 * image anchor or OCR path, and OS key presses, still work then: steps that find a field, button or position through
 * the agent fail.
 *
 * <p>How it works: the agent class (compiled from {@code src/agent/java} as Java 8 bytecode) is packaged into a
 * jar under {@code forms.agent.work.dir}, loaded into the Forms JVM through the JDK Attach API, and queried over a
 * loopback socket protected by a random per-session token. It clicks and types only as {@code forms.agent.act.*} allows.
 *
 * <p>Requirements: the test JVM must be a JDK (module {@code jdk.attach}), run as the same OS user - and on
 * Windows the same elevation level - as the Forms client.
 */
public final class FormsAgentClient {

    private static final Logger LOG = LoggerFactory.getLogger(FormsAgentClient.class);
    private static final String AGENT_CLASS = "com.centroid.testautomation.agent.FormsAgent";
    private static final String AGENT_CLASS_RESOURCE = "forms-agent-bytecode/com/centroid/testautomation/agent/FormsAgent.class";
    private static final FormsAgentClient INSTANCE = new FormsAgentClient();

    private record Connection(long pid, int port, String token) {
    }

    private final ConfigManager config = ConfigManager.getInstance();
    private Connection connection;
    private long failedPid = -1;
    /** Pid of the Forms JVM that was last told RECORD_START; -1 when not recording. */
    private long recordingPid = -1;
    private Instant failedAt = Instant.MIN;

    private FormsAgentClient() {
    }

    public static FormsAgentClient getInstance() {
        return INSTANCE;
    }

    /** True when {@code forms.agent.enabled=true}. Says nothing about whether Forms is running or attached. */
    public boolean isEnabled() {
        return config.getBoolean("forms.agent.enabled", true);
    }

    /**
     * Current visible Forms UI, or empty when the agent is disabled or unavailable. Attaches the agent to the
     * Forms JVM on first use (and again after Forms is restarted between scenarios).
     */
    public synchronized Optional<FormsSnapshot> snapshot() {
        if (!isEnabled()) {
            return Optional.empty();
        }
        try {
            Optional<Connection> conn = connect();
            if (conn.isEmpty()) {
                return Optional.empty();
            }
            List<String> reply = request(conn.get(), "SNAPSHOT");
            AgentErrorAdvisor.flagsFor(reply).ifPresent(flags -> {
                if (Learned.learn(Learned.CAT_JVM, "forms.jvm.flags", flags, State.HEURISTIC)) {
                    LOG.warn("Forms agent could not read the UI (Java module access). Learned JVM flags '{}' for the next "
                            + "Forms launch. Until then, steps that find their target through the agent can fail.", flags);
                }
            });
            return Optional.of(ComponentMapper.resolve(FormsSnapshot.parse(reply)));
        } catch (IOException | RuntimeException e) {
            LOG.warn("Forms agent snapshot failed ({}). Steps that find their target through the agent will fail; "
                            + "there is no image/OCR fallback for them.",
                    e.toString());
            LOG.debug("Forms agent failure details", e);
            connection = null;
            return Optional.empty();
        }
    }

    /**
     * The mouse cursors Forms is showing, read-only. An empty list means the Forms event thread did not answer;
     * empty optional means the agent is unavailable or an older one without this command is still loaded.
     */
    public synchronized Optional<List<String>> cursors() {
        if (!isEnabled()) {
            return Optional.empty();
        }
        try {
            Optional<Connection> conn = connect();
            if (conn.isEmpty()) {
                return Optional.empty();
            }
            List<String> reply = request(conn.get(), "CURSOR");
            if (reply.stream().anyMatch(line -> line.startsWith("ERROR"))) {
                return Optional.empty();
            }
            return Optional.of(reply.stream().filter(line -> line.startsWith("CURSOR\t")).map(line -> line.substring(7)).toList());
        } catch (IOException | RuntimeException e) {
            LOG.debug("Forms agent CURSOR failed", e);
            return Optional.empty();
        }
    }

    /** What the Forms JVM reports about itself; legacy when an older agent is still loaded; empty when not attached. */
    public synchronized Optional<AgentInfo> info() {
        if (!isEnabled()) {
            return Optional.empty();
        }
        try {
            Optional<Connection> conn = connect();
            if (conn.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(AgentInfo.parse(request(conn.get(), "INFO")).orElseGet(AgentInfo::legacy));
        } catch (IOException | RuntimeException e) {
            LOG.debug("Forms agent INFO failed", e);
            return Optional.empty();
        }
    }

    /** Display name of the attached Forms JVM (main class / launcher), for launcher detection. */
    public Optional<String> formsJvmDisplayName() {
        return findFormsJvm().map(VirtualMachineDescriptor::displayName);
    }

    /**
     * Like {@link #focus} but keeps retrying until the window and field exist (the applet may still be loading
     * or the form still opening), up to {@code forms.timeout.seconds}. Returns false only after that wait.
     */
    public boolean focusWhenReady(String window, String label, int index) {
        if (ItemGuard.skipping()) {
            return true;
        }
        if (!isEnabled()) {
            return false;
        }
        int seconds = com.centroid.testautomation.core.config.ConfigManager.getInstance().getInt("forms.timeout.seconds", 45);
        try {
            return com.centroid.testautomation.core.Waits.until(
                    "Forms field '" + label + "' in window '" + window + "'",
                    java.time.Duration.ofSeconds(seconds), java.time.Duration.ofMillis(500),
                    () -> focus(window, label, index));
        } catch (com.centroid.testautomation.core.WaitTimeoutException e) {
            return false;
        }
    }

    /**
     * Gives keyboard focus to the {@code index}-th component with this label in this window. The only action the
     * agent takes; typing still uses real key events. Audited like every other interaction.
     */
    public synchronized boolean focus(String window, String label, int index) {
        if (ItemGuard.skipping()) {
            return true; // rest of the item is skipped: nothing to focus
        }
        ItemGuard.noteFocus(window, label);
        if (!isEnabled()) {
            return false;
        }
        AuditScreenshotManager.beforeFormsAction("agent focus '" + label + "' in '" + window + "'");
        try {
            Optional<Connection> conn = connect();
            if (conn.isEmpty()) {
                return false;
            }
            int row = index == 0 ? snapshot().map(s -> RecordRow.index(s, window, label)).orElse(0) : index;
            String request = "FOCUS " + clean(window) + "\t" + clean(label) + "\t" + row;
            return request(conn.get(), request).stream().anyMatch("OK"::equals);
        } catch (IOException | RuntimeException e) {
            LOG.debug("Forms agent focus failed", e);
            return false;
        }
    }

    /** Result of an action sent to a Forms component: bounds are window-relative, as in a snapshot. */
    public record ActResult(boolean ok, String why, int x, int y, int width, int height) {
        static ActResult fail(String why) {
            return new ActResult(false, why, 0, 0, 0, 0);
        }
    }

    /**
     * Presses the toolbar button of this name, or opens the list entry of this name, waiting a while for it to show.
     * Only those are looked at, and only a single match is pressed.
     */
    public void pressNamed(String name) {
        long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while (true) {
            ActResult done = click("@painted", name, 0);
            if (done.ok()) {
                return;
            }
            if (System.nanoTime() > end || done.why().contains("disabled")) {
                throw new FormsElementNotFoundException("No single toolbar button or list entry '" + name
                        + "' could be pressed: " + done.why());
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new FormsElementNotFoundException("Interrupted while waiting for '" + name + "'");
            }
        }
    }

    /**
     * Selects, opens, expands or collapses a tree entry, or selects or opens a grid cell, waiting a while for it to
     * show. A tree entry is named by its path or the end of it ({@code Service > Warranty}), a cell by
     * {@code Column = value} or {@code Column # row}. Only a single match is pressed.
     *
     * @param tree true for a tree entry, false for a grid cell
     * @param how  {@code select}, {@code open}, {@code expand} or {@code collapse}
     */
    public void pressItem(boolean tree, String name, String how) {
        int code = List.of("select", "open", "expand", "collapse").indexOf(how);
        if (code < 0) {
            throw new IllegalArgumentException("Unknown action on a tree or grid: " + how);
        }
        long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while (true) {
            ActResult done = click(tree ? "@tree" : "@cell", name, code);
            if (done.ok()) {
                return;
            }
            if (System.nanoTime() > end || done.why().contains("disabled")) {
                throw new FormsElementNotFoundException("No single " + (tree ? "tree entry" : "grid cell") + " '" + name
                        + "' to " + how + ": " + done.why());
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new FormsElementNotFoundException("Interrupted while waiting for '" + name + "'");
            }
        }
    }

    /** True when the agent may send clicks and typing as events to Forms components ({@code forms.agent.act}). */
    public boolean actEnabled(String what) {
        return isEnabled() && config.getBoolean("forms.agent.act." + what, false);
    }

    /** Turns the mouse wheel at a point relative to the main Forms window; left and right use shift. No OS mouse is used. */
    public synchronized ActResult wheel(int x, int y, String direction, int notches) {
        return act("WHEEL " + x + "\t" + y + "\t" + clean(direction) + "\t" + notches);
    }

    /** Sends press, release and click events to the {@code index}-th component with this name; no OS mouse is used. */
    public synchronized ActResult click(String window, String label, int index) {
        return act("CLICK " + clean(window) + "\t" + clean(label) + "\t" + index);
    }

    /** Focuses the component and sends one key-typed event per character; no OS keyboard is used. */
    public synchronized ActResult type(String window, String label, int index, String text) {
        if (text.indexOf('\t') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            return ActResult.fail("the text has a tab or line break, which the agent protocol cannot carry");
        }
        return act("TYPE " + clean(window) + "\t" + clean(label) + "\t" + index + "\t" + text);
    }

    /** Clicks the tab of this name (agent version 12); an empty window matches any. No OS mouse is used. */
    public synchronized ActResult tab(String window, String name) {
        return act("TAB " + clean(window) + "\t" + clean(name));
    }

    /**
     * The tab pages now showing, one {@code TABPAGE, window, name, selected, y} line each, tab separated. Empty when the
     * agent is off, older than version 12, or the form has no tabs.
     */
    public synchronized List<String> tabs() {
        try {
            Optional<Connection> conn = isEnabled() ? connect() : Optional.empty();
            if (conn.isEmpty()) {
                return List.of();
            }
            return request(conn.get(), "TABS").stream().filter(l -> l.startsWith("TABPAGE\t")).toList();
        } catch (IOException | RuntimeException e) {
            LOG.debug("Forms agent tabs failed", e);
            return List.of();
        }
    }

    /** Triggers a menu entry by name, such as {@code File > Switch Responsibility}; no mouse is used. */
    public synchronized ActResult menu(String path) {
        return act("MENU " + clean(path));
    }

    /**
     * Sends one key (for example {@code l} with {@code CTRL}, or {@code F4}) as events straight to the Forms component
     * that has focus, whatever application is in front. False when the agent is off, older than version 6, or no
     * component has focus; the caller then falls back to the OS keyboard.
     */
    public synchronized boolean sendKey(String key, String modifier) {
        if (!actEnabled("key")) {
            return false;
        }
        ActResult r = act("KEY " + clean(key) + "\t" + (modifier == null ? "" : clean(modifier)));
        if (!r.ok()) {
            LOG.debug("Agent key {} not sent: {}", key, r.why());
        }
        return r.ok() && !"skipped".equals(r.why());
    }

    private ActResult act(String request) {
        if (!isEnabled()) {
            return ActResult.fail("the Forms agent is off");
        }
        if (ItemGuard.skipping()) {
            return new ActResult(true, "skipped", 0, 0, 0, 0);
        }
        try {
            Optional<Connection> conn = connect();
            if (conn.isEmpty()) {
                return ActResult.fail("the agent is not attached");
            }
            List<String> reply = request(conn.get(), request);
            if (reply.isEmpty()) {
                return ActResult.fail("the agent gave no answer (an agent older than version 4 does not know this command)");
            }
            String first = reply.get(0);
            if ("OK".equals(first)) {
                return new ActResult(true, "", 0, 0, 0, 0);
            }
            if (first.startsWith("OK ")) {
                String[] p = first.split(" ");
                return new ActResult(true, "", Integer.parseInt(p[1]), Integer.parseInt(p[2]),
                        Integer.parseInt(p[3]), Integer.parseInt(p[4]));
            }
            return ActResult.fail(switch (first) {
                case "NOTFOUND" -> "the agent found no such component";
                case "DISABLED" -> "the component is disabled";
                default -> first;
            });
        } catch (IOException | RuntimeException e) {
            LOG.debug("Forms agent act failed", e);
            return ActResult.fail(e.toString());
        }
    }

    /** Screen bounds {@code x, y, width, height} (points) of the main Forms window, read-only. Empty when unavailable. */
    public synchronized Optional<int[]> windowBounds() {
        if (!isEnabled()) {
            return Optional.empty();
        }
        try {
            Optional<Connection> conn = connect();
            if (conn.isEmpty()) {
                return Optional.empty();
            }
            for (String line : request(conn.get(), "WINDOW_BOUNDS")) {
                String[] c = line.split("\t");
                if (c.length == 5 && "BOUNDS".equals(c[0])) {
                    return Optional.of(new int[] {Integer.parseInt(c[1]), Integer.parseInt(c[2]),
                            Integer.parseInt(c[3]), Integer.parseInt(c[4])});
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("Forms agent window bounds failed", e);
        }
        return Optional.empty();
    }

    public synchronized boolean startRecording() {
        try {
            Optional<Connection> conn = connect();
            boolean ok = conn.isPresent() && request(conn.get(), "RECORD_START").stream().anyMatch("OK"::equals);
            recordingPid = ok ? conn.get().pid() : -1;
            return ok;
        } catch (IOException | RuntimeException e) {
            LOG.debug("Forms agent RECORD_START failed", e);
            return false;
        }
    }

    public synchronized boolean stopRecording() {
        boolean ok = recordingCommand("RECORD_STOP");
        recordingPid = -1;
        return ok;
    }

    /**
     * True when recording is active but the connection now points at a different Forms JVM (for example the Java Web
     * Start launcher exited and the real Forms client started): that JVM has no listener until it gets RECORD_START.
     */
    static boolean needsRecordRestart(long recordingPid, long connectedPid) {
        return recordingPid != -1 && recordingPid != connectedPid;
    }

    /** Events captured since the last call (tab-separated; see FormsRecorder). Empty when not attached. */
    public synchronized List<String> drainRecording() {
        try {
            Optional<Connection> conn = connect();
            if (conn.isEmpty()) {
                return List.of();
            }
            if (needsRecordRestart(recordingPid, conn.get().pid())) {
                LOG.info("Forms JVM changed ({} -> {}) while recording; restarting the recorder on the new JVM",
                        recordingPid, conn.get().pid());
                if (request(conn.get(), "RECORD_START").stream().anyMatch("OK"::equals)) {
                    recordingPid = conn.get().pid();
                }
            }
            return request(conn.get(), "RECORD_DRAIN");
        } catch (IOException | RuntimeException e) {
            LOG.debug("Forms agent drain failed", e);
            return List.of();
        }
    }

    private boolean recordingCommand(String command) {
        try {
            Optional<Connection> conn = connect();
            return conn.isPresent() && request(conn.get(), command).stream().anyMatch("OK"::equals);
        } catch (IOException | RuntimeException e) {
            LOG.debug("Forms agent {} failed", command, e);
            return false;
        }
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private Optional<Connection> connect() throws IOException {
        Optional<VirtualMachineDescriptor> vm = findFormsJvm();
        if (vm.isEmpty()) {
            connection = null;
            return Optional.empty();
        }
        long pid = Long.parseLong(vm.get().id());
        if (connection != null && connection.pid() == pid && ping(connection)) {
            return Optional.of(connection);
        }
        long retrySeconds = config.getInt("forms.agent.retry.seconds", 15);
        if (pid == failedPid && Instant.now().isBefore(failedAt.plusSeconds(retrySeconds))) {
            return Optional.empty();
        }
        try {
            connection = inject(pid);
            failedPid = -1;
            return Optional.of(connection);
        } catch (IOException | RuntimeException | com.sun.tools.attach.AttachNotSupportedException
                 | com.sun.tools.attach.AgentLoadException | com.sun.tools.attach.AgentInitializationException e) {
            failedPid = pid;
            failedAt = Instant.now();
            connection = null;
            LOG.warn("Could not attach the Forms agent to JVM {} ({}). Steps that find their target through the agent "
                    + "(named fields and buttons, positions) will fail; there is no image/OCR fallback for them. Hint: run the tests with a JDK (not a JRE), "
                    + "as the same user (and elevation level on Windows) as the Forms client.", pid, e.toString());
            LOG.debug("Forms agent attach failure details", e);
            return Optional.empty();
        }
    }

    private Optional<VirtualMachineDescriptor> findFormsJvm() {
        List<String> patterns = config.getList("forms.agent.vm.patterns").stream()
                .map(p -> p.toLowerCase(Locale.ROOT)).toList();
        long self = ProcessHandle.current().pid();
        String wanted = config.get("forms.agent.pid", ""); // set when several Forms clients are open
        return VirtualMachine.list().stream()
                .filter(d -> wanted.isEmpty() || d.id().equals(wanted))
                .filter(d -> !d.id().equals(Long.toString(self)))
                .filter(d -> {
                    String name = d.displayName().toLowerCase(Locale.ROOT);
                    return patterns.stream().anyMatch(name::contains);
                })
                .findFirst();
    }

    private Connection inject(long pid) throws IOException, com.sun.tools.attach.AttachNotSupportedException,
            com.sun.tools.attach.AgentLoadException, com.sun.tools.attach.AgentInitializationException {
        Path jar = ensureAgentJar();
        Path portFile = jar.getParent().resolve("forms-agent-" + pid + ".port");
        Files.deleteIfExists(portFile);
        String token = UUID.randomUUID().toString();
        LOG.info("Attaching Forms UI agent to JVM {}", pid);
        VirtualMachine vm = VirtualMachine.attach(Long.toString(pid));
        try {
            vm.loadAgent(jar.toString(), portFile + "|" + token
                    + (config.getBoolean("forms.agent.window.broad", false) ? "|broad" : ""));
        } catch (com.sun.tools.attach.AgentLoadException e) {
            // A Java 9+ attach client reports the Java 8 target's success reply ("0") as an AgentLoadException.
            // The agent has loaded in that case; the port file wait below proves it. Any other message is real.
            // Observed messages: "0" and "Failed to load agent library: 0".
            if (!isJava8SuccessReply(e.getMessage())) {
                throw e;
            }
            LOG.debug("Ignoring Java 8 attach reply '0' (agent loaded)");
        } finally {
            vm.detach();
        }
        int timeout = config.getInt("forms.agent.connect.timeout.seconds", 15);
        String portText = Waits.until("Forms agent port file " + portFile, Duration.ofSeconds(timeout),
                Duration.ofMillis(200), () -> readIfPresent(portFile));
        Connection conn = new Connection(pid, Integer.parseInt(portText.trim()), token);
        if (!ping(conn)) {
            throw new IOException("Forms agent did not answer on port " + conn.port());
        }
        LOG.info("Forms UI agent ready on 127.0.0.1:{}", conn.port());
        return conn;
    }

    static boolean isJava8SuccessReply(String message) {
        if (message == null) {
            return false;
        }
        String m = message.trim();
        return m.equals("0") || m.endsWith(": 0");
    }

    private static String readIfPresent(Path file) {
        try {
            return Files.exists(file) ? Files.readString(file) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private boolean ping(Connection conn) {
        try {
            return request(conn, "PING").contains("PONG");
        } catch (IOException e) {
            return false;
        }
    }

    private List<String> request(Connection conn, String command) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), conn.port()), 5_000);
            socket.setSoTimeout(20_000);
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            out.write(conn.token() + " " + command + "\n");
            out.flush();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            List<String> lines = new ArrayList<>();
            String line;
            while ((line = in.readLine()) != null && !"END".equals(line)) {
                lines.add(line);
            }
            if (!lines.isEmpty() && lines.get(0).startsWith("ERROR unauthorized")) {
                throw new IOException("Forms agent rejected the session token");
            }
            return lines;
        }
    }

    /**
     * Packages the agent class into {@code <work dir>/ebs-forms-agent-<hash>.jar}. The manifest's
     * {@code Boot-Class-Path} names the jar itself so the agent runs with bootstrap permissions inside the
     * sandboxed Forms JVM. The hash in the name means a changed agent never overwrites a jar a running Forms
     * JVM may still have open (Windows locks it).
     */
    private Path ensureAgentJar() throws IOException {
        byte[] classBytes;
        try (InputStream in = FormsAgentClient.class.getClassLoader().getResourceAsStream(AGENT_CLASS_RESOURCE)) {
            if (in == null) {
                throw new IOException("Forms agent class not found on the classpath (" + AGENT_CLASS_RESOURCE
                        + "). Build it with ./mvnw compile.");
            }
            classBytes = in.readAllBytes();
        }
        String hash;
        try {
            hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(classBytes)).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        Path dir = config.getPath("forms.agent.work.dir", "target/forms-agent");
        Files.createDirectories(dir);
        String name = "ebs-forms-agent-" + hash + ".jar";
        Path jar = dir.resolve(name);
        if (Files.exists(jar)) {
            return jar;
        }
        Manifest manifest = new Manifest();
        Attributes attrs = manifest.getMainAttributes();
        attrs.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attrs.putValue("Agent-Class", AGENT_CLASS);
        attrs.putValue("Premain-Class", AGENT_CLASS);
        attrs.putValue("Boot-Class-Path", name);
        Path tmp = Files.createTempFile(dir, "agent-", ".tmp");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(tmp), manifest)) {
            out.putNextEntry(new ZipEntry(AGENT_CLASS.replace('.', '/') + ".class"));
            out.write(classBytes);
            out.closeEntry();
        }
        Files.move(tmp, jar, StandardCopyOption.REPLACE_EXISTING);
        return jar;
    }
}
