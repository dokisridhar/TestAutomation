package com.centroid.testautomation.core.web;

import com.centroid.testautomation.core.config.ConfigManager;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The Chrome (or Edge) that the GUI opens for reuse: a normal window with a debugging port on this machine only, which
 * runs and recordings attach to. It has its own profile under {@code .ta-profile}, so the everyday browser and its
 * logins are not touched. Any program on this machine can control that window while it is open.
 */
public final class ReuseChrome {

    private static final String DEFAULT_PORT = "9222";

    private ReuseChrome() {
    }

    /** {@code reuse.oaf.debugger.address} when set, else {@code localhost:9222}. */
    public static String address() {
        String set = ConfigManager.getInstance().get("reuse.oaf.debugger.address", "").trim();
        return set.isEmpty() ? "localhost:" + DEFAULT_PORT : set;
    }

    /** The {@code -D} option that makes a child process attach, when something is listening on the address. */
    public static Optional<String> attachOption() {
        String address = address();
        return isOpen(address) ? Optional.of("-Dreuse.oaf.debugger.address=" + address) : Optional.empty();
    }

    public static boolean isOpen(String address) {
        int colon = address.lastIndexOf(':');
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address.substring(0, colon), Integer.parseInt(address.substring(colon + 1))), 1000);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Starts the browser on {@code url} unless one is already listening.
     *
     * @return the started process, or empty when one was already open
     */
    public static Optional<Process> open(Path projectDir, String url, String... extraArgs) throws IOException {
        String address = address();
        if (!address.startsWith("localhost:") && !address.startsWith("127.0.0.1:")) {
            throw new IllegalArgumentException("reuse.oaf.debugger.address points to another machine (" + address + ")");
        }
        if (isOpen(address)) {
            return Optional.empty();
        }
        Path profile = projectDir.resolve(".ta-profile").resolve("reuse-chrome").toAbsolutePath();
        Path preferences = profile.resolve("Default").resolve("Preferences");
        if (!Files.exists(preferences)) { // first time only: the profile then keeps its login
            Files.createDirectories(preferences.getParent());
            Files.writeString(preferences, DriverManager.preferencesJson(DriverManager.downloadDirectory()));
        }
        List<String> command = new ArrayList<>(List.of(executable(),
                "--remote-debugging-port=" + address.substring(address.lastIndexOf(':') + 1),
                "--user-data-dir=" + profile, "--no-first-run", "--no-default-browser-check"));
        command.addAll(List.of(extraArgs));
        command.add(url);
        return Optional.of(new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start());
    }

    private static String executable() {
        boolean edge = "edge".equalsIgnoreCase(ConfigManager.getInstance().get("browser", "chrome"));
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        List<String> candidates = new ArrayList<>();
        if (os.contains("mac")) {
            candidates.add(edge ? "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"
                    : "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome");
        } else if (os.contains("win")) {
            String tail = edge ? "\\Microsoft\\Edge\\Application\\msedge.exe" : "\\Google\\Chrome\\Application\\chrome.exe";
            for (String root : new String[] {"ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"}) {
                if (System.getenv(root) != null) {
                    candidates.add(System.getenv(root) + tail);
                }
            }
        } else {
            candidates.add(edge ? "/usr/bin/microsoft-edge" : "/usr/bin/google-chrome");
        }
        return candidates.stream().filter(c -> new File(c).canExecute()).findFirst().orElseThrow(() ->
                new IllegalStateException((edge ? "Microsoft Edge" : "Google Chrome") + " was not found: " + candidates));
    }
}
