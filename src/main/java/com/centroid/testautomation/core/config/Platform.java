package com.centroid.testautomation.core.config;

import com.centroid.testautomation.core.forms.JnlpLauncher;

import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Decides which input features suit the operating system the tests run on.
 *
 * <p>Detection reuses {@link JnlpLauncher#currentOs()} and can be forced with {@code forms.os}
 * ({@code auto}, {@code mac}, {@code windows}, {@code linux}). The main difference today: on macOS the Option key
 * is Alt, and Option+letter produces a composed character, so Forms' Alt+letter button mnemonics (Alt+O for Open,
 * OK, ...) do not work. Enter, Tab, the arrow keys and F-keys work everywhere. Whether Alt mnemonics are used can
 * be forced with {@code forms.keys.alt.mnemonics} ({@code auto}, {@code true}, {@code false}).
 */
public final class Platform {

    /** Navigator entry open methods, in the order they are tried. */
    public static final String DOUBLE_CLICK = "double-click";
    public static final String CLICK_OPEN = "click-open";

    private static final Logger LOG = LoggerFactory.getLogger(Platform.class);
    private static boolean logged;

    private Platform() {
    }

    /** The OS the tests run on (or the one forced with {@code forms.os}). */
    public static JnlpLauncher.Os os() {
        JnlpLauncher.Os os = resolveOs(ConfigManager.getInstance().get("forms.os", "auto"), JnlpLauncher.currentOs());
        logOnce(os);
        return os;
    }

    /** True when Forms' Alt+letter mnemonics can be relied on (not on macOS). */
    public static boolean altMnemonics() {
        return resolveAltMnemonics(ConfigManager.getInstance().get("forms.keys.alt.mnemonics", "auto"), os());
    }

    /**
     * True when Forms function keys (F11, Ctrl+F11 ...) can be relied on. On macOS they are taken by the system
     * (brightness, media, Mission Control) unless the keyboard sends them as standard function keys, and Forms in an
     * applet has no other key for them, so {@code auto} is off on macOS and recorded menu clicks are replayed instead.
     */
    public static boolean functionKeys() {
        return resolveAltMnemonics(ConfigManager.getInstance().get("forms.keys.function", "auto"), os());
    }

    /**
     * Order in which Navigator entries are opened, for the configured {@code forms.navigator.open.method}
     * ({@code auto}, {@code double-click}, {@code click-open}). {@code auto} is keyboard-first where mnemonics work
     * (click, then Open via Alt+O, falling back to double-click) and double-click on macOS.
     */
    public static List<String> navigatorOpenOrder() {
        return resolveNavigatorOpenOrder(
                ConfigManager.getInstance().get("forms.navigator.open.method", "auto"), altMnemonics());
    }

    static JnlpLauncher.Os resolveOs(String setting, JnlpLauncher.Os detected) {
        return switch (setting.trim().toLowerCase(Locale.ROOT)) {
            case "mac", "macos" -> JnlpLauncher.Os.MAC;
            case "windows", "win" -> JnlpLauncher.Os.WINDOWS;
            case "linux" -> JnlpLauncher.Os.LINUX;
            default -> detected;
        };
    }

    static boolean resolveAltMnemonics(String setting, JnlpLauncher.Os os) {
        return switch (setting.trim().toLowerCase(Locale.ROOT)) {
            case "true", "yes", "on" -> true;
            case "false", "no", "off" -> false;
            default -> os != JnlpLauncher.Os.MAC;
        };
    }

    static List<String> resolveNavigatorOpenOrder(String setting, boolean altMnemonics) {
        return switch (setting.trim().toLowerCase(Locale.ROOT)) {
            case DOUBLE_CLICK -> List.of(DOUBLE_CLICK);
            case CLICK_OPEN -> List.of(CLICK_OPEN);
            default -> altMnemonics ? List.of(CLICK_OPEN, DOUBLE_CLICK) : List.of(DOUBLE_CLICK);
        };
    }

    private static synchronized void logOnce(JnlpLauncher.Os os) {
        if (!logged) {
            logged = true;
            ConfigManager cfg = ConfigManager.getInstance();
            LOG.info("Platform: {} (alt mnemonics: {}, navigator open order: {})", os.name().toLowerCase(Locale.ROOT),
                    resolveAltMnemonics(cfg.get("forms.keys.alt.mnemonics", "auto"), os),
                    resolveNavigatorOpenOrder(cfg.get("forms.navigator.open.method", "auto"),
                            resolveAltMnemonics(cfg.get("forms.keys.alt.mnemonics", "auto"), os)));
        }
    }
}
