package com.centroid.testautomation.ui;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starts the local GUI and opens it in the default browser. Run with {@code scripts/test-ui.sh} (or {@code .cmd}).
 * Usage: {@code UiMain [port]} (default: any free port). The address contains a one-time session token.
 */
public final class UiMain {

    private static final Logger LOG = LoggerFactory.getLogger(UiMain.class);

    private static final Instant STARTED = Instant.now();

    private UiMain() {
    }

    private static String uptime() {
        return Duration.between(STARTED, Instant.now()).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
    }

    private static boolean parentAlive() {
        return ProcessHandle.current().parent().map(ProcessHandle::isAlive).orElse(false);
    }

    /**
     * Logs which signal ends the GUI (INT = Ctrl+C, TERM = kill, HUP = terminal closed), then exits as before. Uses
     * reflection because {@code sun.misc.Signal} is a JDK-internal API; if it is missing the generic shutdown line
     * is still logged.
     */
    private static void logSignals() {
        try {
            Class<?> signal = Class.forName("sun.misc.Signal");
            Class<?> handler = Class.forName("sun.misc.SignalHandler");
            for (String name : new String[] {"INT", "TERM", "HUP"}) {
                Object sig = signal.getConstructor(String.class).newInstance(name);
                Object h = Proxy.newProxyInstance(UiMain.class.getClassLoader(), new Class<?>[] {handler},
                        (proxy, method, a) -> {
                            if ("handle".equals(method.getName())) {
                                int number = (int) signal.getMethod("getNumber").invoke(a[0]);
                                LOG.info("Received signal SIG{} ({}) at {}; stopping.", name, number, Instant.now());
                                System.exit(128 + number);
                            }
                            return null;
                        });
                signal.getMethod("handle", signal, handler).invoke(null, sig, h);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.debug("Signal logging unavailable: {}", e.toString());
        }
    }

    /** Port used by the previous run (0 if none), so a restarted GUI comes back at the same address. */
    private static int lastPort(Path file) {
        try {
            return Integer.parseInt(java.nio.file.Files.readString(file).trim());
        } catch (IOException | NumberFormatException e) {
            return 0;
        }
    }

    public static void main(String[] args) throws IOException {
        Path portFile = Path.of("").toAbsolutePath().resolve("target").resolve("ui-session.port");
        int port = args.length > 0 ? Integer.parseInt(args[0]) : lastPort(portFile);
        UiServer server = new UiServer(Path.of("").toAbsolutePath());
        int actual;
        try {
            actual = server.start(port);
        } catch (IOException busy) {
            actual = server.start(0); // remembered port is taken: any free port
        }
        try {
            java.nio.file.Files.createDirectories(portFile.getParent());
            java.nio.file.Files.writeString(portFile, String.valueOf(actual));
        } catch (IOException ignored) {
            // only affects reconnecting an open tab after a restart
        }
        String url = "http://127.0.0.1:" + actual + "/?t=" + server.token();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> LOG.error("Uncaught exception in thread {}", t.getName(), e));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LOG.info("GUI shutting down after {} (JVM exit: Ctrl+C, SIGTERM, terminal closed, or System.exit); "
                    + "parent process alive: {}", uptime(), parentAlive());
            server.stop();
        }, "test-ui-shutdown"));
        logSignals();
        LOG.info("Test Automation GUI is running. Open: {}", url);
        LOG.info("Close this window (or press Ctrl+C) to stop it.");
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            LOG.info("Could not open a browser automatically ({}); open the address above.", e.getMessage());
        }
        try {
            Thread.currentThread().join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
