package com.centroid.testautomation.core.report;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.forms.SikuliManager;
import com.centroid.testautomation.core.mobile.MobileDriverManager;
import com.centroid.testautomation.core.web.DriverManager;
import com.centroid.testautomation.core.ScenarioContext;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Visual audit trail. Captures a screenshot <b>before</b> every click/keyboard action (and optionally
 * after each step, always on failure), stores it under
 * {@code target/audit-screenshots/<run>/<scenario>/NNN_<action>.png} and embeds it in the HTML report.
 *
 * <p>Web actions use the WebDriver viewport; Forms actions use the desktop. Capturing is
 * suppressed while secrets are typed and never throws - an audit failure must not fail a test.
 */
public final class AuditScreenshotManager {

    private static final Logger LOG = LoggerFactory.getLogger(AuditScreenshotManager.class);
    private static final String RUN_ID = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
    private static final Map<String, AtomicInteger> COUNTERS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Integer> SUPPRESS_DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final AtomicBoolean PRUNED = new AtomicBoolean();

    /** Scope that disables audit capture (e.g. while typing a password). */
    public static final class Suppression implements AutoCloseable {
        private Suppression() {
            SUPPRESS_DEPTH.set(SUPPRESS_DEPTH.get() + 1);
        }

        @Override
        public void close() {
            SUPPRESS_DEPTH.set(Math.max(0, SUPPRESS_DEPTH.get() - 1));
        }
    }

    private AuditScreenshotManager() {
    }

    public static Suppression suppress() {
        return new Suppression();
    }

    /** True while a {@link Suppression} scope is open (a secret is being typed). */
    public static boolean suppressed() {
        return SUPPRESS_DEPTH.get() > 0;
    }

    public static String runId() {
        return RUN_ID;
    }

    public static void beforeWebAction(String action) {
        if (enabled("audit.before.click", true)) {
            captureWeb().ifPresent(png -> record("before " + action, png));
        }
    }

    public static void beforeFormsAction(String action) {
        beforeFormsAction(action, null);
    }

    public static void beforeFormsAction(String action, Rectangle bounds) {
        if (enabled("audit.before.click", true)) {
            captureDesktop(bounds).ifPresent(png -> record("before " + action, png));
        }
    }

    public static void beforeMobileAction(String action) {
        beforeMobileAction(action, null);
    }

    public static void beforeMobileAction(String action, Rectangle bounds) {
        if (enabled("audit.before.click", true)) {
            captureMobile(bounds).ifPresent(png -> record("before " + action, png));
        }
    }

    /** Optional end-of-step capture ({@code audit.after.step=true}); prefers Forms, then Mobile, then Web. */
    public static void afterStep(String stepDescription) {
        if (!enabled("audit.after.step", false)) {
            return;
        }
        Optional<byte[]> png;
        if (SikuliManager.isInitialized()) {
            png = captureDesktop();
        } else if (MobileDriverManager.hasActiveDriver()) {
            png = captureMobile();
        } else {
            png = captureWeb();
        }
        png.ifPresent(bytes -> record("after step " + stepDescription, bytes));
    }

    /** Captures browser, mobile, and desktop evidence for a failed scenario. Ignores suppression. */
    public static void onFailure() {
        captureWebUnchecked().ifPresent(png -> record("FAILURE browser", png));
        captureMobileUnchecked().ifPresent(png -> record("FAILURE mobile", png));
        ConfigManager config = ConfigManager.getInstance();
        boolean desktopRelevant = SikuliManager.isInitialized() || !config.getBoolean("browser.headless", false);
        if (desktopRelevant && config.getBoolean("audit.desktop.on.failure", true)) {
            captureDesktopUnchecked().ifPresent(png -> record("FAILURE desktop", png));
        }
    }

    /** Attaches an arbitrary PNG (e.g. a Forms error dialog) to the audit trail and report. */
    public static void attach(String label, byte[] png) {
        record(label, png);
    }

    public static Optional<byte[]> captureWeb() {
        return isSuppressed() ? Optional.empty() : captureWebUnchecked();
    }

    public static Optional<byte[]> captureMobile() {
        return captureMobile(null);
    }

    public static Optional<byte[]> captureMobile(Rectangle bounds) {
        return isSuppressed() ? Optional.empty() : captureMobileUnchecked(bounds);
    }

    public static Optional<byte[]> captureDesktop() {
        return captureDesktop(null);
    }

    public static Optional<byte[]> captureDesktop(Rectangle bounds) {
        return isSuppressed() ? Optional.empty() : captureDesktopUnchecked(bounds);
    }

    private static Optional<byte[]> captureWebUnchecked() {
        return DriverManager.activeDriver().flatMap(driver -> {
            try {
                return Optional.of(((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES));
            } catch (RuntimeException e) {
                LOG.debug("Browser screenshot unavailable: {}", e.getMessage());
                return Optional.empty();
            }
        });
    }

    private static Optional<byte[]> captureMobileUnchecked() {
        return captureMobileUnchecked(null);
    }

    private static Optional<byte[]> captureMobileUnchecked(Rectangle bounds) {
        return MobileDriverManager.activeDriver().flatMap(driver -> {
            try {
                byte[] raw = ((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES);
                if (bounds == null) {
                    return Optional.of(raw);
                }
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(raw));
                if (img == null) {
                    return Optional.of(raw);
                }
                highlight(img, bounds);
                return Optional.of(toPng(img));
            } catch (IOException | RuntimeException e) {
                LOG.debug("Mobile screenshot unavailable: {}", e.getMessage());
                return Optional.empty();
            }
        });
    }

    private static Optional<byte[]> captureDesktopUnchecked() {
        return captureDesktopUnchecked(null);
    }

    private static Optional<byte[]> captureDesktopUnchecked(Rectangle bounds) {
        if (GraphicsEnvironment.isHeadless()) {
            return Optional.empty();
        }
        try {
            BufferedImage image = SikuliManager.getInstance().captureScreen();
            if (bounds != null) {
                highlight(image, bounds);
            }
            return Optional.of(toPng(image));
        } catch (Exception e) {
            LOG.debug("Desktop screenshot unavailable: {}", e.getMessage());
            return Optional.empty();
        }
    }

    static void highlight(BufferedImage image, Rectangle bounds) {
        if (image == null || bounds == null || bounds.width <= 0 || bounds.height <= 0) {
            return;
        }
        Graphics2D g = image.createGraphics();
        try {
            g.setColor(new Color(0xe6, 0x00, 0x00));
            g.setStroke(new BasicStroke(3f));
            int x = Math.max(0, Math.min(bounds.x, image.getWidth() - 2));
            int y = Math.max(0, Math.min(bounds.y, image.getHeight() - 2));
            int w = Math.min(bounds.width, image.getWidth() - x - 1);
            int h = Math.min(bounds.height, image.getHeight() - y - 1);
            if (w > 0 && h > 0) {
                g.drawRect(x, y, w, h);
            }
        } finally {
            g.dispose();
        }
    }

    private static void record(String label, byte[] png) {
        try {
            pruneOldRunsOnce();
            int seq = COUNTERS.computeIfAbsent(ScenarioContext.scenarioId(), k -> new AtomicInteger()).incrementAndGet();
            String fileName = String.format("%03d_%s.png", seq, ScenarioContext.sanitize(label));

            Path dir = scenarioDirectory();
            Files.createDirectories(dir);
            Path file = dir.resolve(fileName);
            Files.write(file, png);

            String reportName = String.format("%03d %s", seq, label);
            byte[] attachment = downscale(png, ConfigManager.getInstance().getInt("audit.max.width", 1280));
            ScenarioContext.sink().ifPresent(sink -> sink.attach(attachment, "image/png", reportName));
            LOG.debug("Audit screenshot {}", file);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not record audit screenshot '{}': {}", label, e.getMessage());
        }
    }

    private static void pruneOldRunsOnce() {
        if (!PRUNED.compareAndSet(false, true)) {
            return;
        }
        int keep = ConfigManager.getInstance().getInt("audit.keep.runs", 10);
        if (keep <= 0) {
            return;
        }
        Path root = ConfigManager.getInstance().getPath("audit.dir", "target/audit-screenshots");
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> dirs = Files.list(root)) {
            var runs = dirs.filter(Files::isDirectory)
                    .filter(p -> !p.getFileName().toString().equals(RUN_ID))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
            int toDelete = runs.size() - Math.max(0, keep - 1);
            for (int i = 0; i < toDelete; i++) {
                deleteRecursively(runs.get(i));
            }
        } catch (IOException e) {
            LOG.debug("Could not prune old audit runs in {}: {}", root, e.getMessage());
        }
    }

    private static void deleteRecursively(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    /** Releases per-scenario counters. */
    public static void endScenario() {
        COUNTERS.remove(ScenarioContext.scenarioId());
    }

    /** Folder holding the current scenario's audit screenshots. */
    public static Path scenarioDirectory() {
        return ConfigManager.getInstance().getPath("audit.dir", "target/audit-screenshots")
                .resolve(RUN_ID).resolve(scenarioFolder());
    }

    private static String scenarioFolder() {
        return ScenarioContext.sanitize(ScenarioContext.scenarioName()) + "_"
                + Integer.toHexString(ScenarioContext.scenarioId().hashCode());
    }

    static byte[] downscale(byte[] png, int maxWidth) throws IOException {
        if (maxWidth <= 0) {
            return png;
        }
        BufferedImage src = ImageIO.read(new ByteArrayInputStream(png));
        if (src == null || src.getWidth() <= maxWidth) {
            return png;
        }
        int height = (int) Math.round(src.getHeight() * (maxWidth / (double) src.getWidth()));
        BufferedImage scaled = new BufferedImage(maxWidth, height, BufferedImage.TYPE_INT_RGB);
        var g = scaled.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src.getScaledInstance(maxWidth, height, Image.SCALE_SMOOTH), 0, 0, null);
        } finally {
            g.dispose();
        }
        return toPng(scaled);
    }

    private static byte[] toPng(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static boolean isSuppressed() {
        return SUPPRESS_DEPTH.get() > 0;
    }

    private static boolean enabled(String key, boolean defaultValue) {
        return !isSuppressed() && ConfigManager.getInstance().getBoolean(key, defaultValue);
    }
}
