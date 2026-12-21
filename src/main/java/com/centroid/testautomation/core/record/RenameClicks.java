package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.forms.OcrWords;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Names the unnamed Forms clicks of a recording that was made without OCR naming. For each such click it takes the
 * screenshot saved with the closest earlier step (the screen the user was looking at when they clicked), reads the word
 * under the click position and writes the label into {@code recording.tsv}. The draft files are regenerated, and any
 * feature file given is rewritten so that "the unnamed control at position x,y" becomes {@code "Name" at position x,y}.
 *
 * <p>The window's top-left corner is found from the title bar text ("Oracle Applications"); when it cannot be found the
 * click stays unnamed. The previous recording is kept as {@code recording.tsv.bak-*}.
 *
 * <p>Usage: {@code RenameClicks <recordingFolder> [featureFile ...]}
 */
public final class RenameClicks {

    private static final Logger LOG = LoggerFactory.getLogger(RenameClicks.class);
    /** Height in points from the top of a macOS window to the centre of its title text. */
    private static final int TITLE_CENTRE = 14;
    private static final Pattern UNNAMED_STEP = Pattern.compile(
            "clicks the unnamed control at position (\\d+),(\\d+) of the Forms window");

    private RenameClicks() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: RenameClicks <recordingFolder> [featureFile ...]");
            System.exit(2);
        }
        Path folder = Path.of(args[0]);
        List<Path> features = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            features.add(Path.of(args[i]));
        }
        Result r = run(folder, features);
        System.out.println("Named " + r.named() + " of " + r.unnamedBefore() + " unnamed Forms clicks; "
                + r.stepsRewritten() + " feature step(s) rewritten.");
    }

    public record Result(int unnamedBefore, int named, int stepsRewritten) { }

    public static Result run(Path folder, List<Path> features) throws IOException {
        Path file = folder.resolve("recording.tsv");
        String name = folder.getFileName().toString();
        List<RecordedEvent> events = Recording.sorted(Recording.load(name, file).events());
        List<RecordedEvent> out = new ArrayList<>();
        Map<String, String> byPosition = new HashMap<>();
        Map<Path, Integer> windowTop = new HashMap<>();
        int unnamed = 0;
        int named = 0;
        String lastShot = "";
        for (RecordedEvent e : events) {
            RecordedEvent result = e;
            if (ClickNamer.needsName(e)) {
                unnamed++;
                result = nameOne(e, folder.resolve("shots").resolve(lastShot), windowTop);
                if (!result.label().isBlank()) {
                    named++;
                    byPosition.merge(key(ClickNamer.position(e.locator())), result.label(),
                            (a, b) -> a.equals(b) ? a : "");
                }
            }
            out.add(result);
            if (!e.shot().isBlank()) {
                lastShot = e.shot();
            }
        }
        if (named > 0) {
            Rerecord.backup(file);
            new Recording(name, out).save(file);
            GeneratedFiles generated = RecordingGenerator.generate(new Recording(name, out));
            for (Map.Entry<String, String> draft : generated.files().entrySet()) {
                Path target = folder.resolve("draft").resolve(draft.getKey());
                Files.createDirectories(target.getParent());
                Files.writeString(target, draft.getValue());
            }
        }
        int rewritten = 0;
        for (Path feature : features) {
            rewritten += rewriteFeature(feature, byPosition);
        }
        if (named < unnamed) {
            LOG.warn("{} of {} unnamed Forms click(s) could not be named; they stay as positions", unnamed - named, unnamed);
        }
        return new Result(unnamed, named, rewritten);
    }

    private static RecordedEvent nameOne(RecordedEvent click, Path shot, Map<Path, Integer> windowTop) {
        if (!Files.isRegularFile(shot)) {
            LOG.warn("No earlier screenshot for the click at {}: it stays unnamed", click.locator());
            return click;
        }
        try {
            BufferedImage img = ImageIO.read(shot.toFile());
            if (img == null) {
                return click;
            }
            // the window does not move during a recording: find it once, in the first picture that shows its title
            Integer top = windowTop.get(Path.of(""));
            if (top == null || top < 0) {
                top = findWindowTop(img);
                windowTop.put(Path.of(""), top);
            }
            if (top < 0) {
                LOG.warn("Could not locate the Forms window title in {}: the click at {} stays unnamed", shot.getFileName(),
                        click.locator());
                return click;
            }
            int[] window = {0, top, img.getWidth(), img.getHeight() - top};
            RecordedEvent named = ClickNamer.nameFrom(click, img, window, 1.0, null);
            if (named.label().isBlank()) {
                named = ClickNamer.nameByVision(named, img, window, 1.0);
            }
            if (named.label().isBlank()) {
                int[] at = ClickNamer.position(click.locator());
                BufferedImage crop = ClickNamer.anchorCrop(img, window, at, 1.0);
                if (crop != null) {
                    var file = com.centroid.testautomation.core.forms.RecordedAnchors.save(crop, at[0], at[1],
                            "Control at window position " + at[0] + "," + at[1] + " with no readable name (from the recording's screenshots)");
                    LOG.info("Image anchor for the click at ({},{}) saved as {}", at[0], at[1], file);
                }
            }
            return named;
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not name the click at {}: {}", click.locator(), e.getMessage());
            return click;
        }
    }

    /** Top edge of the Forms window found from its title text (read from the top strip, enlarged), or -1. */
    private static int findWindowTop(BufferedImage img) {
        int strip = Math.min(90, img.getHeight());
        int up = 3;
        BufferedImage big = new BufferedImage(img.getWidth() * up, strip * up, BufferedImage.TYPE_INT_RGB);
        var g = big.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(img.getSubimage(0, 0, img.getWidth(), strip), 0, 0, big.getWidth(), big.getHeight(), null);
        g.dispose();
        Path temp = null;
        try {
            temp = Files.createTempFile("ebs-title-", ".png");
            ImageIO.write(big, "png", temp.toFile());
            Process p = new ProcessBuilder("tesseract", temp.toAbsolutePath().toString(), "stdout", "--psm", "11", "tsv")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) {
                return -1;
            }
            List<int[]> hits = OcrWords.find(new String(out, StandardCharsets.UTF_8), "Oracle Applications");
            return hits.isEmpty() ? -1 : Math.max(0, (hits.get(0)[1] + hits.get(0)[3] / 2) / up - TITLE_CENTRE);
        } catch (IOException e) {
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        } finally {
            try {
                if (temp != null) {
                    Files.deleteIfExists(temp);
                }
            } catch (IOException ignored) {
                // temp file left behind
            }
        }
    }

    private static int rewriteFeature(Path feature, Map<String, String> byPosition) throws IOException {
        String text = Files.readString(feature);
        Matcher m = UNNAMED_STEP.matcher(text);
        StringBuilder sb = new StringBuilder();
        int count = 0;
        while (m.find()) {
            String label = byPosition.getOrDefault(m.group(1) + "," + m.group(2), "");
            if (label.isBlank()) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group()));
            } else {
                count++;
                m.appendReplacement(sb, Matcher.quoteReplacement("clicks " + NameUtil.gherkin(label) + " at position "
                        + m.group(1) + "," + m.group(2) + " of the Forms window"));
            }
        }
        m.appendTail(sb);
        if (count > 0) {
            Files.writeString(feature, sb.toString());
        }
        return count;
    }

    private static String key(int[] xy) {
        return xy[0] + "," + xy[1];
    }
}
