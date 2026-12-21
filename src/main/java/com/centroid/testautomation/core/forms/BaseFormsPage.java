package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.Waits;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.sikuli.script.Match;
import org.sikuli.script.Pattern;
import org.sikuli.script.Region;
import org.sikuli.script.Screen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Base class for SikuliX Oracle Forms page objects.
 *
 * <p>Enforces the framework rules: images are resolved from {@code images/forms/<app>/<imageDirectory>/},
 * every search is bounded to the page's active {@link Region}, similarity comes from the image manifest,
 * and no absolute screen coordinates are used.
 */
public abstract class BaseFormsPage {

    private static final Map<String, Path> RESOLVED_IMAGES = new ConcurrentHashMap<>();

    protected final Logger log = LoggerFactory.getLogger(getClass());
    protected final SikuliManager sikuli;
    protected final ConfigManager config;
    private final String imageDirectory;
    private Region activeRegion;

    /** @param imageDirectory sub-folder of the anchor root ({@code images/forms/<app>}) holding this page's anchors (e.g. {@code login}) */
    protected BaseFormsPage(String imageDirectory) {
        this.sikuli = SikuliManager.getInstance();
        this.config = ConfigManager.getInstance();
        this.imageDirectory = imageDirectory;
    }

    protected String imagesRoot() {
        return ImageManifest.imagesRoot();
    }

    /** Relative manifest key, e.g. {@code login/forms_window_anchor.png}. */
    protected String imageKey(String imageName) {
        return imageName.contains("/") ? imageName : imageDirectory + "/" + imageName;
    }

    /**
     * Key actually used for an anchor: {@code <profile>/<key>} when an environment-specific capture exists
     * (see {@link AnchorProfile}), otherwise the generic {@code <key>}.
     */
    protected String effectiveKey(String imageName) {
        String key = imageKey(imageName);
        String profile = AnchorProfile.current();
        if (!profile.isEmpty() && resource(profile + "/" + key) != null) {
            return profile + "/" + key;
        }
        return key;
    }

    /** True if the anchor image has been captured and is on the classpath. */
    protected boolean hasImage(String imageName) {
        return resource(effectiveKey(imageName)) != null;
    }

    protected Pattern pattern(String imageName) {
        String key = effectiveKey(imageName);
        return pattern(imageName, ImageManifest.getInstance().similarity(key));
    }

    protected Pattern pattern(String imageName, double similarity) {
        String key = effectiveKey(imageName);
        ImageManifest.getInstance().warnIfCaptureMismatch(key);
        return new Pattern(resolveImage(key).toString()).similar(similarity);
    }

    /**
     * Like {@link #pattern(String)} but matches only the first {@code items} entries of a menu-bar strip, so
     * menus that exist only on some forms (for example Actions) do not break the match.
     */
    protected Pattern leadingMenuPattern(String imageName, int items) {
        String key = effectiveKey(imageName);
        double similarity = ImageManifest.getInstance().similarity(key);
        try {
            return new Pattern(MenuBarCrop.cropToTemp(resolveImage(key), items).toString()).similar(similarity);
        } catch (java.io.IOException e) {
            log.warn("Could not crop '{}' to its first {} menu items ({}); using the full image", imageName, items, e.getMessage());
            return pattern(imageName);
        }
    }

    protected int formsTimeout() {
        return config.getInt("forms.timeout.seconds", 45);
    }

    protected boolean hasActiveRegion() {
        return activeRegion != null;
    }

    /** The bounded region all searches on this page are confined to. */
    protected Region activeRegion() {
        if (activeRegion == null) {
            throw new IllegalStateException(getClass().getSimpleName()
                    + " has no active region. Locate the window anchor first (e.g. waitForFormsLaunch).");
        }
        return activeRegion;
    }

    protected void setActiveRegion(Region region) {
        Screen screen = sikuli.screen();
        Region bounded = region.intersection(screen);
        this.activeRegion = bounded;
        log.debug("Active region set to {}", SikuliManager.describe(bounded));
    }

    /**
     * Derives a window region from a top-left anchor (e.g. the Forms title bar): from the anchor to the
     * right/bottom screen edges. Uses only the anchor's matched position - never hardcoded coordinates.
     */
    protected Region regionFromAnchorToScreenEdge(Match anchor) {
        Screen screen = sikuli.screen();
        int x = Math.max(screen.x, anchor.x);
        int y = Math.max(screen.y, anchor.y);
        return new Region(x, y, screen.x + screen.w - x, screen.y + screen.h - y);
    }

    /** Waits for an anchor inside the active region. */
    protected Match waitFor(String imageName) {
        return waitFor(imageName, formsTimeout());
    }

    protected Match waitFor(String imageName, int timeoutSec) {
        return sikuli.waitAndGetRegion(activeRegion(), pattern(imageName), timeoutSec);
    }

    /** Non-throwing bounded lookup inside the active region. */
    protected Optional<Match> findInActive(String imageName, double timeoutSec) {
        return sikuli.find(activeRegion(), pattern(imageName), timeoutSec);
    }

    /** Non-throwing bounded lookup inside an explicit sub-region. */
    protected Optional<Match> findIn(Region searchArea, String imageName, double timeoutSec) {
        return sikuli.find(searchArea, pattern(imageName), timeoutSec);
    }

    protected void clickAnchor(String imageName, String description) {
        sikuli.click(waitFor(imageName), description);
    }

    /**
     * Last-resort click for a control that has no name, no image anchor and no keyboard path (Forms menus, tabs,
     * toolbar icons). The point is relative to the main Forms window, whose position the agent reports at run time, so
     * it is not an absolute screen coordinate and survives moving the window. It must lie inside that window (and the
     * active region when one is set). Goes through the audit hook like any click.
     */
    protected void clickRelativeToWindow(int relX, int relY, String description) {
        ClickTrace.expect(relX, relY);
        if (ItemGuard.skipping()) {
            log.info("Skipped (rest of item skipped): click '{}'", description);
            return;
        }
        int[] b = FormsAgentClient.getInstance().windowBounds().orElseThrow(() -> new FormsElementNotFoundException(
                "Cannot click '" + description + "': the Forms agent did not report the Forms window position. "
                        + "Enable forms.agent.enabled=true, or add a keyboard shortcut or an image anchor for this control."));
        if (relX < 0 || relY < 0 || relX >= b[2] || relY >= b[3]) {
            throw new FormsElementNotFoundException("Recorded position (" + relX + "," + relY + ") for '" + description
                    + "' is outside the Forms window (" + b[2] + "x" + b[3] + "). The window size changed since recording; re-record it.");
        }
        if (clickRecordedAnchor(b, relX, relY, description)) {
            return;
        }
        if (clickByVision(b, relX, relY, description)) {
            return;
        }
        Region target = new Region(b[0] + relX, b[1] + relY, 1, 1);
        if (hasActiveRegion() && !activeRegion().contains(target)) {
            throw new FormsElementNotFoundException("Position for '" + description + "' is outside the active region.");
        }
        log.info("Clicking '{}' by position ({},{}) relative to the Forms window; no name or image was available",
                description, relX, relY);
        ClickTrace.record("position", description);
                    sikuli.click(target, description + " @(" + relX + "," + relY + ")");
    }

    /**
     * Opt-in last resort before the raw position ({@code ai.vision.replay.enabled}): shows the local vision model the
     * area around the recorded position and asks where the control is. The answer is used only if it is near the
     * recorded position and a second look at that spot gives the same name, so a wrong guess is never clicked.
     */
    private boolean clickByVision(int[] window, int relX, int relY, String description) {
        if (description == null || description.isBlank() || description.startsWith("unnamed")
                || !config.getBoolean("ai.vision.replay.enabled", false)) {
            return false;
        }
        try {
            var vision = com.centroid.testautomation.core.ai.VisionNamer.get();
            if (vision.isEmpty()) {
                return false;
            }
            int hw = config.getInt("ai.vision.replay.half.width", 160);
            int hh = config.getInt("ai.vision.replay.half.height", 60);
            Region area = new Region(window[0] + relX - hw, window[1] + relY - hh, hw * 2, hh * 2)
                    .intersection(new Region(window[0], window[1], window[2], window[3])).intersection(sikuli.screen());
            if (area.w < 20 || area.h < 20) {
                return false;
            }
            java.awt.image.BufferedImage shot = sikuli.screen().capture(area).getImage();
            var at = vision.get().locate(shot, description);
            if (at.isEmpty()) {
                log.info("Vision did not see '{}' near its recorded position; using the position", description);
                return false;
            }
            int cx = area.x + (int) Math.round(at.get()[0] * area.w);
            int cy = area.y + (int) Math.round(at.get()[1] * area.h);
            double d = Math.hypot(cx - (window[0] + relX), cy - (window[1] + relY));
            if (d > config.getInt("ai.vision.replay.max.distance", 120)) {
                log.warn("Vision placed '{}' {} px from the recorded position: ignored", description, (int) d);
                return false;
            }
            Region spot = new Region(cx - 60, cy - 18, 120, 36).intersection(sikuli.screen());
            var named = vision.get().name(sikuli.screen().capture(spot).getImage());
            if (named.isEmpty() || !named.get().trim().equalsIgnoreCase(description.trim())) {
                log.warn("Vision answer for '{}' failed the second look (saw '{}'): ignored", description, named.orElse("nothing"));
                return false;
            }
            log.info("Clicking '{}' found by the vision model ({} px from where it was recorded)", description, (int) d);
            ClickTrace.record("vision", description);
                    sikuli.click(new Region(cx, cy, 1, 1), description + " (vision)");
            return true;
        } catch (RuntimeException e) {
            log.warn("Vision lookup for '{}' failed ({}); using the position", description, e.getMessage());
            return false;
        }
    }

    /**
     * Reads the text of a Forms field through the Forms agent and records it under {@code name} for the report and
     * later steps. The field is looked up in the named window first, then in any window (a title can carry the
     * responsibility or record). In a grid the first row with a value is taken. Waits for a value because Forms
     * fills in a number such as a requisition number only after Save returns.
     */
    public String capture(String window, String label, String name) {
        if (!FormsAgentClient.getInstance().isEnabled()) {
            throw new FormsElementNotFoundException("Cannot capture '" + label + "': reading a Forms field needs the Forms "
                    + "agent. Set forms.agent.enabled=true.");
        }
        com.centroid.testautomation.core.report.AuditScreenshotManager.beforeFormsAction("capture " + describeField(label) + " in '" + window + "'");
        int seconds = config.getInt("capture.timeout.seconds", 20);
        String value;
        try {
            value = Waits.until("a value in the '" + label + "' field of '" + window + "'",
                    java.time.Duration.ofSeconds(seconds), java.time.Duration.ofMillis(500), () -> readField(window, label)).strip();
        } catch (com.centroid.testautomation.core.WaitTimeoutException e) {
            throw new FormsElementNotFoundException("Could not capture '" + label + "' as '" + name + "': the field was not "
                    + "found in the Forms window '" + window + "' or stayed empty after " + seconds + " seconds.", e);
        }
        com.centroid.testautomation.core.CapturedValues.record(name, label, value, "FORMS", window);
        return value;
    }

    private static String describeField(String label) {
        return label == null || label.isBlank() ? "the focused field" : "'" + label + "'";
    }

    private String readField(String window, String label) {
        Optional<FormsSnapshot> snapshot = FormsAgentClient.getInstance().snapshot();
        if (snapshot.isEmpty()) {
            return null;
        }
        if (label == null || label.isBlank()) {
            return snapshot.get().elements().stream()
                    .filter(e -> e.focused() && ("FIELD".equals(e.kind()) || "LIST".equals(e.kind())))
                    .map(e -> e.text().trim()).filter(t -> !t.isEmpty()).findFirst().orElse(null);
        }
        java.util.List<String> values = snapshot.get().values(window, label);
        if (values.isEmpty()) {
            values = snapshot.get().elements().stream()
                    .filter(e -> "FIELD".equals(e.kind()) || "LIST".equals(e.kind()))
                    .filter(e -> e.label() != null && e.label().trim().equalsIgnoreCase(label.trim()))
                    .map(e -> e.text().trim())
                    .filter(t -> !t.isEmpty())
                    .toList();
        }
        return values.isEmpty() ? null : values.get(0);
    }

    /**
     * Finds the control by name in the Forms agent's view of the UI and clicks its centre, so a field or button is hit
     * wherever the layout puts it, at any display scale (the agent reports window-relative points, not pixels). Of the
     * controls with that name the one nearest the recorded position is used, which picks the right row of a grid.
     */
    private boolean clickByAgent(int[] window, String label, int relX, int relY) {
        Optional<FormsSnapshot> snapshot = FormsAgentClient.getInstance().snapshot();
        if (snapshot.isEmpty()) {
            return false;
        }
        int max = config.getInt("forms.ocr.max.distance", 250);
        FormsSnapshot.Element best = null;
        double bestDistance = Double.MAX_VALUE;
        for (FormsSnapshot.Element e : snapshot.get().elements()) {
            if ("WINDOW".equals(e.kind()) || "LABEL".equals(e.kind()) || !e.enabled() || e.width() <= 0 || e.height() <= 0
                    || e.label() == null || !e.label().trim().equalsIgnoreCase(label.trim())) {
                continue;
            }
            double d = Math.hypot(e.x() + e.width() / 2.0 - relX, e.y() + e.height() / 2.0 - relY);
            if (d < bestDistance) {
                best = e;
                bestDistance = d;
            }
        }
        if (best == null || bestDistance > max) {
            return false;
        }
        Region target = new Region(window[0] + best.x() + best.width() / 2, window[1] + best.y() + best.height() / 2, 1, 1);
        log.info("Clicking '{}' found by the Forms agent ({} px from where it was recorded)", label, (int) bestDistance);
        ClickTrace.record("agent", label);
                    sikuli.click(target, label + " (agent)");
        return true;
    }

    /**
     * Looks for the picture the recorder cut out around this click ({@link RecordedAnchors}) inside the Forms window
     * and clicks its centre. The picture is resized by display scale over the scale it was captured at, so one taken at
     * 200% still matches at 100%; the usual scale retries in {@link SikuliManager} follow. A match far from the recorded
     * position is ignored (the same icon can appear twice). Returns false when there is no picture or no match.
     */
    private boolean clickRecordedAnchor(int[] window, int relX, int relY, String description) {
        String name = RecordedAnchors.imageName(relX, relY);
        if (!hasImage(name)) {
            return false;
        }
        try {
            String key = effectiveKey(name);
            double similarity = config.getDouble("forms.recorded.anchor.similarity", ImageManifest.getInstance().similarity(key));
            double factor = RecordedAnchors.scaleFactor(key);
            Pattern pattern = Math.abs(factor - 1.0) < 0.01
                    ? pattern(name, similarity)
                    : new Pattern(AnchorScaler.scaled(resolveImage(key), factor).toString()).similar(similarity);
            Region area = new Region(window[0], window[1], window[2], window[3]).intersection(sikuli.screen());
            int max = config.getInt("forms.ocr.max.distance", 250);
            int ex = window[0] + relX;
            int ey = window[1] + relY;
            Optional<Match> found = sikuli.find(area, pattern, config.getInt("forms.recorded.anchor.timeout.seconds", 3));
            if (found.isPresent()) {
                Match m = found.get();
                double d = Math.hypot(m.x + m.w / 2.0 - ex, m.y + m.h / 2.0 - ey);
                if (d <= max) {
                    log.info("Clicking '{}' found by its recorded image ({} px from where it was recorded, scale x{})",
                            description, (int) d, String.format(java.util.Locale.ROOT, "%.2f", factor));
                    ClickTrace.record("image", description);
                    sikuli.click(m, description + " (image)");
                    return true;
                }
                log.warn("Recorded image for '{}' matched {} px from the recorded position: ignored", description, (int) d);
                return false;
            }
            log.warn("Recorded image for '{}' ({}) was not found in the Forms window; using the recorded position", description, name);
        } catch (RuntimeException e) {
            log.warn("Recorded image for '{}' could not be used ({}); using the recorded position", description, e.getMessage());
        }
        return false;
    }

    /**
     * Clicks a control by the text it shows. Tries OCR inside the Forms window first and takes the match nearest to
     * the recorded position (so a word that also appears elsewhere is not picked by mistake); when OCR is off,
     * unavailable or finds nothing close enough, falls back to the recorded window-relative position.
     */
    protected void clickByTextOrPosition(String label, int relX, int relY) {
        ClickTrace.expect(relX, relY);
        if (ItemGuard.skipping()) {
            log.info("Skipped (rest of item skipped): click '{}'", label);
            return;
        }
        ConfigManager cfg = ConfigManager.getInstance();
        int[] b = FormsAgentClient.getInstance().windowBounds().orElse(null);
        ReplayCapabilities.logOnce();
        if (b != null && !label.isBlank() && clickByAgent(b, label, relX, relY)) {
            return;
        }
        if (b != null && !label.isBlank() && ReplayCapabilities.ocr()) {
            Region window = new Region(b[0], b[1], b[2], b[3]).intersection(sikuli.screen());
            int max = cfg.getInt("forms.ocr.max.distance", 250);
            int ex = b[0] + relX;
            int ey = b[1] + relY;
            Region best = null;
            double bestDistance = Double.MAX_VALUE;
            for (Region r : sikuli.findTextRegions(window, label)) {
                double d = Math.hypot(r.x + r.w / 2.0 - ex, r.y + r.h / 2.0 - ey);
                if (d < bestDistance) {
                    best = r;
                    bestDistance = d;
                }
            }
            if (best != null && bestDistance <= max) {
                log.info("Clicking '{}' found by OCR ({} px from where it was recorded)", label, (int) bestDistance);
                ClickTrace.record("OCR", label);
                    sikuli.click(best, label + " (OCR)");
                return;
            }
            log.info("'{}' was not found by OCR near its recorded position; using the position", label);
        }
        clickRelativeToWindow(relX, relY, label);
    }

    /**
     * Clears the current Forms field. Where the OS lets Forms receive function keys this is Clear Field (F5);
     * elsewhere (macOS by default) Home, Shift+End, Backspace does the same without a function key.
     */
    public void clearField() {
        if (ReplayCapabilities.functionKeys()) {
            log.info("Clear field: F5");
            sikuli.sendShortcut(null, FormsKey.CLEAR_FIELD.key(), FormsKey.CLEAR_FIELD.modifier());
        } else {
            log.info("Clear field: Home, Shift+End, Backspace (function keys are off on this OS)");
            sikuli.sendShortcut(null, "HOME", null);
            sikuli.sendShortcut(null, "END", "SHIFT");
            sikuli.sendShortcut(null, "BACKSPACE", null);
        }
    }

    protected void shortcut(FormsKey key) {
        sikuli.sendShortcut(activeRegion(), key.key(), key.modifier());
    }

    private static URL resource(String key) {
        String root = ImageManifest.imagesRoot();
        return Thread.currentThread().getContextClassLoader().getResource(root + "/" + key);
    }

    private Path resolveImage(String key) {
        return RESOLVED_IMAGES.computeIfAbsent(key, k -> {
            URL url = resource(k);
            if (url == null) {
                throw new MissingVisualAnchorException("Visual anchor '" + imagesRoot() + "/" + k + "' is missing. "
                        + "Capture it from the target environment (profile '" + AnchorProfile.current() + "') into src/test/resources/" + imagesRoot() + "/<profile>/" + k
                        + " following .agent/skills/forms-pattern-matcher/SKILL.md");
            }
            try {
                if ("file".equals(url.getProtocol())) {
                    return Paths.get(url.toURI());
                }
                Path temp = Files.createTempFile("ebs-anchor-", "-" + Paths.get(k).getFileName());
                try (InputStream in = url.openStream()) {
                    Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
                }
                temp.toFile().deleteOnExit();
                return temp;
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot load visual anchor " + k, e);
            } catch (URISyntaxException e) {
                throw new IllegalStateException("Invalid anchor URL " + url, e);
            }
        });
    }
}
