package com.centroid.testautomation.agent;

import java.awt.AWTEvent;
import java.awt.Component;
import java.util.List;
import java.awt.Container;
import java.awt.EventQueue;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.InputEvent;
import java.awt.event.InvocationEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleSelection;

/**
 * UI probe (and, from version 4, an optional actor) injected into the Oracle Forms client JVM (Java 8).
 *
 * <p>It serves a snapshot of the visible Forms components (windows, fields, buttons, lists, labels) over a
 * loopback socket so the test framework can read field values and window state without OCR or image matching.
 * Reading never changes anything. From version 4 it can also act, only when asked: {@code CLICK} and {@code TYPE}
 * send AWT events straight to the named component (no OS mouse or keyboard), so the framework needs no screen
 * position, image or display scale. Whether the custom-drawn Forms widgets honour such events is verified by the
 * framework after each action, which falls back to OculiX when they do not.
 *
 * <p>Agent arguments: {@code <portFile>|<token>}. The port file receives the listening port; every request must
 * start with the token. The jar's manifest puts the jar itself on the bootstrap class path
 * ({@code Boot-Class-Path}), so this class runs with bootstrap permissions and is not blocked by the Web Start
 * security manager that sandboxes the Forms JVM.
 *
 * <p>Protocol (one request per connection): {@code <token> PING} answers {@code PONG};
 * {@code <token> INFO} answers one line of {@code key=value} facts about this JVM (so the framework can adapt to
 * the client's Java version); {@code <token> SNAPSHOT} answers tab-separated component lines followed by
 * {@code END}. Line format: {@code kind, window, label, text, x, y, width, height, enabled, focused, className,
 * accessibleRole}. A component whose class is not recognised but whose accessible role is interesting is reported
 * as kind {@code UNKNOWN}; the framework maps it from learned knowledge, so a new Forms client needs no agent change.
 *
 * <p>{@code RECORD_START}, {@code RECORD_DRAIN} and {@code RECORD_STOP} capture the user's clicks, typed characters
 * and special keys (characters typed into a field whose name looks like a secret are replaced by {@code *}).
 * {@code FOCUS <window>\t<label>\t<index>} gives the keyboard focus to one component; it is the only action the agent
 * performs by default.
 * {@code CLICK <window>\t<label>\t<index>} dispatches press, release and click to the centre of the component and
 * answers {@code OK x y w h} (its window-relative bounds, so the caller can check it hit the intended control).
 * {@code TYPE <window>\t<label>\t<index>\t<text>} focuses it and sends one key-typed event per character.
 * {@code TABS} lists the tab pages of the showing tab bars ({@code TABPAGE, window, name, selected, y});
 * {@code TAB <window>\t<name>} clicks one of them (an empty window matches any).
 *
 * <p>The whole agent is one class (instances play the server-thread and the collector role through
 * {@link Runnable}) so the framework can assemble the jar from a single class file.
 */
public final class FormsAgent implements Runnable, AWTEventListener, java.awt.KeyEventDispatcher {

    /** Bumped whenever the protocol changes; reported by INFO. */
    private static final int AGENT_VERSION = 12;
    private static final int REQUEST_TIMEOUT_MS = 15_000;
    /** Time a client has to send its request line; a silent connection must not hold the agent. */
    private static final int READ_TIMEOUT_MS = 3_000;
    private static final int MAX_REQUEST_CHARS = 8192;
    private static final int MAX_CLIENTS = 8;
    private static final String TOO_LONG = "\u0000too-long";
    private static final int MAX_RECORDED = 5000;
    private static final java.util.List<String> RECORDED = new ArrayList<String>();
    private static boolean overflowReported;
    private static FormsAgent recorder;
    private static String lastKeyId = "";
    private static long lastKeyAt;
    private static final int MAX_ROWS = 300;
    private static final Object LOCK = new Object();
    /** Serialises FOCUS, CLICK and TYPE so two clients can never interleave their keystrokes or clicks. */
    private static final Object ACT_LOCK = new Object();
    private static final AtomicInteger ACTIVE = new AtomicInteger();
    private static volatile String token = "";
    private static volatile boolean broadWindows;
    private static volatile String formsVersion = "";
    private static ServerSocket server;

    private final ServerSocket serverSocket;
    private final Socket client;
    private final StringBuilder collected;
    private final CountDownLatch done;
    /** What this instance does when run on an event thread: SNAPSHOT, FOCUS, ACT, BOUNDS, KEYS+ or KEYS-. */
    private final String op;
    private final String[] args;

    private FormsAgent(ServerSocket serverSocket, Socket client, StringBuilder collected, CountDownLatch done,
                       String op, String[] args) {
        this.serverSocket = serverSocket;
        this.client = client;
        this.collected = collected;
        this.done = done;
        this.op = op;
        this.args = args;
    }

    /** Entry point when attached to a running JVM. */
    public static void agentmain(String args, Instrumentation inst) {
        start(args);
    }

    /** Entry point when started with {@code -javaagent}. */
    public static void premain(String args, Instrumentation inst) {
        start(args);
    }

    private static void start(String args) {
        try {
            if (args == null || args.lastIndexOf('|') < 0) {
                return;
            }
            if (args.endsWith("|broad")) {
                broadWindows = true; // forms.agent.window.broad=true: any *Frame / *Dialog counts as a window
                args = args.substring(0, args.length() - "|broad".length());
            } else {
                broadWindows = false;
            }
            int bar = args.lastIndexOf('|');
            if (bar < 0) {
                return;
            }
            Path portFile = Paths.get(args.substring(0, bar));
            String newToken = args.substring(bar + 1);
            if (newToken.isEmpty() || newToken.indexOf(' ') >= 0) {
                return; // an empty token would let any request through; the client reports a missing port file
            }
            token = newToken;
            synchronized (LOCK) {
                if (server == null || server.isClosed()) {
                    server = new ServerSocket(0, 20, InetAddress.getLoopbackAddress());
                    Thread t = new Thread(new FormsAgent(server, null, null, null, null, null), "ebs-forms-agent");
                    t.setDaemon(true);
                    t.start();
                }
                Path tmp = portFile.resolveSibling(portFile.getFileName() + ".tmp");
                Files.write(tmp, Integer.toString(server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
                Files.move(tmp, portFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException ignored) {
            // An agent must never break the host; the client reports a missing port file.
        }
    }

    /** Server thread, client handler or a task run on a Forms event queue, depending on how it was built. */
    @Override
    public void run() {
        if (serverSocket != null) {
            serve(serverSocket);
        } else if (client != null) {
            serveClient();
        } else if (op != null) {
            switch (op) {
                case "BOUNDS": boundsOfMainWindow(); break;
                case "ACT": act(); break;
                case "MENU": menu(); break;
                case "WINDOWS": windows(); break;
                case "TABS": tabs(null, null); break;
                case "TAB": tabs(args[0], args[1]); break;
                case "FOCUS": focus(); break;
                case "KEY": key(); break;
                case "WHEEL": wheel(); break;
                case "KEYS+": keyDispatcher(true); break;
                case "KEYS-": keyDispatcher(false); break;
                case "SNAPSHOT": collect(); break;
                case "CURSOR": collectCursors(); break;
                default: done.countDown(); break;
            }
        }
    }

    private static void serve(ServerSocket socket) {
        while (!socket.isClosed()) {
            Socket accepted = null;
            boolean started = false;
            try {
                accepted = socket.accept();
                if (ACTIVE.incrementAndGet() > MAX_CLIENTS) {
                    ACTIVE.decrementAndGet();
                    continue; // too many at once: dropped in finally
                }
                Thread t = new Thread(new FormsAgent(null, accepted, null, null, null, null), "ebs-forms-agent-client");
                t.setDaemon(true);
                try {
                    t.start();
                    started = true;
                } finally {
                    if (!started) {
                        ACTIVE.decrementAndGet();
                    }
                }
            } catch (IOException | RuntimeException e) {
                pause(50); // do not spin if accept keeps failing
            } finally {
                if (!started) {
                    closeQuietly(accepted);
                }
            }
        }
    }

    /** One request per connection, handled on its own thread so a slow or silent client blocks nobody else. */
    private void serveClient() {
        try {
            client.setSoTimeout(READ_TIMEOUT_MS);
            BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            String request = readRequest(in);
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8));
            out.write(handle(request));
            out.flush();
        } catch (IOException | RuntimeException ignored) {
            // The client went away or sent rubbish; nothing to tell it.
        } finally {
            closeQuietly(client);
            ACTIVE.decrementAndGet();
        }
    }

    /** One request line, without its line break; null at end of stream, {@link #TOO_LONG} past the size cap. */
    private static String readRequest(BufferedReader in) throws IOException {
        StringBuilder line = new StringBuilder();
        int ch;
        while ((ch = in.read()) >= 0 && ch != '\n') {
            if (ch != '\r') {
                line.append((char) ch);
            }
            if (line.length() > MAX_REQUEST_CHARS) {
                return TOO_LONG;
            }
        }
        return ch < 0 && line.length() == 0 ? null : line.toString();
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // nothing to do
            }
        }
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean tokenMatches(String given) {
        String expected = token;
        return !expected.isEmpty() && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                given.getBytes(StandardCharsets.UTF_8));
    }

    private static String handle(String request) {
        if (request == null || request.isEmpty()) {
            return "ERROR empty\nEND\n";
        }
        if (TOO_LONG.equals(request)) {
            return "ERROR request too long\nEND\n";
        }
        String[] parts = request.split(" ", 2);
        if (parts.length < 2 || !tokenMatches(parts[0])) {
            return "ERROR unauthorized\nEND\n";
        }
        // Only the command word is trimmed: TYPE text keeps its leading and trailing spaces, and may be empty.
        String line = parts[1];
        String command = line.trim();
        if ("PING".equals(command)) {
            return "PONG\nEND\n";
        }
        if ("SNAPSHOT".equals(command)) {
            return snapshot() + "END\n";
        }
        if ("CURSOR".equals(command)) {
            return runOnQueues("CURSOR", null, 500, false, false, null) + "END\n";
        }
        if ("INFO".equals(command)) {
            return info() + "END\n";
        }
        if ("RECORD_START".equals(command)) {
            return startRecording() + "END\n";
        }
        if ("RECORD_DRAIN".equals(command)) {
            return drainRecording() + "END\n";
        }
        if ("RECORD_STOP".equals(command)) {
            stopRecording();
            return "OK\nEND\n";
        }
        if ("WINDOW_BOUNDS".equals(command)) {
            return mainWindowBounds() + "END\n";
        }
        if (line.startsWith("FOCUS ")) {
            String[] target = line.substring(6).split("\t", -1);
            if (target.length < 3) {
                return "ERROR bad focus request\nEND\n";
            }
            synchronized (ACT_LOCK) {
                return runOnQueues("FOCUS", new String[] {target[0], target[1], target[2]},
                        REQUEST_TIMEOUT_MS / 2, true, false, "OK") + "END\n";
            }
        }
        if ("WINDOWS".equals(command)) {
            return runOnQueues("WINDOWS", null, REQUEST_TIMEOUT_MS / 2, false, false, null) + "END\n";
        }
        if ("TABS".equals(command)) {
            return runOnQueues("TABS", null, REQUEST_TIMEOUT_MS / 2, false, false, null) + "END\n";
        }
        if (line.startsWith("TAB ")) {
            String[] t = line.substring(4).split("\t", -1);
            if (t.length < 2) {
                return "ERROR bad tab request\nEND\n";
            }
            synchronized (ACT_LOCK) {
                return runOnQueues("TAB", new String[] {t[0], t[1]}, REQUEST_TIMEOUT_MS / 2, true, true, "OK") + "END\n";
            }
        }
        if (line.startsWith("MENU ")) {
            synchronized (ACT_LOCK) {
                return runOnQueues("MENU", new String[] {line.substring(5)}, REQUEST_TIMEOUT_MS / 2, true, true, "OK") + "END\n";
            }
        }
        if (line.startsWith("KEY ")) {
            String[] k = line.substring(4).split("\t", -1);
            synchronized (ACT_LOCK) {
                return runOnQueues("KEY", new String[] {k[0], k.length > 1 ? k[1] : ""}, REQUEST_TIMEOUT_MS / 2, true, true, "OK") + "END\n";
            }
        }
        if (line.startsWith("WHEEL ")) {
            String[] w = line.substring(6).split("\t", -1);
            if (w.length < 4) {
                return "ERROR bad wheel request\nEND\n";
            }
            synchronized (ACT_LOCK) {
                return runOnQueues("WHEEL", new String[] {w[0], w[1], w[2], w[3]}, REQUEST_TIMEOUT_MS / 2, true, true, "OK") + "END\n";
            }
        }
        if (line.startsWith("CLICK ") || line.startsWith("TYPE ")) {
            boolean click = line.startsWith("CLICK ");
            String[] target = line.substring(click ? 6 : 5).split("\t", click ? -1 : 4);
            if (target.length < (click ? 3 : 4)) {
                return "ERROR bad act request\nEND\n";
            }
            synchronized (ACT_LOCK) {
                return runOnQueues("ACT", new String[] {click ? "CLICK" : "TYPE", target[0], target[1], target[2],
                        click ? "" : target[3]}, REQUEST_TIMEOUT_MS / 2, true, true, "OK") + "END\n";
            }
        }
        return "ERROR unknown command\nEND\n";
    }

    /** One line of facts about this JVM. No paths or user names, so nothing personal leaves the client. */
    private static String info() {
        String main = System.getProperty("sun.java.command", "");
        int space = main.indexOf(' ');
        return "INFO\tagent=" + AGENT_VERSION
                + "\tjava.version=" + sanitize(System.getProperty("java.version", ""))
                + "\tjava.vendor=" + sanitize(System.getProperty("java.vendor", ""))
                + "\tos.name=" + sanitize(System.getProperty("os.name", ""))
                + "\tmain=" + sanitize(space > 0 ? main.substring(0, space) : main)
                + "\tappcontext=" + appContextAccessible()
                + "\tforms=" + sanitize(formsVersion) + "\n";
    }

    /** False on Java 9+ unless java.desktop opens sun.awt: the agent then cannot see Forms' own AWT context. */
    private static boolean appContextAccessible() {
        try {
            return !eventQueues().isEmpty();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private static String startRecording() {
        synchronized (RECORDED) {
            RECORDED.clear();
            overflowReported = false;
            if (recorder == null) {
                recorder = new FormsAgent(null, null, null, null, null, null);
                Toolkit.getDefaultToolkit().addAWTEventListener(recorder,
                        AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_MOTION_EVENT_MASK | AWTEvent.MOUSE_WHEEL_EVENT_MASK
                                | AWTEvent.KEY_EVENT_MASK);
            }
        }
        // Forms often handles shortcut keys (Enter, Ctrl+F11 ...) before the AWT listener sees them; every AWT context
        // has its own KeyboardFocusManager, so a dispatcher is added on each context's event thread.
        onAllQueues("@KEYS+");
        return "OK\n";
    }

    private static String drainRecording() {
        StringBuilder out = new StringBuilder();
        synchronized (RECORDED) {
            for (String line : RECORDED) {
                out.append(line).append('\n');
            }
            RECORDED.clear();
            overflowReported = false;
        }
        return out.toString();
    }

    private static void stopRecording() {
        onAllQueues("@KEYS-");
        synchronized (RECORDED) {
            if (recorder != null) {
                Toolkit.getDefaultToolkit().removeAWTEventListener(recorder);
                recorder = null;
            }
            RECORDED.clear();
        }
    }

    /** Screen bounds of the main Forms window (the largest showing top-level window without an owner), or NOTFOUND. */
    private static String mainWindowBounds() {
        return runOnQueues("BOUNDS", null, REQUEST_TIMEOUT_MS / 2, true, false, "BOUNDS");
    }

    /** Runs on a Forms event thread. */
    private void boundsOfMainWindow() {
        try {
            Window best = null;
            for (Window w : Window.getWindows()) {
                if (w.isShowing() && w.getOwner() == null
                        && (best == null || w.getWidth() * w.getHeight() > best.getWidth() * best.getHeight())) {
                    best = w;
                }
            }
            if (best != null) {
                java.awt.Point p = best.getLocationOnScreen();
                collected.append("BOUNDS\t").append(p.x).append('\t').append(p.y).append('\t')
                        .append(best.getWidth()).append('\t').append(best.getHeight()).append('\n');
            }
        } catch (RuntimeException e) {
            // reported as NOTFOUND
        } finally {
            done.countDown();
        }
    }

    /** The top-level window that owns {@code c}, following owners up from pop-ups and dialogs to the main window. */
    private static Window rootWindowOf(Component c) {
        Window w = c instanceof Window ? (Window) c : null;
        for (Component p = c; w == null && p != null; p = p.getParent()) {
            if (p instanceof Window) {
                w = (Window) p;
            }
        }
        while (w != null && w.getOwner() != null) {
            w = w.getOwner();
        }
        return w;
    }

    /** Posts a key-dispatcher install ({@code KEYS+}) or removal ({@code KEYS-}) to every AWT context's event thread. */
    private static void onAllQueues(String marker) {
        runOnQueues(marker, null, REQUEST_TIMEOUT_MS / 5, false, false, null);
    }

    /** Runs on a Forms event thread: adds or removes the recorder as a key dispatcher of this context's focus manager. */
    private void keyDispatcher(boolean add) {
        try {
            KeyboardFocusManager kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager();
            FormsAgent r;
            synchronized (RECORDED) {
                r = recorder;
            }
            if (r != null) {
                kfm.removeKeyEventDispatcher(r);
                if (add) {
                    kfm.addKeyEventDispatcher(r);
                }
            }
        } catch (RuntimeException ignored) {
            // best effort
        } finally {
            done.countDown();
        }
    }

    /** Key dispatcher hook: records, never consumes. */
    @Override
    public boolean dispatchKeyEvent(java.awt.event.KeyEvent e) {
        if (e.getID() == java.awt.event.KeyEvent.KEY_PRESSED) {
            record(e, "dispatcher");
        }
        return false;
    }

    /** The distinct event queues of every AWT context (Forms applets run in their own context). */
    private static java.util.List<EventQueue> eventQueues() throws ReflectiveOperationException {
        Class<?> appContext = Class.forName("sun.awt.AppContext");
        Set<?> contexts = (Set<?>) appContext.getMethod("getAppContexts").invoke(null);
        Object key = appContext.getField("EVENT_QUEUE_KEY").get(null);
        Method get = appContext.getMethod("get", Object.class);
        java.util.List<EventQueue> queues = new ArrayList<EventQueue>();
        for (Object ctx : new ArrayList<Object>(contexts)) {
            Object queue = get.invoke(ctx, key);
            if (queue instanceof EventQueue && !queues.contains(queue)) {
                queues.add((EventQueue) queue);
            }
        }
        return queues;
    }

    /**
     * Runs {@code op} on the event thread of every AWT context. With {@code firstHit} it returns the first answer
     * that starts with {@code accepted} (or DISABLED); otherwise it returns all answers joined. A context that does
     * not answer in time is skipped, except with {@code stopOnTimeout}: its task is still queued and may run later, so
     * trying the next context could perform a click or typing twice.
     */
    private static String runOnQueues(String op, String[] args, int timeoutMs, boolean firstHit,
                                      boolean stopOnTimeout, String accepted) {
        StringBuilder out = new StringBuilder();
        String firstError = null;
        int timeouts = 0;
        try {
            for (EventQueue queue : eventQueues()) {
                StringBuilder local = new StringBuilder();
                CountDownLatch latch = new CountDownLatch(1);
                queue.postEvent(new InvocationEvent(new Object(), new FormsAgent(null, null, local, latch, op, args)));
                if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                    timeouts++;
                    if (stopOnTimeout) {
                        return "ERROR timeout waiting for the Forms event thread\n";
                    }
                    continue;
                }
                String answer = local.toString();
                if (!firstHit) {
                    out.append(answer);
                } else if (answer.startsWith("ERROR")) {
                    if (firstError == null) {
                        firstError = answer; // another context may still have the component
                    }
                } else if (answer.startsWith("DISABLED") || (accepted != null && answer.startsWith(accepted))) {
                    return answer;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            String error = "ERROR " + sanitize(String.valueOf(e)) + "\n";
            return firstHit ? error : out.append(error).toString();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return firstHit ? "ERROR interrupted\n" : out.toString();
        }
        if (!firstHit) {
            return out.toString();
        }
        if (firstError != null) {
            return firstError;
        }
        return timeouts > 0 ? "ERROR timeout waiting for the Forms event thread\n" : "NOTFOUND\n";
    }

    /**
     * Runs on a Forms event thread: sends one key (press, typed for a plain character, release) with modifiers to the
     * component that has keyboard focus in this context, straight into the applet. No OS keyboard is used, so it works
     * whatever application the desktop has in front.
     */
    /** Runs on a Forms event thread: turns the wheel at a point relative to the main window (shift for sideways). */
    private void wheel() {
        try {
            int x = Integer.parseInt(args[0].trim());
            int y = Integer.parseInt(args[1].trim());
            String dir = args[2];
            int notches = Math.max(1, Integer.parseInt(args[3].trim()));
            Window best = null;
            for (Window w : Window.getWindows()) {
                if (w.isShowing() && w.getOwner() == null && (best == null || w.getWidth() * w.getHeight() > best.getWidth() * best.getHeight())) {
                    best = w;
                }
            }
            Component hit = best == null ? null : deepest(best, x, y);
            if (hit == null) {
                collected.append("NOTFOUND\n");
                return;
            }
            // the recorded wheel events were handled by the scroll box around the grid: aim at it, not at the field
            for (Component p = hit; p != null && p != best; p = p.getParent()) {
                if (p.getClass().getName().toLowerCase(java.util.Locale.ROOT).contains("scrollbox")) {
                    hit = p;
                    break;
                }
            }
            int lx = x;
            int ly = y;
            for (Component p = hit; p != null && p != best; p = p.getParent()) {
                lx -= p.getX();
                ly -= p.getY();
            }
            boolean sideways = "left".equals(dir) || "right".equals(dir);
            int rot = "down".equals(dir) || "right".equals(dir) ? 1 : -1;
            int mods = sideways ? InputEvent.SHIFT_MASK : 0;
            for (int i = 0; i < notches; i++) {
                hit.dispatchEvent(new java.awt.event.MouseWheelEvent(hit, java.awt.event.MouseWheelEvent.MOUSE_WHEEL,
                        System.currentTimeMillis(), mods, lx, ly, 0, false,
                        java.awt.event.MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, rot));
            }
            collected.append("OK ").append(x).append(' ').append(y).append(" 1 1\n");
        } catch (RuntimeException e) {
            collected.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } finally {
            done.countDown();
        }
    }

    /** The component the agent last focused, clicked or typed into: where a key goes when Forms has no focus owner. */
    private static volatile Component lastActed;

    private void key() {
        try {
            String name = args[0];
            int mods = 0;
            for (String m : args[1].split("\\+")) {
                switch (m.trim().toUpperCase(java.util.Locale.ROOT)) {
                    case "CTRL": mods |= InputEvent.CTRL_MASK; break;
                    case "SHIFT": mods |= InputEvent.SHIFT_MASK; break;
                    case "ALT": mods |= InputEvent.ALT_MASK; break;
                    case "CMD": mods |= InputEvent.META_MASK; break;
                    default: break;
                }
            }
            int code = keyCodeOf(name);
            if (code == KeyEvent.VK_UNDEFINED) {
                collected.append("ERROR unknown key ").append(sanitize(name)).append('\n');
                return;
            }
            Component owner = null;
            for (Window w : Window.getWindows()) {
                if (w.isShowing() && w.getFocusOwner() != null && (w.isFocused() || w.isActive())) {
                    owner = w.getFocusOwner();
                    break;
                }
            }
            if (owner == null) {
                for (Window w : Window.getWindows()) {
                    if (w.isShowing() && w.getFocusOwner() != null) {
                        owner = w.getFocusOwner();
                        break;
                    }
                }
            }
            if (owner == null) {
                // Forms is in the background (no window reports a focus owner): use the component that last had focus,
                // as typing already does, so a key reaches Forms without the user clicking in it first
                for (Window w : Window.getWindows()) {
                    Component recent = w.isShowing() ? w.getMostRecentFocusOwner() : null;
                    if (recent != null && recent != w && recent.isShowing()) {
                        owner = recent;
                        break;
                    }
                }
            }
            if (owner == null) {
                Component last = lastActed;
                if (last != null && last.isShowing()) {
                    owner = last;
                }
            }
            if (owner == null) {
                collected.append("NOTFOUND\n");
                return;
            }
            long when = System.currentTimeMillis();
            char ch = name.length() == 1 ? ((mods & InputEvent.SHIFT_MASK) != 0 ? Character.toUpperCase(name.charAt(0)) : name.charAt(0)) : KeyEvent.CHAR_UNDEFINED;
            owner.dispatchEvent(new KeyEvent(owner, KeyEvent.KEY_PRESSED, when, mods, code, ch));
            if (name.length() == 1 && (mods & (InputEvent.CTRL_MASK | InputEvent.ALT_MASK | InputEvent.META_MASK)) == 0) {
                owner.dispatchEvent(new KeyEvent(owner, KeyEvent.KEY_TYPED, when, mods, KeyEvent.VK_UNDEFINED, ch));
            }
            owner.dispatchEvent(new KeyEvent(owner, KeyEvent.KEY_RELEASED, when + 20, mods, code, ch));
            collected.append("OK\n");
        } catch (RuntimeException e) {
            collected.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } finally {
            done.countDown();
        }
    }

    private static int keyCodeOf(String name) {
        switch (name.toUpperCase(java.util.Locale.ROOT)) {
            case "TAB": return KeyEvent.VK_TAB;
            case "ENTER": return KeyEvent.VK_ENTER;
            case "ESC": return KeyEvent.VK_ESCAPE;
            case "UP": return KeyEvent.VK_UP;
            case "DOWN": return KeyEvent.VK_DOWN;
            case "LEFT": return KeyEvent.VK_LEFT;
            case "RIGHT": return KeyEvent.VK_RIGHT;
            case "PAGE_UP": return KeyEvent.VK_PAGE_UP;
            case "PAGE_DOWN": return KeyEvent.VK_PAGE_DOWN;
            case "HOME": return KeyEvent.VK_HOME;
            case "END": return KeyEvent.VK_END;
            case "INSERT": return KeyEvent.VK_INSERT;
            case "DELETE": return KeyEvent.VK_DELETE;
            case "BACKSPACE": return KeyEvent.VK_BACK_SPACE;
            default: break;
        }
        String u = name.toUpperCase(java.util.Locale.ROOT);
        if (u.matches("F([1-9]|1[0-2])")) {
            return KeyEvent.VK_F1 + Integer.parseInt(u.substring(1)) - 1;
        }
        return name.length() == 1 ? KeyEvent.getExtendedKeyCodeForChar(name.charAt(0)) : KeyEvent.VK_UNDEFINED;
    }

    /** Runs on a Forms event thread: focuses the n-th component with the given window and label. */
    private void focus() {
        try {
            int wanted = Integer.parseInt(args[2].trim());
            Component hit = locate(args[0], args[1], wanted);
            if (hit != null) {
                hit.requestFocusInWindow();
                lastActed = hit;
                collected.append("OK\n");
                return;
            }
            collected.append("NOTFOUND\n");
        } catch (RuntimeException e) {
            collected.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } finally {
            done.countDown();
        }
    }

    /** Runs on a Forms event thread: clicks or types into the n-th component with the given window and label. */
    private void act() {
        try {
            boolean click = "CLICK".equals(args[0]);
            int wanted = Integer.parseInt(args[3].trim());
            int[] seen = {0};
            for (Window window : Window.getWindows()) {
                if (!window.isShowing()) {
                    continue;
                }
                Component hit = findTarget(window, "", args[1], args[2], wanted, seen, false);
                if (hit == null) {
                    continue;
                }
                if (!hit.isEnabled()) {
                    collected.append("DISABLED\n");
                    return;
                }
                if (hit.getWidth() <= 0 || hit.getHeight() <= 0) {
                    collected.append("ERROR the component has no size\n");
                    return;
                }
                int[] at = originInWindow(hit);
                lastActed = hit;
                if (click) {
                    int cx = hit.getWidth() / 2;
                    int cy = hit.getHeight() / 2;
                    long when = System.currentTimeMillis();
                    int mask = InputEvent.BUTTON1_MASK;
                    hit.dispatchEvent(new MouseEvent(hit, MouseEvent.MOUSE_ENTERED, when, 0, cx, cy, 0, false));
                    hit.dispatchEvent(new MouseEvent(hit, MouseEvent.MOUSE_PRESSED, when, mask, cx, cy, 1, false,
                            MouseEvent.BUTTON1));
                    hit.dispatchEvent(new MouseEvent(hit, MouseEvent.MOUSE_RELEASED, when + 40, 0, cx, cy, 1, false,
                            MouseEvent.BUTTON1));
                    hit.dispatchEvent(new MouseEvent(hit, MouseEvent.MOUSE_CLICKED, when + 41, 0, cx, cy, 1, false,
                            MouseEvent.BUTTON1));
                } else {
                    hit.requestFocusInWindow();
                    String text = args[4];
                    for (int i = 0; i < text.length(); i++) {
                        typeChar(hit, text.charAt(i));
                    }
                }
                collected.append("OK ").append(at[0]).append(' ').append(at[1]).append(' ')
                        .append(hit.getWidth()).append(' ').append(hit.getHeight()).append('\n');
                return;
            }
            collected.append("NOTFOUND\n");
        } catch (RuntimeException e) {
            collected.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } finally {
            done.countDown();
        }
    }

    /** Runs on a Forms event thread: {@code WIN, id, title} for each showing Forms window; the id outlives a new title. */
    private void windows() {
        try {
            for (Window w : Window.getWindows()) {
                windowsIn(w);
            }
        } catch (RuntimeException e) {
            collected.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } finally {
            done.countDown();
        }
    }

    private void windowsIn(Component c) {
        if (!c.isShowing()) {
            return;
        }
        if ("WINDOW".equals(kindOf(c))) {
            collected.append("WIN\t").append(System.identityHashCode(c)).append('\t').append(sanitize(accessibleName(c))).append('\n');
        }
        if (c instanceof Container) {
            for (Component child : ((Container) c).getComponents()) {
                windowsIn(child);
            }
        }
    }

    /** Runs on a Forms event thread: lists the tab pages ({@code wanted == null}), or clicks the one of this name. */
    private void tabs(String window, String wanted) {
        try {
            java.util.Set<String> listed = new java.util.HashSet<String>();
            for (Window w : Window.getWindows()) {
                if (w.isShowing() && tabsIn(w, "", window, wanted, listed)) {
                    collected.append("OK\n");
                    return;
                }
            }
            if (wanted != null) {
                collected.append("NOTFOUND\n");
            }
        } catch (RuntimeException e) {
            collected.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } finally {
            done.countDown();
        }
    }

    /** True once the wanted tab was clicked. */
    private boolean tabsIn(Component c, String window, String wantWindow, String wanted, java.util.Set<String> listed) {
        if (!c.isShowing()) {
            return false;
        }
        String kind = kindOf(c);
        String current = "WINDOW".equals(kind) ? accessibleName(c) : window;
        AccessibleContext ac = c.getAccessibleContext();
        if (ac != null && ("TAB".equals(kind) || "page tab list".equalsIgnoreCase(roleOf(c)))) {
            AccessibleSelection selection = ac.getAccessibleSelection();
            for (int i = 0; i < ac.getAccessibleChildrenCount(); i++) {
                Accessible child = ac.getAccessibleChild(i);
                AccessibleContext cc = child == null ? null : child.getAccessibleContext();
                String name = cc == null || cc.getAccessibleName() == null ? "" : cc.getAccessibleName().trim();
                if (name.isEmpty()) {
                    continue;
                }
                if (wanted == null) {
                    // A tab bar can be met twice; only the first answers truthfully which tab is selected.
                    if (!listed.add(current + "\t" + name)) {
                        continue;
                    }
                    boolean selected = selection != null && selection.isAccessibleChildSelected(i)
                            || cc.getAccessibleStateSet().contains(javax.accessibility.AccessibleState.SELECTED);
                    collected.append("TABPAGE\t").append(sanitize(current)).append('\t').append(sanitize(name)).append('\t')
                            .append(selected).append('\t').append(originInWindow(c)[1]).append('\n');
                } else if (name.equalsIgnoreCase(wanted.trim())
                        && (wantWindow.isEmpty() || current.trim().equalsIgnoreCase(wantWindow.trim()))) {
                    javax.accessibility.AccessibleComponent page = cc.getAccessibleComponent();
                    java.awt.Rectangle r = page == null ? null : page.getBounds();
                    if (r == null || r.width <= 0 || r.height <= 0) {
                        continue;
                    }
                    // The tab strip is a component of its own inside the tab panel, and only it reacts to the mouse.
                    int x = r.x + r.width / 2;
                    int y = r.y + r.height / 2;
                    Component strip = c instanceof Container ? deepest(c, x, y) : null;
                    if (strip == null) {
                        strip = c;
                    }
                    int[] outer = originInWindow(c);
                    int[] inner = originInWindow(strip);
                    click(strip, x + outer[0] - inner[0], y + outer[1] - inner[1]);
                    return true;
                }
            }
        }
        if (c instanceof Container) {
            for (Component child : ((Container) c).getComponents()) {
                if (tabsIn(child, current, wantWindow, wanted, listed)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Press, release and click events at a point of a component; no OS mouse is used. */
    private static void click(Component target, int x, int y) {
        long when = System.currentTimeMillis();
        int mask = InputEvent.BUTTON1_MASK;
        target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_ENTERED, when, 0, x, y, 0, false));
        target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_PRESSED, when, mask, x, y, 1, false, MouseEvent.BUTTON1));
        target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_RELEASED, when + 40, 0, x, y, 1, false, MouseEvent.BUTTON1));
        target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_CLICKED, when + 41, 0, x, y, 1, false, MouseEvent.BUTTON1));
    }

    /** Press, typed and release for one character, as a keyboard would send them (Forms fields differ in which they use). */
    private static void typeChar(Component target, char ch) {
        if (Character.isISOControl(ch)) {
            return;
        }
        long when = System.currentTimeMillis();
        int code = KeyEvent.getExtendedKeyCodeForChar(ch);
        target.dispatchEvent(new KeyEvent(target, KeyEvent.KEY_PRESSED, when, 0, code, ch));
        target.dispatchEvent(new KeyEvent(target, KeyEvent.KEY_TYPED, when, 0, KeyEvent.VK_UNDEFINED, ch));
        target.dispatchEvent(new KeyEvent(target, KeyEvent.KEY_RELEASED, when, 0, code, ch));
    }

    /**
     * Label without the text Forms adds to a field that has the cursor: "List of Values" (grid cells), and in a flexfield
     * dialog "REQUIRED List Values: &lt;segment value description&gt;". Lets a step name just "Account" or "Account Alias".
     */
    private static final java.util.regex.Pattern LOV_SUFFIX =
            java.util.regex.Pattern.compile("(\\s+REQUIRED)?\\s*(?i:List (of )?Values)(:.*)?$");

    /** A button's mnemonic hint, such as "OK ALT O" or "Find alt i". */
    private static final java.util.regex.Pattern ALT_HINT = java.util.regex.Pattern.compile("(?i)\\s+ALT\\s+\\S$");

    private static String baseLabel(String label) {
        String t = label == null ? "" : label.trim();
        t = ALT_HINT.matcher(t).replaceFirst("");
        return LOV_SUFFIX.matcher(t).replaceFirst("").trim();
    }

    /**
     * Exact label first, then, for buttons only, a label that starts with the wanted text ("Approve" finds
     * "Approve..."). Recordings file many buttons under the outer frame although they sit in an inner window such
     * as "Requisitions - [New]", so such a target is also looked for in every window. Every fallback needs a
     * single match: it never guesses between two.
     */
    private static Component locate(String wantWindow, String wantLabel, int wantIndex) {
        Component hit = search(wantWindow, wantLabel, wantIndex, false);
        if (hit != null || wantIndex != 0) {
            return hit;
        }
        boolean outer = OUTER_FRAME.equalsIgnoreCase(wantWindow.trim());
        if (outer) {
            if (search(null, wantLabel, 0, false) != null) {
                return search(null, wantLabel, 1, false) == null ? search(null, wantLabel, 0, false) : null;
            }
        }
        if (baseLabel(wantLabel).isEmpty()) {
            return null;
        }
        for (String window : outer ? new String[] {wantWindow, null} : new String[] {wantWindow}) {
            Component first = search(window, wantLabel, 0, true);
            if (first != null) {
                return search(window, wantLabel, 1, true) == null ? first : null;
            }
        }
        return null;
    }

    private static Component search(String wantWindow, String wantLabel, int wantIndex, boolean partial) {
        int[] seen = {0};
        for (Window window : Window.getWindows()) {
            if (window.isShowing()) {
                Component hit = findTarget(window, "", wantWindow, wantLabel, wantIndex, seen, partial);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static boolean labelMatches(String kind, String label, String wanted, boolean partial) {
        String have = baseLabel(label);
        String want = baseLabel(wanted);
        return partial ? "BUTTON".equals(kind) && have.regionMatches(true, 0, want, 0, want.length())
                : have.equalsIgnoreCase(want);
    }

    /** A null {@code wantWindow} matches every window. */
    private static Component findTarget(Component c, String window, String wantWindow, String wantLabel,
                                        int wantIndex, int[] seen,
                                        boolean partial) {
        if (!c.isShowing() || isCovered(c)) {
            return null;
        }
        String label = accessibleName(c);
        String kind = kindOf(c);
        String currentWindow = "WINDOW".equals(kind) ? label : window;
        if (kind != null && !"WINDOW".equals(kind) && !"LABEL".equals(kind)
                && (wantWindow == null || currentWindow.trim().equalsIgnoreCase(wantWindow.trim()))
                && labelMatches(kind, label, wantLabel, partial)) {
            if (seen[0] == wantIndex) {
                return c;
            }
            seen[0]++;
        }
        if (c instanceof Container) {
            for (Component child : ((Container) c).getComponents()) {
                Component hit = findTarget(child, currentWindow, wantWindow, wantLabel, wantIndex, seen, partial);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    /** Recording: runs on the dispatching thread of whichever context received the event. */
    @Override
    public void eventDispatched(AWTEvent event) {
        record(event, "listener");
    }

    private static volatile String lastWheel;
    private static volatile int[] pressAt;
    private static volatile int[] dragFrom;

    private static void record(AWTEvent event, String origin) {
        try {
            String realWindow = "";
            String type;
            String value = "";
            boolean paste = false;
            if (event instanceof java.awt.event.MouseWheelEvent) {
                // a scroll of a grid or canvas: direction and notches; shift + wheel scrolls sideways
                java.awt.event.MouseWheelEvent w = (java.awt.event.MouseWheelEvent) event;
                int rot = w.getWheelRotation();
                if (rot == 0) {
                    return;
                }
                // one wheel turn is re-dispatched through several components (glass pane, scroll box, engine): keep one copy
                String srcName = event.getSource() == null ? "" : event.getSource().getClass().getName().toLowerCase();
                if (srcName.contains("glass") || srcName.contains("proxy")) {
                    return;
                }
                String wheelKey = w.getWhen() + ":" + rot + ":" + w.isShiftDown() + ":" + w.getX() + ":" + w.getY();
                if (wheelKey.equals(lastWheel)) {
                    return;
                }
                lastWheel = wheelKey;
                String dir = w.isShiftDown() ? (rot > 0 ? "right" : "left") : (rot > 0 ? "down" : "up");
                type = "SCROLL";
                value = dir + ":" + Math.abs(rot);
            } else if (event instanceof MouseEvent) {
                if (event.getID() == MouseEvent.MOUSE_MOVED || event.getID() == MouseEvent.MOUSE_ENTERED
                        || event.getID() == MouseEvent.MOUSE_DRAGGED) {
                    trackMenuHover((MouseEvent) event);
                    return;
                }
                MouseEvent me = (MouseEvent) event;
                if (event.getID() == MouseEvent.MOUSE_RELEASED) {
                    // a press that moved a good way before release is a drag (scrollbar thumb, splitter, drag and drop)
                    int[] from = pressAt;
                    dragFrom = from;
                    pressAt = null;
                    if (from == null || Math.hypot(me.getXOnScreen() - from[0], me.getYOnScreen() - from[1]) < 8) {
                        return;
                    }
                    type = "DRAG";
                } else if (event.getID() != MouseEvent.MOUSE_PRESSED) {
                    return;
                } else {
                    pressAt = new int[] {me.getXOnScreen(), me.getYOnScreen()};
                    type = "CLICK";
                    if (me.getButton() == MouseEvent.BUTTON3 || me.isPopupTrigger()) {
                        value = "right";
                    } else if (me.getClickCount() >= 2) {
                        value = "double";
                    }
                }
            } else if (event instanceof KeyEvent) {
                KeyEvent k = (KeyEvent) event;
                if (k.getID() == KeyEvent.KEY_TYPED) {
                    char ch = k.getKeyChar();
                    if (Character.isISOControl(ch) || k.isControlDown() || k.isAltDown()) {
                        return;
                    }
                    type = "CHAR";
                    value = String.valueOf(ch);
                } else if (k.getID() == KeyEvent.KEY_PRESSED && isPasteKey(k)) {
                    // a paste produces no typed characters: record the clipboard text as if it had been typed
                    String pasted = clipboardText();
                    if (pasted.isEmpty()) {
                        return;
                    }
                    type = "CHAR";
                    value = pasted;
                    paste = true;
                } else if (k.getID() == KeyEvent.KEY_PRESSED && isCommandKey(k)) {
                    type = "KEY";
                    value = keyName(k);
                } else {
                    return;
                }
            } else {
                return;
            }
            Object source = event.getSource();
            if (!(source instanceof Component)) {
                return;
            }
            Component c = (Component) source;
            String label = accessibleName(c);
            String kind = kindOf(c);
            Component[] target = {c}; // the control itself, also when the event came through a glass pane
            int[] at = {-1, -1};
            if (event instanceof MouseEvent) {
                Window root = rootWindowOf(c);
                if (root != null && root.isShowing()) {
                    java.awt.Point p = root.getLocationOnScreen();
                    MouseEvent me = (MouseEvent) event;
                    int sx = me.getXOnScreen();
                    int sy = me.getYOnScreen();
                    if (me instanceof java.awt.event.MouseWheelEvent && sx == 0 && sy == 0 && c.isShowing()) {
                        // trackpad wheel events carry no screen position: use the pointer position inside the component
                        java.awt.Point cp = c.getLocationOnScreen();
                        sx = cp.x + me.getX();
                        sy = cp.y + me.getY();
                    }
                    at = new int[] {sx - p.x, sy - p.y};
                    if ("DRAG".equals(type)) {
                        // the drag is recorded where it started; the value is where it ended
                        value = at[0] + "," + at[1];
                        int[] from = dragFrom;
                        at = new int[] {from[0] - p.x, from[1] - p.y};
                    }
                }
                if (label.isEmpty()) {
                    label = hintOf(c);
                }
                if ("CLICK".equals(type) && (label.isEmpty() || isGlass(c))) {
                    // clicks arrive through a glass pane with no name: find the real control under the pointer
                    String[] real = realTarget((MouseEvent) event, c, target);
                    if (real != null) {
                        label = real[0];
                        kind = real[1];
                        realWindow = real[2];
                    }
                }
                String[] menu = menuUnderPointer((MouseEvent) event);
                if (menu != null) {
                    // a menu item press arrives through the grab proxy with no name: name it, and add the menu
                    // titles that were only hovered (Forms opens a menu or submenu on hover, there is no press)
                    label = menu[0];
                    realWindow = ""; // a menu belongs to the main window, not to whatever lies under it
                    emitHoveredParents(menu, c);
                }
            }
            if ("CHAR".equals(type) && (looksSecret(label) || isPasswordField(c))) {
                value = "*";
            }
            // a click through the glass pane belongs to the window of the control under it, not of the glass pane
            String window = realWindow.isEmpty() ? windowTitleOf(c) : realWindow;
            long now = System.currentTimeMillis();
            String line = now + "\t" + type + "\t" + sanitize(window) + "\t"
                    + (kind == null ? "" : kind) + "\t"
                    + sanitize(label) + "\t" + sanitize(value) + "\t" + c.getClass().getName()
                    + "\t" + at[0] + "\t" + at[1] + "\t" + origin
                    + "\t" + ("CLICK".equals(type) || "CHAR".equals(type) ? gridInfo(target[0], label, kind) : "");
            synchronized (RECORDED) {
                if ("KEY".equals(type) || paste) {
                    // the listener and the dispatcher can both see one key press: keep the first
                    String id = type + value + window;
                    if (id.equals(lastKeyId) && now - lastKeyAt < 60) {
                        return;
                    }
                    lastKeyId = id;
                    lastKeyAt = now;
                }
                addRecorded(line);
            }
        } catch (RuntimeException ignored) {
            // recording is best effort and must never disturb Forms
        }
    }


    /**
     * The control under a mouse press, found by hit-testing the front-most component at the screen point (the event
     * itself came through a glass pane). Returns {label, kind, window} where kind is SCROLLBAR, TAB or a known kind; scroll
     * bars get no label (replayed by position), tabs are named by the accessible child under the pointer.
     */
    private static String[] realTarget(MouseEvent e, Component from, Component[] target) {
        try {
            Window root = rootWindowOf(from);
            if (root == null || !root.isShowing()) {
                return null;
            }
            java.awt.Point o = root.getLocationOnScreen();
            int lx = e.getXOnScreen() - o.x;
            int ly = e.getYOnScreen() - o.y;
            Component hit = deepest(root, lx, ly);
            if (hit == null) {
                return null;
            }
            for (Component p = hit; p != null && !(p instanceof Window); p = p.getParent()) {
                String type = p.getClass().getName();
                String lower = type.toLowerCase(java.util.Locale.ROOT);
                String role = roleOf(p).toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("scrollbar") || role.equals("scroll bar")) {
                    return new String[] {"", "SCROLLBAR", windowTitleOf(p)};
                }
                java.awt.Point pl = p.getLocationOnScreen();
                if ((lower.contains("tab") && !lower.contains("table")) || role.equals("page tab list") || role.equals("page tab")) {
                    String tab = accessibleChildNameAt(p, e.getXOnScreen() - pl.x, e.getYOnScreen() - pl.y);
                    if (!tab.isEmpty()) {
                        return new String[] {tab, "TAB", windowTitleOf(p)};
                    }
                }
                String kind = kindOf(type);
                if (kind != null && !"WINDOW".equals(kind) && !"LABEL".equals(kind)) {
                    String name = accessibleName(p);
                    if (name.isEmpty()) {
                        name = textOf(p, kind).trim();
                    }
                    if (!name.isEmpty()) {
                        target[0] = p;
                        return new String[] {name, kind, windowTitleOf(p)};
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // best effort
        }
        return null;
    }

    /**
     * Where a control sits in a multi-record block: {@code row:n}, counted from 1 among the same-named controls above
     * one another; for a check box also {@code state} (before this click), {@code ticked}, {@code lines} (enabled boxes,
     * one for each row holding a line) and {@code rows}. Empty for a control that is not in a block.
     */
    private static String gridInfo(Component c, String label, String kind) {
        try {
            if (label == null || label.isEmpty() || !("FIELD".equals(kind) || "CHECK".equals(kind)) || !c.isShowing()) {
                return "";
            }
            Component block = c.getParent();
            while (block != null && !(block instanceof Window) && !"WINDOW".equals(kindOf(block))) {
                block = block.getParent();
            }
            List<Component> column = new ArrayList<Component>();
            sameColumn(block, label, kind, c.getLocationOnScreen().x, column);
            if (!column.contains(c) || (column.size() < 2 && !"CHECK".equals(kind))) {
                return "";
            }
            int y = c.getLocationOnScreen().y;
            int row = 1;
            int lines = 0;
            int ticked = 0;
            for (Component other : column) {
                if (other.getLocationOnScreen().y < y) {
                    row++;
                }
                if ("CHECK".equals(kind) && other.isEnabled()) {
                    lines++;
                    if ("true".equals(textOf(other, kind))) {
                        ticked++;
                    }
                }
            }
            return "CHECK".equals(kind)
                    ? "row:" + row + ";state:" + textOf(c, kind) + ";ticked:" + ticked + ";lines:" + lines + ";rows:" + column.size()
                    : "row:" + row;
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** The showing controls of this kind and name whose left edge is (almost) at {@code x}. */
    private static void sameColumn(Component c, String label, String kind, int x, List<Component> out) {
        if (c == null || !c.isShowing() || isCovered(c)) {
            return;
        }
        if (kind.equals(kindOf(c)) && label.equals(accessibleName(c)) && Math.abs(c.getLocationOnScreen().x - x) <= 4) {
            out.add(c);
        }
        if (c instanceof Container) {
            for (Component child : ((Container) c).getComponents()) {
                sameColumn(child, label, kind, x, out);
            }
        }
    }

    /** Name of the accessible child of {@code c} at the point (tabs of a tab bar), or empty. */
    private static String accessibleChildNameAt(Component c, int x, int y) {
        try {
            AccessibleContext ac = c.getAccessibleContext();
            javax.accessibility.AccessibleComponent acomp = ac == null ? null : ac.getAccessibleComponent();
            if (acomp != null) {
                Accessible a = acomp.getAccessibleAt(new java.awt.Point(x, y));
                AccessibleContext cc = a == null ? null : a.getAccessibleContext();
                String n = cc == null ? null : cc.getAccessibleName();
                if (n != null && !n.trim().isEmpty()) {
                    return n.trim();
                }
            }
            if (ac != null) {
                for (int i = 0; i < ac.getAccessibleChildrenCount(); i++) {
                    Accessible a = ac.getAccessibleChild(i);
                    AccessibleContext cc = a == null ? null : a.getAccessibleContext();
                    javax.accessibility.AccessibleComponent cb = cc == null ? null : cc.getAccessibleComponent();
                    if (cb != null && cb.getBounds().contains(x, y) && cc.getAccessibleName() != null
                            && !cc.getAccessibleName().trim().isEmpty()) {
                        return cc.getAccessibleName().trim();
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // best effort
        }
        return "";
    }

    // ---- menu path tracking: Forms opens menus and submenus on hover, so only the last item is ever pressed ----

    /** Hovered menu entries in the order their menus opened: key = the item's parent, value = {label, x, y, emitted}. */
    private static final java.util.LinkedHashMap<Component, Object[]> TRAIL = new java.util.LinkedHashMap<Component, Object[]>();
    private static volatile long lastHoverAt;

    private static boolean isGlass(Component c) {
        return c.getClass().getName().indexOf("Glass") >= 0;
    }

    private static boolean menuClass(Component c) {
        return c.getClass().getName().toLowerCase(java.util.Locale.ROOT).indexOf("menu") >= 0;
    }

    /** Deepest visible, non-glass component at (x, y) of {@code c}'s own coordinates, or null. */
    private static Component deepest(Component c, int x, int y) {
        if (isGlass(c)) {
            return null;
        }
        if (c instanceof Container) {
            Component[] kids = ((Container) c).getComponents();
            for (int i = 0; i < kids.length; i++) {
                Component k = kids[i];
                if (k.isVisible() && k.getBounds().contains(x, y)) {
                    Component r = deepest(k, x - k.getX(), y - k.getY());
                    if (r != null) {
                        return r;
                    }
                }
            }
        }
        return c;
    }

    /**
     * The named menu item under a screen point: {label, x, y} (window-relative centre) plus the item itself, or null
     * when the pointer is not on a menu entry. Returns {label, x, y, item-parent as Object}.
     */
    private static Object[] menuItemAt(int sx, int sy, Component from) {
        Window root = rootWindowOf(from);
        for (Window w : Window.getWindows()) {
            try {
                if (!w.isShowing() || !w.getBounds().contains(sx, sy)) {
                    continue;
                }
                java.awt.Point o = w.getLocationOnScreen();
                Component hit = deepest(w, sx - o.x, sy - o.y);
                for (Component p = hit; p != null && p != w; p = p.getParent()) {
                    if (!menuClass(p)) {
                        continue;
                    }
                    String text = textOf(p, "");
                    if (text == null || text.trim().isEmpty()) {
                        text = accessibleName(p);
                    }
                    if (text != null && !text.trim().isEmpty() && text.length() < 80 && p.getParent() != null) {
                        java.awt.Point pl = p.getLocationOnScreen();
                        java.awt.Point ro = root != null && root.isShowing() ? root.getLocationOnScreen() : new java.awt.Point(0, 0);
                        return new Object[] {text.trim(), pl.x + p.getWidth() / 2 - ro.x, pl.y + p.getHeight() / 2 - ro.y,
                                p.getParent(), p};
                    }
                }
            } catch (RuntimeException ignored) {
                // next window
            }
        }
        return null;
    }

    /** Remembers the menu entry under the pointer (one per menu level), forgetting menus that have closed. */
    private static void trackMenuHover(MouseEvent e) {
        long now = System.currentTimeMillis();
        if (now - lastHoverAt < 30) {
            return;
        }
        lastHoverAt = now;
        Object[] item = menuItemAt(e.getXOnScreen(), e.getYOnScreen(), (Component) e.getSource());
        if (item == null) {
            return;
        }
        synchronized (TRAIL) {
            java.util.Iterator<java.util.Map.Entry<Component, Object[]>> it = TRAIL.entrySet().iterator();
            while (it.hasNext()) {
                if (!it.next().getKey().isShowing()) {
                    it.remove();
                }
            }
            Component level = (Component) item[3];
            Object[] old = TRAIL.get(level);
            boolean same = old != null && old[0].equals(item[0]);
            // hovering back to an earlier level closes the deeper ones
            boolean drop = false;
            java.util.Iterator<java.util.Map.Entry<Component, Object[]>> it2 = TRAIL.entrySet().iterator();
            while (it2.hasNext()) {
                java.util.Map.Entry<Component, Object[]> en = it2.next();
                if (drop) {
                    it2.remove();
                } else if (en.getKey() == level) {
                    drop = !same;
                }
            }
            if (!same) {
                TRAIL.put(level, new Object[] {item[0], item[1], item[2], Boolean.FALSE});
            }
        }
    }

    /** The menu entry a press lands on, with its window-relative position, or null. Result: {label, x, y, level, item}. */
    private static String[] menuUnderPointer(MouseEvent e) {
        Object[] item = menuItemAt(e.getXOnScreen(), e.getYOnScreen(), (Component) e.getSource());
        if (item == null) {
            return null;
        }
        return new String[] {(String) item[0], String.valueOf(item[1]), String.valueOf(item[2]), null, null,
                Integer.toString(System.identityHashCode(item[3]))};
    }

    /** Records a click for each hovered menu level above the pressed item that was not pressed itself. */
    private static void emitHoveredParents(String[] pressed, Component source) {
        long now = System.currentTimeMillis();
        java.util.List<Object[]> parents = new ArrayList<Object[]>();
        synchronized (TRAIL) {
            for (java.util.Map.Entry<Component, Object[]> en : TRAIL.entrySet()) {
                if (Integer.toString(System.identityHashCode(en.getKey())).equals(pressed[5])) {
                    break;
                }
                Object[] v = en.getValue();
                if (!Boolean.TRUE.equals(v[3])) {
                    parents.add(v);
                    v[3] = Boolean.TRUE;
                }
            }
            // the pressed item closes (or opens) the menu: what was hovered is now consumed
            TRAIL.clear();
        }
        String window = windowTitleOf(source);
        long ts = now - parents.size();
        for (Object[] v : parents) {
            String line = (ts++) + "\tCLICK\t" + sanitize(window) + "\tMENU\t" + sanitize((String) v[0]) + "\t\t"
                    + source.getClass().getName() + "\t" + v[1] + "\t" + v[2] + "\thover";
            addRecorded(line);
        }
    }

    /** Adds a recorded line; when the buffer is full, says so once (the framework logs ERROR lines) instead of dropping silently. */
    private static void addRecorded(String line) {
        synchronized (RECORDED) {
            if (RECORDED.size() < MAX_RECORDED) {
                RECORDED.add(line);
            } else if (!overflowReported) {
                overflowReported = true;
                RECORDED.add("ERROR recording buffer full: later events are dropped until it is drained");
            }
        }
    }

    private static boolean isCommandKey(KeyEvent k) {
        int code = k.getKeyCode();
        if (code == KeyEvent.VK_CONTROL || code == KeyEvent.VK_SHIFT || code == KeyEvent.VK_ALT
                || code == KeyEvent.VK_META || code == KeyEvent.VK_ALT_GRAPH) {
            return false;
        }
        if (k.isControlDown() || k.isAltDown()) {
            return true;
        }
        return code == KeyEvent.VK_TAB || code == KeyEvent.VK_ENTER || code == KeyEvent.VK_ESCAPE
                || (code >= KeyEvent.VK_F1 && code <= KeyEvent.VK_F12)
                || code == KeyEvent.VK_UP || code == KeyEvent.VK_DOWN || code == KeyEvent.VK_LEFT
                || code == KeyEvent.VK_RIGHT || code == KeyEvent.VK_PAGE_UP || code == KeyEvent.VK_PAGE_DOWN
                || code == KeyEvent.VK_HOME || code == KeyEvent.VK_END || code == KeyEvent.VK_INSERT
                || code == KeyEvent.VK_DELETE || code == KeyEvent.VK_BACK_SPACE;
    }

    /** Ctrl+V, Cmd+V (macOS) or Shift+Insert: the ways a person pastes into a Forms field. */
    private static boolean isPasteKey(KeyEvent k) {
        int code = k.getKeyCode();
        return (code == KeyEvent.VK_V && (k.isControlDown() || k.isMetaDown()) && !k.isAltDown())
                || (code == KeyEvent.VK_INSERT && k.isShiftDown() && !k.isControlDown());
    }

    /** The clipboard text at the moment of a paste (one line, at most 500 characters), or empty when it is not text. */
    private static String clipboardText() {
        try {
            java.awt.datatransfer.Clipboard cb = java.awt.Toolkit.getDefaultToolkit().getSystemClipboard();
            if (!cb.isDataFlavorAvailable(java.awt.datatransfer.DataFlavor.stringFlavor)) {
                return "";
            }
            String text = String.valueOf(cb.getData(java.awt.datatransfer.DataFlavor.stringFlavor));
            text = text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim();
            return text.length() > 500 ? text.substring(0, 500) : text;
        } catch (Exception | LinkageError e) {
            return "";
        }
    }

    private static String keyName(KeyEvent k) {
        StringBuilder name = new StringBuilder();
        if (k.isControlDown()) {
            name.append("Ctrl+");
        }
        if (k.isAltDown()) {
            name.append("Alt+");
        }
        if (k.isShiftDown()) {
            name.append("Shift+");
        }
        // getKeyText returns symbols on macOS (a backspace arrow, a return arrow ...): use plain English names
        switch (k.getKeyCode()) {
            case KeyEvent.VK_BACK_SPACE: return name.append("Backspace").toString();
            case KeyEvent.VK_ENTER: return name.append("Enter").toString();
            case KeyEvent.VK_TAB: return name.append("Tab").toString();
            case KeyEvent.VK_ESCAPE: return name.append("Escape").toString();
            case KeyEvent.VK_DELETE: return name.append("Delete").toString();
            case KeyEvent.VK_UP: return name.append("Up").toString();
            case KeyEvent.VK_DOWN: return name.append("Down").toString();
            case KeyEvent.VK_LEFT: return name.append("Left").toString();
            case KeyEvent.VK_RIGHT: return name.append("Right").toString();
            case KeyEvent.VK_PAGE_UP: return name.append("Page Up").toString();
            case KeyEvent.VK_PAGE_DOWN: return name.append("Page Down").toString();
            case KeyEvent.VK_HOME: return name.append("Home").toString();
            case KeyEvent.VK_END: return name.append("End").toString();
            case KeyEvent.VK_INSERT: return name.append("Insert").toString();
            default: return name.append(KeyEvent.getKeyText(k.getKeyCode())).toString();
        }
    }

    /** Field names that suggest a secret: what is typed there is never recorded. */
    private static boolean looksSecret(String label) {
        return label.toLowerCase(java.util.Locale.ROOT).matches(".*\\b(pass\\w*|pwd|secret|token|pin|answer)\\b.*");
    }

    /** A password component is recognised by its class or accessible role, not only by its label. */
    private static boolean isPasswordField(Component c) {
        return c.getClass().getName().toLowerCase(java.util.Locale.ROOT).contains("password")
                || "password text".equalsIgnoreCase(roleOf(c));
    }

    private static String windowTitleOf(Component c) {
        for (Component p = c; p != null; p = p.getParent()) {
            if ("WINDOW".equals(kindOf(p))) {
                return accessibleName(p);
            }
        }
        // menus, drop-downs and pop-ups live in their own top-level window: use the main window's title
        Window root = rootWindowOf(c);
        if (root != null && isOuterFrame(root)) {
            return OUTER_FRAME;
        }
        if (root instanceof java.awt.Frame) {
            return String.valueOf(((java.awt.Frame) root).getTitle());
        }
        if (root instanceof java.awt.Dialog) {
            return String.valueOf(((java.awt.Dialog) root).getTitle());
        }
        return "";
    }

    /** A name for a clicked component that has no accessible name: its text, tool tip or the text of a near parent. */
    private static String hintOf(Component c) {
        int depth = 0;
        for (Component p = c; p != null && depth < 4; p = p.getParent(), depth++) {
            String text = textOf(p, "");
            if (text != null && !text.trim().isEmpty() && text.length() < 80) {
                return text.trim();
            }
            try {
                Object tip = p.getClass().getMethod("getToolTipText").invoke(p);
                if (tip != null && !tip.toString().trim().isEmpty()) {
                    return tip.toString().trim();
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // next parent
            }
            String name = accessibleName(p);
            if (!name.isEmpty()) {
                return name;
            }
        }
        return "";
    }

    /** Runs on a Forms event thread: the names of the mouse cursors set on the showing components (read-only). */
    private void collectCursors() {
        try {
            java.util.Set<String> names = new java.util.TreeSet<String>();
            for (Window window : Window.getWindows()) {
                cursors(window, names);
            }
            for (String name : names) {
                collected.append("CURSOR\t").append(sanitize(name)).append('\n');
            }
        } catch (RuntimeException e) {
            collected.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } finally {
            done.countDown();
        }
    }

    private static void cursors(Component c, java.util.Set<String> names) {
        if (!c.isShowing()) {
            return;
        }
        names.add(c.getCursor().getName());
        if (c instanceof java.awt.Container) {
            for (Component child : ((java.awt.Container) c).getComponents()) {
                cursors(child, names);
            }
        }
    }

    /** Collects the visible components of every AWT context (Forms runs in its own applet context). */
    private static String snapshot() {
        return runOnQueues("SNAPSHOT", null, REQUEST_TIMEOUT_MS / 2, false, false, null);
    }

    /** Runs on a Forms event-dispatch thread, so {@link Window#getWindows()} sees Forms' own windows. */
    private void collect() {
        try {
            Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            for (Window window : Window.getWindows()) {
                if (window.isShowing()) {
                    walk(window, "", focus, collected);
                }
            }
        } catch (RuntimeException e) {
            collected.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } finally {
            done.countDown();
        }
    }

    /**
     * Forms keeps the canvases of the other sub-tabs "showing", stacked behind the open one; only their order says which
     * is on top (child 0 is painted last). True for a canvas that a canvas above it covers completely.
     */
    private static boolean isCovered(Component c) {
        Container parent = c.getParent();
        if (parent == null || !isCanvas(c)) {
            return false;
        }
        for (Component above : parent.getComponents()) {
            if (above == c) {
                return false;
            }
            if (above.isVisible() && isCanvas(above) && above.getBounds().contains(c.getBounds())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCanvas(Component c) {
        return c.getClass().getName().endsWith(".FScrollBox");
    }

    private static void walk(Component c, String window, Component focus, StringBuilder out) {
        if (!c.isShowing() || isCovered(c)) {
            return;
        }
        String label = accessibleName(c);
        String type = c.getClass().getName();
        String kind = kindOf(c);
        if (formsVersion.isEmpty() && type.startsWith("oracle.forms.")) {
            Package pkg = c.getClass().getPackage();
            String version = pkg == null ? null : pkg.getImplementationVersion();
            formsVersion = version == null ? "unversioned" : version;
        }
        String role = roleOf(c);
        if (kind == null && isInterestingRole(role)) {
            kind = "UNKNOWN";
        }
        String currentWindow = "WINDOW".equals(kind) ? label : window;
        if (kind != null && (!"BUTTON".equals(kind) || !label.isEmpty())) {
            int[] origin = originInWindow(c);
            out.append(kind).append('\t')
                    .append(sanitize(currentWindow)).append('\t')
                    .append(sanitize(label)).append('\t')
                    .append(sanitize(textOf(c, kind))).append('\t')
                    .append(origin[0]).append('\t').append(origin[1]).append('\t')
                    .append(c.getWidth()).append('\t').append(c.getHeight()).append('\t')
                    .append(c.isEnabled()).append('\t')
                    .append(c == focus).append('\t')
                    .append(type).append('\t')
                    .append(sanitize(role)).append('\n');
        }
        if (type.endsWith(".ListView")) {
            emitRows(c, currentWindow, type, out);
        } else if (type.endsWith(".LWMenuBar")) {
            emitMenuItems(c.getAccessibleContext(), "", true, currentWindow, type, out, 0);
        } else if (type.endsWith(".VTList") && ("Function List".equals(label)
                || label.isEmpty() && currentWindow.startsWith("Navigator"))) {
            // some sessions leave the menu list unnamed; the other list beside it (Top Ten) always has a name
            emitMenuRows(c, currentWindow, type, out);
        }
        if (c instanceof Container) {
            for (Component child : ((Container) c).getComponents()) {
                walk(child, currentWindow, focus, out);
            }
        }
    }

    /**
     * List-of-values / list rows: one {@code ROW} line per row (label = row text such as
     * {@code Code:D1 Name:Singapore Distribution Center}, text = {@code selected} for the highlighted row,
     * y = row index). Padding rows ("....") are skipped.
     */
    private static void emitRows(Component list, String window, String type, StringBuilder out) {
        try {
            AccessibleContext ac = list.getAccessibleContext();
            AccessibleSelection selection = ac.getAccessibleSelection();
            int count = Math.min(ac.getAccessibleChildrenCount(), MAX_ROWS);
            for (int i = 0; i < count; i++) {
                Accessible child = ac.getAccessibleChild(i);
                AccessibleContext cc = child == null ? null : child.getAccessibleContext();
                String name = cc == null ? null : cc.getAccessibleName();
                if (name == null || name.trim().isEmpty() || name.startsWith(".....")) {
                    continue;
                }
                boolean selected = selection != null && selection.isAccessibleChildSelected(i);
                out.append("ROW\t").append(sanitize(window)).append('\t').append(sanitize(name)).append('\t')
                        .append(selected ? "selected" : "").append("\t0\t").append(i).append("\t0\t0\ttrue\tfalse\t")
                        .append(type).append('\n');
            }
        } catch (RuntimeException ignored) {
            // rows are best effort
        }
    }

    /**
     * The Navigator menu: one {@code ROW} per entry, label = the text with its leading {@code +}/{@code -} and indent,
     * with its rectangle in the main window; enabled = the entry is inside the visible part of the list.
     */
    private static void emitMenuRows(Component list, String window, String type, StringBuilder out) {
        try {
            Component content = menuContent(list);
            if (content == null) {
                return;
            }
            int[] view = originInWindow(list);
            int[] origin = originInWindow(content);
            AccessibleContext ac = list.getAccessibleContext();
            AccessibleSelection selection = ac.getAccessibleSelection();
            int count = Math.min(ac.getAccessibleChildrenCount(), MAX_ROWS);
            for (int i = 0; i < count; i++) {
                Accessible child = ac.getAccessibleChild(i);
                AccessibleContext cc = child == null ? null : child.getAccessibleContext();
                javax.accessibility.AccessibleComponent box = cc == null ? null : cc.getAccessibleComponent();
                String name = cc == null ? null : cc.getAccessibleName();
                if (box == null || name == null || name.trim().isEmpty()) {
                    continue;
                }
                java.awt.Rectangle r = box.getBounds();
                int x = origin[0] + r.x;
                int y = origin[1] + r.y;
                boolean visible = y >= view[1] && y + r.height <= view[1] + list.getHeight();
                boolean selected = selection != null && selection.isAccessibleChildSelected(i);
                out.append("ROW\t").append(sanitize(window)).append('\t').append(sanitize(name)).append('\t')
                        .append(selected ? "selected" : "").append('\t').append(x).append('\t').append(y).append('\t')
                        .append(r.width).append('\t').append(r.height).append('\t').append(visible).append("\tfalse\t")
                        .append(type).append('\n');
            }
        } catch (RuntimeException ignored) {
            // rows are best effort
        }
    }

    /**
     * One {@code MENUITEM} line per menu entry of the current form: label = its path such as
     * {@code File > Switch Responsibility...}, enabled = not greyed out. Entries the form hides are left out.
     */
    private static void emitMenuItems(AccessibleContext parent, String path, boolean parentEnabled, String window,
                                      String type, StringBuilder out, int depth) {
        try {
            for (int i = 0; i < parent.getAccessibleChildrenCount(); i++) {
                Accessible child = parent.getAccessibleChild(i);
                AccessibleContext cc = child == null ? null : child.getAccessibleContext();
                String name = cc == null ? null : cc.getAccessibleName();
                if (name == null || name.trim().isEmpty() || (child instanceof Component && !((Component) child).isVisible())) {
                    continue;
                }
                String itemPath = (path.isEmpty() ? "" : path + " > ") + menuName(name);
                boolean enabled = parentEnabled && (!(child instanceof Component) || ((Component) child).isEnabled());
                out.append("MENUITEM\t").append(sanitize(window)).append('\t').append(sanitize(itemPath))
                        .append("\t\t0\t0\t0\t0\t").append(enabled).append("\tfalse\t").append(type).append('\n');
                if (depth < 3) {
                    emitMenuItems(cc, itemPath, enabled, window, type, out, depth + 1);
                }
            }
        } catch (RuntimeException ignored) {
            // menu entries are best effort
        }
    }

    /** {@code "File ALT F"} and {@code "Open mnemonic O"} without the shortcut hint. */
    private static String menuName(String name) {
        return name.trim().replaceAll("\\s+(ALT|mnemonic)\\s+\\S$", "");
    }

    /** Runs on a Forms event thread: triggers the menu entry at the path in {@code args[0]}; no mouse is used. */
    private void menu() {
        try {
            String[] names = args[0].split(">");
            for (Window window : Window.getWindows()) {
                Component bar = window.isShowing() ? menuBar(window) : null;
                if (bar == null) {
                    continue;
                }
                AccessibleContext at = bar.getAccessibleContext();
                boolean enabled = true;
                for (String wanted : names) {
                    Accessible found = null;
                    for (int i = 0; i < at.getAccessibleChildrenCount() && found == null; i++) {
                        Accessible child = at.getAccessibleChild(i);
                        AccessibleContext cc = child == null ? null : child.getAccessibleContext();
                        String name = cc == null ? null : cc.getAccessibleName();
                        if (name != null && (!(child instanceof Component) || ((Component) child).isVisible())
                                && plain(menuName(name)).equalsIgnoreCase(plain(wanted))) {
                            found = child;
                        }
                    }
                    if (found == null) {
                        collected.append("NOTFOUND\n");
                        return;
                    }
                    enabled &= !(found instanceof Component) || ((Component) found).isEnabled();
                    at = found.getAccessibleContext();
                }
                if (!enabled) {
                    collected.append("DISABLED\n");
                    return;
                }
                javax.accessibility.AccessibleAction action = at.getAccessibleAction();
                collected.append(action != null && action.doAccessibleAction(0) ? "OK\n" : "ERROR no menu action\n");
                return;
            }
            collected.append("NOTFOUND\n");
        } catch (RuntimeException e) {
            collected.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } finally {
            done.countDown();
        }
    }

    private static String plain(String name) {
        String s = name.trim();
        return s.endsWith("...") ? s.substring(0, s.length() - 3).trim() : s;
    }

    private static Component menuBar(Component c) {
        if (c.getClass().getName().endsWith(".LWMenuBar")) {
            return c;
        }
        if (c instanceof Container) {
            for (Component child : ((Container) c).getComponents()) {
                Component found = menuBar(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Component menuContent(Component c) {
        if (c.getClass().getName().endsWith("LWDataSourceList$Content")) {
            return c;
        }
        if (c instanceof Container) {
            for (Component child : ((Container) c).getComponents()) {
                Component found = menuContent(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** Maps a Forms/EWT component class name to a coarse kind; {@code null} = not interesting. */
    /** Kind of a component; an untyped top-level AWT window with a title (a DFF / KFF pop-up) counts as a window too. */
    private static String kindOf(Component c) {
        String k = kindOf(c.getClass().getName());
        if (k == null && isOuterFrame(c)) {
            return "WINDOW";
        }
        return k;
    }

    /** Name of the outer Forms frame. Its real title differs per instance ("Oracle Applications - EBSDB"), so it is never used. */
    static final String OUTER_FRAME = "Forms main frame";

    private static boolean isOuterFrame(Component c) {
        return c instanceof Window && !isMenuClass(c) && kindOf(c.getClass().getName()) == null
                && (c instanceof java.awt.Frame || c instanceof java.awt.Dialog);
    }

    private static boolean isMenuClass(Component c) {
        String n = c.getClass().getName().toLowerCase(java.util.Locale.ROOT);
        return n.contains("menu") || n.contains("popup") || n.contains("glass") || n.contains("tooltip");
    }

    private static String kindOf(String type) {
        // frames and dialogs of any Forms client generation (ExtendedFrame, AlertDialog, plain AWT or Swing dialogs)
        boolean window = type.endsWith("ExtendedFrame") || type.endsWith("ExtendedDialog") || type.endsWith("FWindow")
                || (broadWindows && (type.endsWith("Frame") || type.endsWith("Dialog")));
        if (window) {
            return "WINDOW";
        }
        if (type.contains("TextField") || type.contains("TextArea")
                || type.endsWith("DynamicPrompt") || type.endsWith("DisplayItem")) {
            return "FIELD";
        }
        if (type.contains("PopList") || type.contains("Choice") || type.contains("ComboBox")) {
            return "LIST";
        }
        if (type.contains("Checkbox") || type.contains("CheckBox") || type.contains("Radio")) {
            return "CHECK";
        }
        if (type.endsWith("Button")) {
            return "BUTTON";
        }
        if (type.endsWith("Label")) {
            return "LABEL";
        }
        if (type.contains("Tab") && !type.contains("Table")) {
            return "TAB";
        }
        return null;
    }

    private static String accessibleName(Component c) {
        if (isOuterFrame(c)) {
            return OUTER_FRAME;
        }
        try {
            AccessibleContext ac = c.getAccessibleContext();
            if (ac != null) {
                String name = ac.getAccessibleName();
                if (name == null || name.trim().isEmpty()) {
                    name = ac.getAccessibleDescription();
                }
                if (name != null) {
                    return name.trim();
                }
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        // a DFF / KFF pop-up has no accessible name: its title bar text is the AWT title
        try {
            String title = c instanceof java.awt.Dialog ? ((java.awt.Dialog) c).getTitle()
                    : c instanceof java.awt.Frame ? ((java.awt.Frame) c).getTitle() : null;
            if (title != null && !title.trim().isEmpty()) {
                return title.trim();
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        return "";
    }

    private static String roleOf(Component c) {
        try {
            AccessibleContext ac = c.getAccessibleContext();
            return ac == null || ac.getAccessibleRole() == null ? "" : ac.getAccessibleRole().toString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Roles worth reporting even when the class name is not recognised (so the framework can learn the class). */
    private static boolean isInterestingRole(String role) {
        String r = role.toLowerCase(java.util.Locale.ROOT);
        return r.equals("text") || r.equals("password text") || r.equals("push button") || r.equals("check box")
                || r.equals("combo box") || r.equals("label") || r.equals("toggle button");
    }

    private static String textOf(Component c, String kind) {
        if ("WINDOW".equals(kind)) {
            return "";
        }
        String[] accessors = "CHECK".equals(kind) ? new String[] {"getState", "isSelected"}
                : "LIST".equals(kind) ? new String[] {"getText", "getSelectedItem"}
                : new String[] {"getText", "getLabel"};
        for (String name : accessors) {
            try {
                Object v = c.getClass().getMethod(name).invoke(c);
                if (v != null) {
                    return v.toString();
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // try the next accessor
            }
        }
        return "";
    }

    /** Position relative to the enclosing top-level window (stable across screens). */
    private static int[] originInWindow(Component c) {
        int x = 0;
        int y = 0;
        for (Component p = c; p != null && !(p instanceof Window); p = p.getParent()) {
            x += p.getX();
            y += p.getY();
        }
        return new int[] {x, y};
    }

    private static String sanitize(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }
}
