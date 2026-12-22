package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.forms.ClickTrace;
import com.centroid.testautomation.core.ai.VisionNamer;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.centroid.testautomation.core.forms.OcrWords;
import com.centroid.testautomation.core.forms.RecordedAnchors;
import com.centroid.testautomation.core.forms.ReplayCapabilities;

import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives a name to a Forms click the agent could not name (menus, tabs and icons have no accessible text). While the user
 * works, the recorder keeps the last few desktop frames in memory; when such a click arrives the newest frame taken
 * <em>before</em> it (the menu is still open there) is cropped around the click and read with Tesseract, and the word
 * under the pointer becomes the label. The replay can then find that text by OCR on any machine.
 *
 * <p>Nothing is written to disk and nothing is kept after the click; the label is dropped when it looks like a secret.
 * When OCR is unavailable or reads nothing the click simply stays unnamed (replayed by position).
 */
final class ClickNamer {

    private static final Logger LOG = LoggerFactory.getLogger(ClickNamer.class);
    private static final Pattern POSITION = Pattern.compile("(?:^|;)x:(-?\\d+);y:(-?\\d+)");
    private static final int MAX_LABEL = 40;

    private record Frame(long at, byte[] png) { }

    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    private long lastAt;
    private record Ui(long at, FormsSnapshot snapshot) { }

    private final ArrayDeque<Ui> uis = new ArrayDeque<>();
    private long lastUiAt;
    private static final int MAX_AGENT_LABEL = 80;
    private final java.util.Map<Long, BufferedImage> anchors = new java.util.HashMap<>();
    private final boolean available = ReplayCapabilities.ocr()
            && ConfigManager.getInstance().getBoolean("record.name.clicks", true);

    private boolean warned;

    /** True the first time it is asked, so a caller can warn once that naming is off. */
    boolean warnedOff() {
        boolean was = warned;
        warned = true;
        return was;
    }

    boolean available() {
        return available;
    }

    /** True when a click can be named by something: OCR, or recent agent snapshots to look the control up in. */
    boolean canName() {
        return available || !uis.isEmpty();
    }

    /**
     * Keeps the Forms agent's view of the UI (components with names and window-relative bounds) at most every
     * {@code record.ui.ms} milliseconds, so a click can be matched to the field or button under it.
     */
    void captureUi(Supplier<Optional<FormsSnapshot>> agent) {
        long now = System.currentTimeMillis();
        if (!ConfigManager.getInstance().getBoolean("record.name.clicks", true)
                || now - lastUiAt < ConfigManager.getInstance().getInt("record.ui.ms", 400)) {
            return;
        }
        lastUiAt = now;
        agent.get().ifPresent(snapshot -> {
            LabelCorrector.learn(snapshot);
            uis.addLast(new Ui(now, snapshot));
            while (uis.size() > 4) {
                uis.removeFirst();
            }
        });
    }

    /** The named control the agent reports under the click, or null. The newest view taken before the click is used. */
    private RecordedEvent nameByAgent(RecordedEvent click) {
        int[] rel = position(click.locator());
        Ui ui = null;
        for (Ui u : uis) {
            if (u.at() <= click.ts() - 30) {
                ui = u;
            }
        }
        if (rel == null || ui == null) {
            return null;
        }
        return nameFromSnapshotOrNull(click, ui.snapshot(), rel);
    }

    static RecordedEvent nameFromSnapshot(RecordedEvent click, FormsSnapshot snapshot, int[] rel) {
        RecordedEvent found = nameFromSnapshotOrNull(click, snapshot, rel);
        return found == null ? click : found;
    }

    private static RecordedEvent nameFromSnapshotOrNull(RecordedEvent click, FormsSnapshot snapshot, int[] rel) {
        return snapshot.elementAt(rel[0], rel[1]).map(el -> {
            String label = el.label().trim();
            if (label.length() > MAX_AGENT_LABEL || SecretLabels.looksSecret(label)) {
                return null;
            }
            ClickTrace.record("agent", label);
            ClickTrace.recorded(rel[0], rel[1], "agent");
            com.centroid.testautomation.core.Decisions.recordForms("agent", label, "the Forms agent reports a named control under the click at (" + rel[0] + "," + rel[1] + ")");
            LOG.info("Forms click at ({},{}) named '{}' by the Forms agent ({} in '{}')", rel[0], rel[1], label,
                    el.kind().toLowerCase(java.util.Locale.ROOT), el.window());
            return new RecordedEvent(click.ts(), click.source(), click.type(), click.kind(), click.window(), label,
                    click.value(), click.locator(), click.shot());
        }).orElse(null);
    }

    /** Keeps a frame at most every {@code record.frame.ms} milliseconds. */
    void capture(Supplier<Optional<byte[]>> desktop) {
        long now = System.currentTimeMillis();
        if (!available || now - lastAt < ConfigManager.getInstance().getInt("record.frame.ms", 350)) {
            return;
        }
        lastAt = now;
        desktop.get().ifPresent(png -> {
            frames.addLast(new Frame(now, png));
            while (frames.size() > 4) {
                frames.removeFirst();
            }
        });
    }

    /** The picture cropped for the unnamed click recorded at {@code ts}, handed over once; null when there is none. */
    BufferedImage takeAnchor(long ts) {
        return anchors.remove(ts);
    }

    /**
     * Asks the vision model (Ollama or GitHub Copilot) (when {@code ai.vision.enabled}) what is at the click. The picture is a wide crop so
     * the model sees the neighbouring tabs, prompts and window frame; its answer is checked like an OCR label.
     */
    static RecordedEvent nameByVision(RecordedEvent click, BufferedImage img, int[] window, double scale) {
        int[] rel = position(click.locator());
        var vision = VisionNamer.get();
        if (rel == null || vision.isEmpty()) {
            return click;
        }
        int cx = (int) Math.round((window[0] + rel[0]) * scale);
        int cy = (int) Math.round((window[1] + rel[1]) * scale);
        int hw = (int) Math.round(150 * scale);
        int hh = (int) Math.round(45 * scale);
        int x0 = Math.max(0, cx - hw);
        int y0 = Math.max(0, cy - hh);
        int x1 = Math.min(img.getWidth(), cx + hw);
        int y1 = Math.min(img.getHeight(), cy + hh);
        if (x1 - x0 < 20 || y1 - y0 < 20) {
            return click;
        }
        String label = vision.get().name(img.getSubimage(x0, y0, x1 - x0, y1 - y0)).map(LabelCorrector::correct).orElse("");
        if (label.isBlank() || SecretLabels.looksSecret(label)) {
            return click;
        }
        ClickTrace.record("vision", label);
            ClickTrace.recorded(rel[0], rel[1], "vision");
            com.centroid.testautomation.core.Decisions.recordForms("vision", "click at (" + rel[0] + "," + rel[1] + ")", "no agent control or OCR text under the click; the vision model named it");
            LOG.info("Forms click at ({},{}) named '{}' by the {} vision model", rel[0], rel[1], label, com.centroid.testautomation.core.ai.AiProviders.displayName());
        return new RecordedEvent(click.ts(), click.source(), click.type(), click.kind(), click.window(), label,
                click.value(), click.locator(), click.shot());
    }

    /**
     * Small picture of the control under an unnamed click, cut from the desktop picture taken before it.
     *
     * @param rel   click position relative to the Forms window, in screen points
     * @param scale picture pixels per screen point
     * @return the picture, or null when it would be blank or lies outside the picture (it would match anywhere)
     */
    static BufferedImage anchorCrop(BufferedImage img, int[] window, int[] rel, double scale) {
        int cx = (int) Math.round((window[0] + rel[0]) * scale);
        int cy = (int) Math.round((window[1] + rel[1]) * scale);
        int hw = (int) Math.round(RecordedAnchors.HALF_W * scale);
        int hh = (int) Math.round(RecordedAnchors.HALF_H * scale);
        int x0 = Math.max(0, cx - hw);
        int y0 = Math.max(0, cy - hh);
        int x1 = Math.min(img.getWidth(), cx + hw);
        int y1 = Math.min(img.getHeight(), cy + hh);
        if (x1 - x0 < hw || y1 - y0 < hh) {
            LOG.warn("No image anchor for the click at ({},{}): it is too close to the edge of the picture", rel[0], rel[1]);
            return null;
        }
        BufferedImage crop = new BufferedImage(x1 - x0, y1 - y0, BufferedImage.TYPE_INT_RGB);
        var g = crop.createGraphics();
        g.drawImage(img.getSubimage(x0, y0, x1 - x0, y1 - y0), 0, 0, null);
        g.dispose();
        double contrast = RecordedAnchors.contrast(crop);
        if (contrast < RecordedAnchors.MIN_CONTRAST) {
            LOG.warn("No image anchor for the click at ({},{}): the area is too plain to match reliably (contrast {}). "
                    + "It is replayed by position.", rel[0], rel[1], Math.round(contrast));
            return null;
        }
        return crop;
    }

    void clear() {
        frames.clear();
    }

    /** True for a Forms click the agent could not name and that carries a position. */
    static boolean needsName(RecordedEvent e) {
        return RecordedEvent.FORMS.equals(e.source()) && "CLICK".equals(e.type()) && e.label().isBlank()
                && e.value().isBlank() && !"SCROLLBAR".equals(e.kind()) && !e.isSecret() && position(e.locator()) != null;
    }

    /** {@code {x, y}} recorded relative to the main Forms window, or null. */
    static int[] position(String locator) {
        Matcher m = POSITION.matcher(locator == null ? "" : locator);
        return m.find() ? new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))} : null;
    }

    /**
     * @param window {@code {x, y, w, h}} of the main Forms window in screen points when the click was recorded
     * @return the event with a label, or unchanged when no name could be read
     */
    RecordedEvent name(RecordedEvent click, int[] window, Path debugDir) {
        if (!needsName(click)) {
            return click;
        }
        RecordedEvent byAgent = nameByAgent(click);
        if (byAgent != null) {
            return byAgent;
        }
        if (!available || window == null) {
            return click;
        }
        Frame frame = null;
        for (Frame f : frames) {
            if (f.at() <= click.ts() - 30) {
                frame = f;
            }
        }
        if (frame == null) {
            LOG.debug("No desktop frame from before the click at {}: the click stays unnamed", click.ts());
            return click;
        }
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(frame.png()));
            if (img == null) {
                return click;
            }
            double scale = screenScale(img);
            RecordedEvent named = nameFrom(click, img, window, scale, debugDir);
            if (named.label().isBlank()) {
                named = nameByVision(named, img, window, scale);
            }
            if (named.label().isBlank()) {
                BufferedImage crop = anchorCrop(img, window, position(click.locator()), scale);
                if (crop != null) {
                    anchors.put(click.ts(), crop);
                }
            }
            return named;
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not name the Forms click at {} by OCR: {}", click.locator(), e.getMessage());
            return click;
        }
    }

    /**
     * Names a click from a desktop picture taken before it.
     *
     * @param scale picture pixels per screen point (1 when the picture is already in points)
     */
    static RecordedEvent nameFrom(RecordedEvent click, BufferedImage img, int[] window, double scale, Path debugDir) {
        int[] rel = position(click.locator());
        try {
            String label = read(img, scale, window[0] + rel[0], window[1] + rel[1], click.ts(), window, debugDir);
            if (!label.isBlank() && !mostlyDigits(label)) {
                label = LabelCorrector.correct(label);
            }
            if (label.isBlank() || label.length() > MAX_LABEL || SecretLabels.looksSecret(label) || mostlyDigits(label)) {
                LOG.warn("Forms click at ({},{}) could not be named by OCR ({}): it stays unnamed and is replayed by position. "
                        + "Set record.debug.ocr=true to see what OCR looked at.", rel[0], rel[1],
                        label.isBlank() ? "nothing readable under the pointer" : "'" + label + "' looks like a value, not a control");
                return click;
            }
            ClickTrace.record("OCR", label);
            ClickTrace.recorded(rel[0], rel[1], "OCR");
            com.centroid.testautomation.core.Decisions.recordForms("ocr", "click at (" + rel[0] + "," + rel[1] + ")", "the agent has no accessible name here (menus, tabs and icons); OCR read the word under the pointer in the frame taken before the click");
            LOG.info("Forms click at ({},{}) named '{}' by OCR", rel[0], rel[1], label);
            return new RecordedEvent(click.ts(), click.source(), click.type(), click.kind(), click.window(), label,
                    click.value(), click.locator(), click.shot());
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not name the Forms click at ({},{}) by OCR: {}", rel[0], rel[1], e.getMessage());
            return click;
        }
    }

    /** A date, quantity or code typed in a field is a value, not the name of a control. */
    static boolean mostlyDigits(String label) {
        long digits = label.chars().filter(Character::isDigit).count();
        long letters = label.chars().filter(Character::isLetter).count();
        return digits > 0 && digits >= letters;
    }

    /** Half sizes in screen points of the areas read, tightest first: a tight crop reads a button's own text best. */
    private static final int[][] READ_AREAS = {{60, 18}, {110, 24}, {320, 36}};

    /** OCR around the screen point {@code (sx, sy)} (points); returns the text under the pointer. */
    private static String read(BufferedImage img, double scale, int sx, int sy, long ts, int[] window, Path debugDir) throws IOException {
        int px = (int) Math.round(sx * scale);
        int py = (int) Math.round(sy * scale);
        String phrase = "";
        for (int[] area : READ_AREAS) {
            phrase = readArea(img, scale, px, py, (int) (area[0] * scale), (int) (area[1] * scale), ts, sx, sy, window, debugDir,
                    area == READ_AREAS[READ_AREAS.length - 1]);
            if (!phrase.isBlank() && !mostlyDigits(phrase)) {
                return phrase;
            }
        }
        return phrase;
    }

    private static String readArea(BufferedImage img, double scale, int px, int py, int halfW, int halfH, long ts, int sx, int sy,
                                   int[] window, Path debugDir, boolean last) throws IOException {
        int x0 = Math.max(0, px - halfW);
        int y0 = Math.max(0, py - halfH);
        int x1 = Math.min(img.getWidth(), px + halfW);
        int y1 = Math.min(img.getHeight(), py + halfH);
        if (x1 - x0 < 10 || y1 - y0 < 10) {
            return "";
        }
        BufferedImage crop = img.getSubimage(x0, y0, x1 - x0, y1 - y0);
        int up = Math.max(1, (int) Math.round(4 / scale));
        if (up > 1) {
            BufferedImage big = new BufferedImage(crop.getWidth() * up, crop.getHeight() * up, BufferedImage.TYPE_INT_RGB);
            var g = big.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(crop, 0, 0, big.getWidth(), big.getHeight(), null);
            g.dispose();
            crop = big;
        }
        Path temp = Files.createTempFile("ebs-name-", ".png");
        try {
            ImageIO.write(crop, "png", temp.toFile());
            Process p = new ProcessBuilder("tesseract", temp.toAbsolutePath().toString(), "stdout", "--psm", "11", "tsv")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                LOG.warn("Tesseract did not finish within 10 s: Forms clicks cannot be named");
                return "";
            }
            if (p.exitValue() != 0 || out.length == 0) {
                LOG.warn("Tesseract failed (exit {}, {} bytes): Forms clicks cannot be named", p.exitValue(), out.length);
                return "";
            }
            String phrase = OcrWords.phraseAt(new String(out, StandardCharsets.UTF_8), (px - x0) * up, (py - y0) * up);
            if (phrase.isBlank() && last && debugDir != null) {
                dumpCrop(crop, ts, sx, sy, window, img, scale, (px - x0) * up, (py - y0) * up, debugDir);
            }
            return phrase;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Debug aid (record.debug.ocr=true): keeps the crop OCR could not read, with a red cross where the click maps to,
     * so a wrong position or a stale frame is visible. The crop is desktop pixels, so it is opt-in and never default.
     */
    private static void dumpCrop(BufferedImage crop, long ts, int sx, int sy, int[] window, BufferedImage frame,
                                 double scale, int cx, int cy, Path dir) {
        try {
            BufferedImage marked = new BufferedImage(crop.getWidth(), crop.getHeight(), BufferedImage.TYPE_INT_RGB);
            var g = marked.createGraphics();
            g.drawImage(crop, 0, 0, null);
            g.setColor(java.awt.Color.RED);
            g.drawLine(cx - 12, cy, cx + 12, cy);
            g.drawLine(cx, cy - 12, cx, cy + 12);
            g.dispose();
            Files.createDirectories(dir);
            Files.write(dir.resolve(ts + "-ocr-crop.png"), toPng(marked));
            LOG.info("OCR debug for click {}: window={} screenPoint=({},{}) frame={}x{}px scale={} crop saved as {}-ocr-crop.png",
                    ts, java.util.Arrays.toString(window), sx, sy, frame.getWidth(), frame.getHeight(), scale, ts);
        } catch (IOException e) {
            LOG.debug("Could not save the OCR debug crop: {}", e.getMessage());
        }
    }

    private static byte[] toPng(BufferedImage img) throws IOException {
        var out = new java.io.ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static double screenScale(BufferedImage img) {
        return img.getWidth() / (double) screenWidth(img.getWidth());
    }

    /** Width of the primary screen in points (the capture is in pixels, twice as wide on a Retina display). */
    private static int screenWidth(int pixelWidth) {
        try {
            if (!GraphicsEnvironment.isHeadless()) {
                return Math.max(1, Toolkit.getDefaultToolkit().getScreenSize().width);
            }
        } catch (RuntimeException ignored) {
            // fall through to scale 1
        }
        return pixelWidth;
    }
}
