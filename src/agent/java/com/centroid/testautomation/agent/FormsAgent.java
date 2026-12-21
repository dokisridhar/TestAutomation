package com.centroid.testautomation.agent;

import java.awt.AWTEvent;
import java.awt.Component;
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
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleSelection;

/**
 * Read-only UI probe injected into the Oracle Forms client JVM (Java 8).
 *
 * <p>It serves a snapshot of the visible Forms components (windows, fields, buttons, lists, labels) over a
 * loopback socket so the test framework can read field values and window state without OCR or image matching.
 * It never clicks, types or changes anything in Forms.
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
 * performs - typing still goes through real key events from the framework.
 *
 * <p>The whole agent is one class (instances play the server-thread and the collector role through
 * {@link Runnable}) so the framework can assemble the jar from a single class file.
 */
public final class FormsAgent implements Runnable, AWTEventListener, java.awt.KeyEventDispatcher {

    /** Bumped whenever the protocol changes; reported by INFO. */
    private static final int AGENT_VERSION = 3;
    private static final int REQUEST_TIMEOUT_MS = 15_000;
    private static final int MAX_RECORDED = 5000;
    private static final java.util.List<String> RECORDED = new ArrayList<String>();
    private static FormsAgent recorder;
    private static String lastKeyId = "";
    private static long lastKeyAt;
    private static final int MAX_ROWS = 300;
    private static final Object LOCK = new Object();
    private static volatile String token = "";
    private static ServerSocket server;

    private final ServerSocket serverSocket;
    private final StringBuilder collected;
    private final CountDownLatch done;
    private final String[] focusTarget;

    private FormsAgent(ServerSocket serverSocket, StringBuilder collected, CountDownLatch done, String[] focusTarget) {
        this.serverSocket = serverSocket;
        this.collected = collected;
        this.done = done;
        this.focusTarget = focusTarget;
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
            int bar = args.lastIndexOf('|');
            Path portFile = Paths.get(args.substring(0, bar));
            token = args.substring(bar + 1);
            synchronized (LOCK) {
                if (server == null || server.isClosed()) {
                    server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
                    Thread t = new Thread(new FormsAgent(server, null, null, null), "ebs-forms-agent");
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

    /** Server thread when {@code serverSocket} is set, otherwise a snapshot collector run on a Forms event queue. */
    @Override
    public void run() {
        if (serverSocket != null) {
            serve(serverSocket);
        } else if (focusTarget != null && focusTarget.length == 1 && "@BOUNDS".equals(focusTarget[0])) {
            boundsOfMainWindow();
        } else if (focusTarget != null && focusTarget.length == 1 && focusTarget[0].startsWith("@KEYS")) {
            keyDispatcher("@KEYS+".equals(focusTarget[0]));
        } else if (focusTarget != null) {
            focus();
        } else {
            collect();
        }
    }

    private static void serve(ServerSocket socket) {
        while (!socket.isClosed()) {
            try (Socket client = socket.accept()) {
                client.setSoTimeout(REQUEST_TIMEOUT_MS);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                BufferedWriter out = new BufferedWriter(
                        new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8));
                out.write(handle(in.readLine()));
                out.flush();
            } catch (IOException | RuntimeException ignored) {
                // Keep serving.
            }
        }
    }

    private static String handle(String request) {
        if (request == null) {
            return "ERROR empty\nEND\n";
        }
        String[] parts = request.split(" ", 2);
        if (parts.length < 2 || !token.equals(parts[0])) {
            return "ERROR unauthorized\nEND\n";
        }
        String command = parts[1].trim();
        if ("PING".equals(command)) {
            return "PONG\nEND\n";
        }
        if ("SNAPSHOT".equals(command)) {
            return snapshot() + "END\n";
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
        if (command.startsWith("FOCUS ")) {
            String[] target = command.substring(6).split("\t", -1);
            if (target.length < 3) {
                return "ERROR bad focus request\nEND\n";
            }
            return onEventQueues(new String[] {target[0], target[1], target[2]}) + "END\n";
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
                + "\tmain=" + sanitize(space > 0 ? main.substring(0, space) : main) + "\n";
    }

    private static String startRecording() {
        synchronized (RECORDED) {
            RECORDED.clear();
            if (recorder == null) {
                recorder = new FormsAgent(null, null, null, null);
                Toolkit.getDefaultToolkit().addAWTEventListener(recorder,
                        AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_MOTION_EVENT_MASK | AWTEvent.KEY_EVENT_MASK);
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
        try {
            Class<?> appContext = Class.forName("sun.awt.AppContext");
            Set<?> contexts = (Set<?>) appContext.getMethod("getAppContexts").invoke(null);
            Object key = appContext.getField("EVENT_QUEUE_KEY").get(null);
            Method get = appContext.getMethod("get", Object.class);
            for (Object ctx : new ArrayList<Object>(contexts)) {
                Object queue = get.invoke(ctx, key);
                if (queue instanceof EventQueue) {
                    StringBuilder local = new StringBuilder();
                    CountDownLatch latch = new CountDownLatch(1);
                    ((EventQueue) queue).postEvent(new InvocationEvent(new Object(),
                            new FormsAgent(null, local, latch, new String[] {"@BOUNDS"})));
                    if (latch.await(REQUEST_TIMEOUT_MS / 2, TimeUnit.MILLISECONDS) && local.indexOf("BOUNDS") >= 0) {
                        return local.toString();
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "ERROR " + sanitize(String.valueOf(e)) + "\n";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "NOTFOUND\n";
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

    /** Posts a key-dispatcher install ({@code @KEYS+}) or removal ({@code @KEYS-}) to every AWT context's event thread. */
    private static void onAllQueues(String marker) {
        try {
            Class<?> appContext = Class.forName("sun.awt.AppContext");
            Set<?> contexts = (Set<?>) appContext.getMethod("getAppContexts").invoke(null);
            Object key = appContext.getField("EVENT_QUEUE_KEY").get(null);
            Method get = appContext.getMethod("get", Object.class);
            for (Object ctx : new ArrayList<Object>(contexts)) {
                Object queue = get.invoke(ctx, key);
                if (queue instanceof EventQueue) {
                    CountDownLatch latch = new CountDownLatch(1);
                    ((EventQueue) queue).postEvent(new InvocationEvent(new Object(),
                            new FormsAgent(null, new StringBuilder(), latch, new String[] {marker})));
                    latch.await(REQUEST_TIMEOUT_MS / 5, TimeUnit.MILLISECONDS);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // best effort: the AWT listener still records
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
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

    /** Runs a focus request on every AWT context's event queue until one of them finds the component. */
    private static String onEventQueues(String[] target) {
        try {
            Class<?> appContext = Class.forName("sun.awt.AppContext");
            Set<?> contexts = (Set<?>) appContext.getMethod("getAppContexts").invoke(null);
            Object key = appContext.getField("EVENT_QUEUE_KEY").get(null);
            Method get = appContext.getMethod("get", Object.class);
            for (Object ctx : new ArrayList<Object>(contexts)) {
                Object queue = get.invoke(ctx, key);
                if (queue instanceof EventQueue) {
                    StringBuilder local = new StringBuilder();
                    CountDownLatch latch = new CountDownLatch(1);
                    ((EventQueue) queue).postEvent(new InvocationEvent(new Object(),
                            new FormsAgent(null, local, latch, target)));
                    if (latch.await(REQUEST_TIMEOUT_MS / 2, TimeUnit.MILLISECONDS) && local.indexOf("OK") >= 0) {
                        return "OK\n";
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "ERROR " + sanitize(String.valueOf(e)) + "\n";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "NOTFOUND\n";
    }

    /** Runs on a Forms event thread: focuses the n-th component with the given window and label. */
    private void focus() {
        try {
            int wanted = Integer.parseInt(focusTarget[2].trim());
            int[] seen = {0};
            for (Window window : Window.getWindows()) {
                if (window.isShowing()) {
                    Component hit = findTarget(window, "", focusTarget[0], focusTarget[1], wanted, seen);
                    if (hit != null) {
                        hit.requestFocusInWindow();
                        collected.append("OK\n");
                        return;
                    }
                }
            }
            collected.append("NOTFOUND\n");
        } catch (RuntimeException e) {
            collected.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } finally {
            done.countDown();
        }
    }

    private static Component findTarget(Component c, String window, String wantWindow, String wantLabel,
                                        int wantIndex, int[] seen) {
        if (!c.isShowing()) {
            return null;
        }
        String label = accessibleName(c);
        String kind = kindOf(c.getClass().getName());
        String currentWindow = "WINDOW".equals(kind) ? label : window;
        if (kind != null && !"WINDOW".equals(kind) && !"LABEL".equals(kind)
                && currentWindow.trim().equalsIgnoreCase(wantWindow.trim())
                && label.trim().equalsIgnoreCase(wantLabel.trim())) {
            if (seen[0] == wantIndex) {
                return c;
            }
            seen[0]++;
        }
        if (c instanceof Container) {
            for (Component child : ((Container) c).getComponents()) {
                Component hit = findTarget(child, currentWindow, wantWindow, wantLabel, wantIndex, seen);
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

    private static void record(AWTEvent event, String origin) {
        try {
            String type;
            String value = "";
            if (event instanceof MouseEvent) {
                if (event.getID() == MouseEvent.MOUSE_MOVED || event.getID() == MouseEvent.MOUSE_ENTERED
                        || event.getID() == MouseEvent.MOUSE_DRAGGED) {
                    trackMenuHover((MouseEvent) event);
                    return;
                }
                if (event.getID() != MouseEvent.MOUSE_PRESSED) {
                    return;
                }
                type = "CLICK";
            } else if (event instanceof KeyEvent) {
                KeyEvent k = (KeyEvent) event;
                if (k.getID() == KeyEvent.KEY_TYPED) {
                    char ch = k.getKeyChar();
                    if (Character.isISOControl(ch) || k.isControlDown() || k.isAltDown()) {
                        return;
                    }
                    type = "CHAR";
                    value = String.valueOf(ch);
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
            int[] at = {-1, -1};
            if (event instanceof MouseEvent) {
                Window root = rootWindowOf(c);
                if (root != null && root.isShowing()) {
                    java.awt.Point p = root.getLocationOnScreen();
                    at = new int[] {((MouseEvent) event).getXOnScreen() - p.x, ((MouseEvent) event).getYOnScreen() - p.y};
                }
                if (label.isEmpty()) {
                    label = hintOf(c);
                }
                String[] menu = menuUnderPointer((MouseEvent) event);
                if (menu != null) {
                    // a menu item press arrives through the grab proxy with no name: name it, and add the menu
                    // titles that were only hovered (Forms opens a menu or submenu on hover, there is no press)
                    label = menu[0];
                    emitHoveredParents(menu, c);
                }
            }
            if ("CHAR".equals(type) && looksSecret(label)) {
                value = "*";
            }
            String window = windowTitleOf(c);
            long now = System.currentTimeMillis();
            String line = now + "\t" + type + "\t" + sanitize(window) + "\t"
                    + (kindOf(c.getClass().getName()) == null ? "" : kindOf(c.getClass().getName())) + "\t"
                    + sanitize(label) + "\t" + sanitize(value) + "\t" + c.getClass().getName()
                    + "\t" + at[0] + "\t" + at[1] + "\t" + origin;
            synchronized (RECORDED) {
                if ("KEY".equals(type)) {
                    // the listener and the dispatcher can both see one key press: keep the first
                    String id = type + value + window;
                    if (id.equals(lastKeyId) && now - lastKeyAt < 60) {
                        return;
                    }
                    lastKeyId = id;
                    lastKeyAt = now;
                }
                if (RECORDED.size() < MAX_RECORDED) {
                    RECORDED.add(line);
                }
            }
        } catch (RuntimeException ignored) {
            // recording is best effort and must never disturb Forms
        }
    }

    // ---- menu path tracking: Forms opens menus and submenus on hover, so only the last item is ever pressed ----

    /** Hovered menu entries in the order their menus opened: key = the item's parent, value = {label, x, y, emitted}. */
    private static final java.util.LinkedHashMap<Component, Object[]> TRAIL = new java.util.LinkedHashMap<Component, Object[]>();
    private static long lastHoverAt;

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
            synchronized (RECORDED) {
                if (RECORDED.size() < MAX_RECORDED) {
                    RECORDED.add(line);
                }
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

    private static String windowTitleOf(Component c) {
        for (Component p = c; p != null; p = p.getParent()) {
            if (kindOf(p.getClass().getName()) != null && "WINDOW".equals(kindOf(p.getClass().getName()))) {
                return accessibleName(p);
            }
        }
        // menus, drop-downs and pop-ups live in their own top-level window: use the main window's title
        Window root = rootWindowOf(c);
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

    /** Collects the visible components of every AWT context (Forms runs in its own applet context). */
    private static String snapshot() {
        StringBuilder out = new StringBuilder();
        try {
            Class<?> appContext = Class.forName("sun.awt.AppContext");
            Set<?> contexts = (Set<?>) appContext.getMethod("getAppContexts").invoke(null);
            Object key = appContext.getField("EVENT_QUEUE_KEY").get(null);
            Method get = appContext.getMethod("get", Object.class);
            for (Object ctx : new ArrayList<Object>(contexts)) {
                Object queue = get.invoke(ctx, key);
                if (queue instanceof EventQueue) {
                    StringBuilder local = new StringBuilder();
                    CountDownLatch latch = new CountDownLatch(1);
                    ((EventQueue) queue).postEvent(new InvocationEvent(new Object(), new FormsAgent(null, local, latch, null)));
                    if (latch.await(REQUEST_TIMEOUT_MS / 2, TimeUnit.MILLISECONDS)) {
                        out.append(local);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            out.append("ERROR ").append(sanitize(String.valueOf(e))).append('\n');
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out.toString();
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

    private static void walk(Component c, String window, Component focus, StringBuilder out) {
        if (!c.isShowing()) {
            return;
        }
        String label = accessibleName(c);
        String type = c.getClass().getName();
        String kind = kindOf(type);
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

    /** Maps a Forms/EWT component class name to a coarse kind; {@code null} = not interesting. */
    private static String kindOf(String type) {
        if (type.endsWith("ExtendedFrame") || type.endsWith("ExtendedDialog") || type.endsWith("FWindow")) {
            return "WINDOW";
        }
        if (type.contains("TextField") || type.contains("TextArea")
                || type.endsWith("DynamicPrompt") || type.endsWith("DisplayItem")) {
            return "FIELD";
        }
        if (type.contains("PopList") || type.contains("Choice") || type.contains("ComboBox")) {
            return "LIST";
        }
        if (type.contains("Checkbox") || type.contains("CheckBox")) {
            return "CHECK";
        }
        if (type.endsWith("Button")) {
            return "BUTTON";
        }
        if (type.endsWith("Label")) {
            return "LABEL";
        }
        return null;
    }

    private static String accessibleName(Component c) {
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
