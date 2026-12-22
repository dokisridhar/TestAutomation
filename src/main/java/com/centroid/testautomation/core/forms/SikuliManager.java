package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.core.report.SecretMasker;
import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.ScenarioContext;

import java.awt.AWTException;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;

import org.sikuli.basics.Settings;
import org.sikuli.script.FindFailed;
import org.sikuli.script.Key;
import org.sikuli.script.KeyModifier;
import org.sikuli.script.Match;
import org.sikuli.script.Pattern;
import org.sikuli.script.Region;
import org.sikuli.script.Screen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Singleton wrapper around the SikuliX {@link Screen}.
 *
 * <p>The screen is created lazily on first use, so headless runs (CI, {@code @selftest}) never load
 * SikuliX native libraries. Every interaction records a pre-action audit screenshot.
 */
public final class SikuliManager {

    private static final Logger LOG = LoggerFactory.getLogger(SikuliManager.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    public static final String APPLE_SILICON_HINT = "SikuliX 2.0.5 ships Intel-only OpenCV libraries, so image "
            + "matching fails on an arm64 macOS JVM. Run with an x86_64 JDK 17 (Rosetta), e.g. "
            + "JAVA_HOME=$(/usr/libexec/java_home -v 17 -a x86_64), or run Forms tests on Windows.";

    private static volatile SikuliManager instance;
    private static volatile boolean tess4jUnavailable;

    private volatile Screen screen;

    private SikuliManager() {
    }

    public static SikuliManager getInstance() {
        SikuliManager local = instance;
        if (local == null) {
            synchronized (SikuliManager.class) {
                local = instance;
                if (local == null) {
                    local = new SikuliManager();
                    instance = local;
                }
            }
        }
        return local;
    }

    /** True once the SikuliX screen has been created (i.e. desktop automation has been used). */
    public static boolean isInitialized() {
        SikuliManager local = instance;
        return local != null && local.screen != null;
    }

    /** True on macOS with an arm64 JVM, where SikuliX 2.0.5 cannot load its OpenCV libraries. */
    public static boolean isUnsupportedAppleSilicon() {
        return isUnsupportedAppleSilicon(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
    }

    static boolean isUnsupportedAppleSilicon(String osName, String osArch) {
        String os = osName.toLowerCase(Locale.ROOT);
        String arch = osArch.toLowerCase(Locale.ROOT);
        return os.contains("mac") && (arch.equals("aarch64") || arch.equals("arm64"));
    }

    public synchronized Screen screen() {
        if (screen == null) {
            if (isUnsupportedAppleSilicon()) {
                // Fail fast: loading the Intel-only OpenCV library makes SikuliX terminate and open its wiki page.
                throw new IllegalStateException(APPLE_SILICON_HINT);
            }
            if (GraphicsEnvironment.isHeadless()) {
                throw new IllegalStateException("Oracle Forms automation needs an interactive desktop session; "
                        + "the JVM is headless (no display). Run Forms scenarios on a logged-in desktop.");
            }
            ConfigManager config = ConfigManager.getInstance();
            Settings.MinSimilarity = config.getDouble("forms.default.similarity", 0.85);
            Settings.ActionLogs = false;
            Settings.InfoLogs = false;
            Settings.DebugLogs = false;
            Settings.MoveMouseDelay = 0.1f;
            screen = new Screen();
            LOG.info("SikuliX screen initialised: {}x{} (display scale {}%)",
                    screen.w, screen.h, Math.round(ImageManifest.currentDisplayScalePercent()));
        }
        return screen;
    }

    /** Waits for {@code pattern} anywhere on the primary screen and returns the matched region. */
    public Match waitAndGetRegion(Pattern pattern, int timeoutSec) {
        return waitAndGetRegion(screen(), pattern, timeoutSec);
    }

    /** Waits for {@code pattern} inside {@code searchArea} (bounded search) and returns the matched region. */
    public Match waitAndGetRegion(Region searchArea, Pattern pattern, int timeoutSec) {
        try {
            Match match = locate(searchArea, pattern, timeoutSec);
            if (match == null) {
                throw new FindFailed(pattern.getFilename());
            }
            LOG.debug("Matched {} score={} at {},{} {}x{}", pattern.getFilename(),
                    String.format(Locale.ROOT, "%.3f", match.getScore()), match.x, match.y, match.w, match.h);
            return match;
        } catch (FindFailed e) {
            throw new FormsElementNotFoundException("Visual anchor '" + pattern.getFilename() + "' not found within "
                    + timeoutSec + "s inside region " + describe(searchArea) + " (similarity "
                    + pattern.getSimilar() + "). Re-capture it per .agent/skills/forms-pattern-matcher/SKILL.md.", e);
        }
    }

    /** Non-throwing bounded lookup. */
    public Optional<Match> find(Region searchArea, Pattern pattern, double timeoutSec) {
        return Optional.ofNullable(locate(searchArea, pattern, timeoutSec));
    }

    private static final java.util.Map<String, Double> LEARNED_SCALE = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Finds {@code pattern} in {@code area}. If the anchor is not found at its captured size, retries with
     * resized copies ({@code forms.anchor.scales}) so a different font size, Java runtime or display scale
     * still matches. The factor that worked is remembered per anchor and tried first afterwards.
     */
    private Match locate(Region area, Pattern pattern, double timeoutSec) {
        com.centroid.testautomation.core.RunStopSignal.check();
        ConfigManager config = ConfigManager.getInstance();
        if (!config.getBoolean("forms.anchor.scale.fallback", true)) {
            return existsStoppable(area, pattern, timeoutSec);
        }
        String file = pattern.getFilename();
        Double learned = LEARNED_SCALE.get(file);
        if (learned != null) {
            Match m = findScaled(area, pattern, learned, config);
            if (m != null) {
                return m;
            }
        }
        Match match = existsStoppable(area, pattern, timeoutSec);
        if (match != null) {
            return match;
        }
        for (double factor : AnchorScaler.parseFactors(
                config.get("forms.anchor.scales", "0.8,0.9,1.1,1.2,1.25,1.5,0.5,2.0"))) {
            com.centroid.testautomation.core.RunStopSignal.check();
            if (learned != null && factor == learned) {
                continue;
            }
            Match m = findScaled(area, pattern, factor, config);
            if (m != null) {
                LEARNED_SCALE.put(file, factor);
                LOG.info("Anchor '{}' matched at scale x{} (score {}). Capture an anchor for this environment "
                        + "(profile '{}') to avoid the fallback.", Path.of(file).getFileName(), factor,
                        String.format(Locale.ROOT, "%.3f", m.getScore()), AnchorProfile.current());
                return m;
            }
        }
        return null;
    }

    /** {@code area.exists} in slices of at most half a second, so the Stop button is heard during a long wait. */
    private static Match existsStoppable(Region area, Pattern pattern, double timeoutSec) {
        double left = timeoutSec;
        while (true) {
            com.centroid.testautomation.core.RunStopSignal.check();
            double slice = Math.min(left, 0.5);
            Match m = area.exists(pattern, slice);
            if (m != null || (left -= slice) <= 0) {
                return m;
            }
        }
    }

    private Match findScaled(Region area, Pattern pattern, double factor, ConfigManager config) {
        double minimum = config.getDouble("forms.anchor.scale.min.similarity", 0.88);
        Path resized = AnchorScaler.scaled(Path.of(pattern.getFilename()), factor);
        Pattern scaled = new Pattern(resized.toString()).similar(Math.max(pattern.getSimilar(), minimum));
        return area.exists(scaled, 0);
    }

    public void click(Region target, String actionName) {
        com.centroid.testautomation.core.RunStopSignal.check();
        if (ItemGuard.skipping()) {
            LOG.info("Skipped (rest of item skipped): click");
            return;
        }
        AuditScreenshotManager.beforeFormsAction("click " + actionName, boundsOf(target));
        LOG.info("Forms click: {}", actionName);
        target.click();
    }

    /** Moves the pointer to {@code target} and turns the wheel; left and right hold Shift (Forms scrolls sideways). */
    public void scroll(Region target, String direction, int notches, String actionName) {
        com.centroid.testautomation.core.RunStopSignal.check();
        if (ItemGuard.skipping()) {
            LOG.info("Skipped (rest of item skipped): scroll");
            return;
        }
        AuditScreenshotManager.beforeFormsAction("scroll " + actionName, boundsOf(target));
        LOG.info("Forms scroll: {} {} at {}", direction, notches, actionName);
        boolean sideways = "left".equals(direction) || "right".equals(direction);
        boolean forward = "down".equals(direction) || "right".equals(direction);
        target.hover();
        if (sideways) {
            target.keyDown(org.sikuli.script.Key.SHIFT);
        }
        try {
            target.wheel(forward ? org.sikuli.script.Button.WHEEL_DOWN : org.sikuli.script.Button.WHEEL_UP, notches);
        } finally {
            if (sideways) {
                target.keyUp(org.sikuli.script.Key.SHIFT);
            }
        }
    }

    /** A right-click, a double-click or a drag from {@code from} to {@code to} (scrollbar thumbs, splitters). */
    public void pointer(String gesture, Region from, Region to, String actionName) {
        com.centroid.testautomation.core.RunStopSignal.check();
        if (ItemGuard.skipping()) {
            LOG.info("Skipped (rest of item skipped): {}", gesture);
            return;
        }
        AuditScreenshotManager.beforeFormsAction(gesture + " " + actionName, boundsOf(from));
        LOG.info("Forms {}: {}", gesture, actionName);
        switch (gesture) {
            case "double" -> from.doubleClick();
            case "right" -> from.rightClick();
            default -> {
                try {
                    from.dragDrop(from, to);
                } catch (org.sikuli.script.FindFailed e) {
                    throw new IllegalStateException("Drag " + actionName + " failed: " + e.getMessage(), e);
                }
            }
        }
    }

    /** Double-clicks the centre of {@code target} (e.g. a Navigator entry, which opens the function). */
    public void doubleClick(Region target, String actionName) {
        com.centroid.testautomation.core.RunStopSignal.check();
        if (ItemGuard.skipping()) {
            LOG.info("Skipped (rest of item skipped): double-click");
            return;
        }
        AuditScreenshotManager.beforeFormsAction("double-click " + actionName, boundsOf(target));
        LOG.info("Forms double-click: {}", actionName);
        target.doubleClick();
    }

    /** Focuses {@code region} (click on its centre) and types {@code text} with a small inter-key delay. */
    public void typeSafe(Region region, String text) {
        com.centroid.testautomation.core.RunStopSignal.check();
        if (ItemGuard.skipping()) {
            LOG.info("Skipped (rest of item skipped): type");
            return;
        }
        AuditScreenshotManager.beforeFormsAction("type into field", boundsOf(region));
        LOG.info("Forms type: '{}'", SecretMasker.mask(text));
        region.click();
        typeCharacters(region, text);
    }

    /** Types into the currently focused Forms field without clicking (keyboard-driven navigation). */
    public void typeIntoFocused(String text) {
        com.centroid.testautomation.core.RunStopSignal.check();
        if (ItemGuard.skipping()) {
            LOG.info("Skipped (rest of item skipped): type");
            return;
        }
        if (!AuditScreenshotManager.suppressed()) {
            ItemGuard.noteTyped(text);
        }
        AuditScreenshotManager.beforeFormsAction("type into focused field");
        LOG.info("Forms type (focused): '{}'", SecretMasker.mask(text));
        typeCharacters(screen(), text);
    }

    /** Types a secret. No audit screenshot is taken and the value is never logged. */
    public void typeSecret(Region region, String secret) {
        com.centroid.testautomation.core.RunStopSignal.check();
        if (ItemGuard.skipping()) {
            LOG.info("Skipped (rest of item skipped): type");
            return;
        }
        SecretMasker.register(secret);
        try (AuditScreenshotManager.Suppression ignored = AuditScreenshotManager.suppress()) {
            LOG.info("Forms type: <secret>");
            region.click();
            typeCharacters(region, secret);
        }
    }

    /**
     * Sends a Forms keyboard shortcut to the focused window.
     *
     * @param region   region the shortcut is intended for (used for audit context; focus is not changed)
     * @param key      key name ({@code F4}, {@code TAB}, {@code ENTER}, {@code s}) or a SikuliX {@link Key} constant
     * @param modifier {@code null}/empty, or {@code CTRL}, {@code SHIFT}, {@code ALT}, {@code CMD}, combined with '+'
     */
    public void sendShortcut(Region region, String key, String modifier) {
        com.centroid.testautomation.core.RunStopSignal.check();
        if (ItemGuard.skipping()) {
            LOG.info("Skipped (rest of item skipped): key");
            return;
        }
        String label = (modifier == null || modifier.isBlank() ? "" : modifier.toUpperCase(Locale.ROOT) + "+") + keyLabel(key);
        AuditScreenshotManager.beforeFormsAction("shortcut " + label);
        LOG.info("Forms shortcut: {}", label);
        if (("ESC".equalsIgnoreCase(key) || "ESCAPE".equalsIgnoreCase(key)) && (modifier == null || modifier.isBlank())
                && FormsPopup.cancelFront()) {
            LOG.info("Forms shortcut {} replaced by a click on the Cancel button of the pop-up in front", label);
            return;
        }
        if (FormsAgentClient.getInstance().sendKey(key, modifier)) {
            LOG.info("Forms shortcut {} sent by the agent (no OS keyboard)", label);
            return;
        }
        Region target = region == null ? screen() : region;
        target.type(resolveKey(key), resolveModifiers(modifier));
    }

    /** Full primary-screen capture. Uses SikuliX once initialised, otherwise plain AWT (no SikuliX native init). */
    public BufferedImage captureScreen() {
        if (screen != null) {
            return screen.capture().getImage();
        }
        if (GraphicsEnvironment.isHeadless()) {
            throw new IllegalStateException("Cannot capture the desktop: the JVM is headless (no display)");
        }
        try {
            Rectangle bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice()
                    .getDefaultConfiguration().getBounds();
            return new Robot().createScreenCapture(bounds);
        } catch (AWTException e) {
            throw new IllegalStateException("Desktop capture not permitted: " + e.getMessage(), e);
        }
    }

    /** Saves a full-desktop screenshot to {@code target/failure-screenshots/} and returns its path. */
    public Path captureFailureScreenshot(String scenarioName) {
        Path dir = ConfigManager.getInstance().getPath("failure.screenshot.dir", "target/failure-screenshots");
        Path file = dir.resolve(ScenarioContext.sanitize(scenarioName) + "_" + LocalDateTime.now().format(TS) + ".png");
        try {
            Files.createDirectories(dir);
            ImageIO.write(captureScreen(), "png", file.toFile());
            LOG.info("Desktop failure screenshot: {}", file);
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write failure screenshot " + file, e);
        }
    }

    /** Best-effort OCR ({@code tesseract} CLI when available, with SikuliX Tess4J fallback). Returns empty text if unavailable. */
    public String readText(Region region) {
        String cliText = readTextViaTesseractCli(region);
        if (!cliText.isBlank()) {
            return cliText;
        }
        if (!tess4jUnavailable) {
            try {
                String text = region.text();
                if (text != null && !text.isBlank()) {
                    return text.trim();
                }
            } catch (RuntimeException | LinkageError e) {
                tess4jUnavailable = true;
                LOG.debug("Bundled Tess4J OCR unavailable ({})", e.getMessage());
            }
        }
        return "";
    }

    /**
     * Finds {@code label} on screen by OCR inside {@code area} (Tesseract CLI, word boxes). Returns the screen regions
     * of every match, or an empty list when OCR is unavailable or the text is not there. Read-only: nothing is clicked.
     */
    public List<Region> findTextRegions(Region area, String label) {
        Path temp = null;
        try {
            BufferedImage img = screen().capture(area).getImage();
            temp = Files.createTempFile("ebs-ocr-", ".png");
            ImageIO.write(img, "png", temp.toFile());
            Process process = new ProcessBuilder("tesseract", temp.toAbsolutePath().toString(), "stdout", "--psm", "11", "tsv")
                    .redirectErrorStream(false).start();
            byte[] out = process.getInputStream().readAllBytes();
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return List.of();
            }
            double scale = img.getWidth() / (double) Math.max(1, area.w);
            List<Region> found = new java.util.ArrayList<>();
            for (int[] b : OcrWords.find(new String(out, StandardCharsets.UTF_8), label)) {
                found.add(new Region(area.x + (int) (b[0] / scale), area.y + (int) (b[1] / scale),
                        Math.max(1, (int) (b[2] / scale)), Math.max(1, (int) (b[3] / scale))));
            }
            return found;
        } catch (IOException | RuntimeException e) {
            LOG.debug("OCR text search unavailable: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // ignore cleanup failure
                }
            }
        }
        return List.of();
    }

    private String readTextViaTesseractCli(Region region) {
        Path temp = null;
        try {
            BufferedImage img = screen().capture(region).getImage();
            temp = Files.createTempFile("ebs-ocr-", ".png");
            ImageIO.write(img, "png", temp.toFile());
            Process process = new ProcessBuilder("tesseract", temp.toAbsolutePath().toString(), "stdout", "--psm", "6")
                    .redirectErrorStream(false)
                    .start();
            byte[] out = process.getInputStream().readAllBytes();
            boolean finished = process.waitFor(10, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return "";
            }
            if (process.exitValue() == 0) {
                return new String(out, StandardCharsets.UTF_8).trim();
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("Tesseract CLI OCR unavailable: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // ignore cleanup failure
                }
            }
        }
        return "";
    }

    public Duration pollInterval() {
        return Duration.ofSeconds(Math.max(1, ConfigManager.getInstance().getInt("forms.poll.seconds", 1)));
    }

    /** Maps names such as {@code F4}, {@code TAB}, {@code ENTER}, {@code ESC} to SikuliX key constants. */
    public static String resolveKey(String key) {
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("Key must not be empty");
        }
        if (key.length() == 1) {
            return key;
        }
        String name = key.toUpperCase(Locale.ROOT);
        if (name.equals("ESCAPE")) {
            name = "ESC";
        } else if (name.equals("RETURN")) {
            name = "ENTER";
        }
        try {
            Field field = Key.class.getField(name);
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
                return (String) field.get(null);
            }
        } catch (NoSuchFieldException | IllegalAccessException e) {
            LOG.debug("'{}' is not a SikuliX Key constant; typing literally", key);
        }
        return key;
    }

    public static int resolveModifiers(String modifier) {
        if (modifier == null || modifier.isBlank()) {
            return 0;
        }
        int mods = 0;
        for (String part : modifier.toUpperCase(Locale.ROOT).split("\\+")) {
            switch (part.trim()) {
                case "CTRL", "CONTROL" -> mods |= KeyModifier.CTRL;
                case "SHIFT" -> mods |= KeyModifier.SHIFT;
                case "ALT", "OPTION" -> mods |= KeyModifier.ALT;
                case "CMD", "META", "COMMAND" -> mods |= KeyModifier.CMD;
                case "WIN" -> mods |= KeyModifier.WIN;
                case "" -> { }
                default -> throw new IllegalArgumentException("Unknown modifier '" + part + "' in '" + modifier + "'");
            }
        }
        return mods;
    }

    private void typeCharacters(Region region, String text) {
        Duration delay = Duration.ofMillis(ConfigManager.getInstance().getInt("forms.type.delay.millis", 40));
        for (int i = 0; i < text.length(); i++) {
            region.type(String.valueOf(text.charAt(i)));
            Waits.pause(delay);
        }
    }

    private static String keyLabel(String key) {
        return key != null && key.length() == 1 && Character.isISOControl(key.charAt(0)) ? "special" : String.valueOf(key);
    }

    private static java.awt.Rectangle boundsOf(Region r) {
        return r == null ? null : new java.awt.Rectangle(r.x, r.y, r.w, r.h);
    }

    static String describe(Region r) {
        return r == null ? "<none>" : "[" + r.x + "," + r.y + " " + r.w + "x" + r.h + "]";
    }
}
