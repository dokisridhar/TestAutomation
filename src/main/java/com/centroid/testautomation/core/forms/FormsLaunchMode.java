package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Chooses which Java Web Start runtime opens Forms when the browser hands over a {@code jnlps://} link.
 *
 * <p>A browser cannot be told which launcher to use, so on macOS the OS default handler for
 * {@code jnlps} is the "Forms Launcher Router" app ({@code scripts/forms/forms-launcher-router/}). The router reads
 * the mode file written here and starts either OpenWebStart or Oracle Java 8 {@code javaws}.
 *
 * <p>{@code forms.launcher.mode}: {@code java8} (default) uses Oracle Java 8 Web Start; {@code openwebstart} uses
 * OpenWebStart; {@code auto} tries OpenWebStart first and falls back to Java 8 when the Forms window does not appear.
 */
public final class FormsLaunchMode {

    private static final Logger LOG = LoggerFactory.getLogger(FormsLaunchMode.class);

    public enum Mode {
        OPENWEBSTART, JAVA8;

        String fileValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private static volatile Mode current;

    private FormsLaunchMode() {
    }

    /** The runtime to use for the first launch attempt of a scenario, per {@code forms.launcher.mode}. */
    public static Mode initialMode() {
        return configured().equals("java8") ? Mode.JAVA8 : Mode.OPENWEBSTART;
    }

    /** True when a failed OpenWebStart launch may be retried with Oracle Java 8 Web Start. */
    public static boolean fallbackAvailable() {
        return configured().equals("auto")
                && current != Mode.JAVA8
                && JnlpLauncher.findJava8Launcher().isPresent();
    }

    public static Mode current() {
        return current == null ? initialMode() : current;
    }

    /** Selects the runtime for the next Forms launch (router mode file + {@link JnlpLauncher} preference). */
    public static synchronized void use(Mode mode) {
        current = mode;
        JnlpLauncher.preferJava8(mode == Mode.JAVA8);
        if (mode == Mode.JAVA8 && JnlpLauncher.findJava8Launcher().isEmpty()) {
            throw new IllegalStateException("Forms launcher mode is java8 but Oracle Java 8 'javaws' was not found. Install "
                    + "Oracle Java 8 (macOS: /Library/Internet Plug-Ins/JavaAppletPlugin.plugin), set JAVA8_HOME, or set "
                    + "forms.launcher.mode=openwebstart.");
        }
        if (JnlpLauncher.currentOs() != JnlpLauncher.Os.MAC) {
            LOG.info("Forms launch runtime: {} (no router needed on this OS)", mode);
            return;
        }
        if (mode == Mode.JAVA8 && !routerInstalled()) {
            LOG.warn("Forms Launcher Router app not found - browser jnlps:// links will not use Java 8. "
                    + "Run scripts/forms/forms-launcher-router/install.sh and set it as the jnlps handler.");
        }
        Path file = modeFile();
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, mode.fileValue() + System.lineSeparator());
            LOG.info("Forms launch runtime: {} (mode file {})", mode, file);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write Forms launch mode file " + file, e);
        }
    }

    /** Resets to the configured starting mode; call at the start of each scenario. */
    public static void reset() {
        current = null;
        use(initialMode());
    }

    private static boolean routerInstalled() {
        Path home = Paths.get(System.getProperty("user.home", ""), "Applications", "Forms Launcher Router.app");
        return Files.isDirectory(home) || Files.isDirectory(Paths.get("/Applications/Forms Launcher Router.app"));
    }

    static Path modeFile() {
        String configured = ConfigManager.getInstance().get("forms.handler.mode.file", "");
        if (!configured.isBlank()) {
            return Paths.get(configured.replaceFirst("^~", System.getProperty("user.home", "")));
        }
        return Paths.get(System.getProperty("user.home", ""), "Library", "Application Support", "FormsLauncher", "mode");
    }

    private static String configured() {
        String mode = ConfigManager.getInstance().get("forms.launcher.mode", "java8").trim().toLowerCase(Locale.ROOT);
        return switch (mode) {
            case "auto", "openwebstart", "java8" -> mode;
            default -> throw new IllegalStateException(
                    "forms.launcher.mode must be auto, openwebstart or java8 but was '" + mode + "'");
        };
    }
}
