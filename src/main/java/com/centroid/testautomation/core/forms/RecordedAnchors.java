package com.centroid.testautomation.core.forms;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import javax.imageio.ImageIO;

/**
 * Small pictures of controls that have no readable name (icons, fields, buttons), cropped by the recorder around the
 * click and used at replay to find the control on screen before the recorded position is tried. The picture is named
 * after the position it was recorded at, so the replay needs no extra step text: {@code recorded/click_<x>_<y>.png}.
 * Pictures are kept per environment profile (see {@link AnchorProfile}) with the display scale they were taken at.
 */
public final class RecordedAnchors {

    /** Half the crop size in screen points: a 76 x 30 point picture around the click. */
    public static final int HALF_W = 38;
    public static final int HALF_H = 15;
    /** Pictures with less variation than this (luminance standard deviation, 0-255) are blank and would match anywhere. */
    public static final double MIN_CONTRAST = 14.0;

    private RecordedAnchors() {
    }

    /** Anchor key (relative to the images root) for the click recorded at window position {@code (x, y)}. */
    public static String imageName(int x, int y) {
        return "recorded/click_" + x + "_" + y + ".png";
    }

    /** Luminance standard deviation of {@code img}; a flat or blank picture is close to 0. */
    public static double contrast(BufferedImage img) {
        long n = (long) img.getWidth() * img.getHeight();
        if (n == 0) {
            return 0;
        }
        double sum = 0;
        double sumSq = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int rgb = img.getRGB(x, y);
                double l = 0.299 * ((rgb >> 16) & 0xff) + 0.587 * ((rgb >> 8) & 0xff) + 0.114 * (rgb & 0xff);
                sum += l;
                sumSq += l * l;
            }
        }
        double mean = sum / n;
        return Math.sqrt(Math.max(0, sumSq / n - mean * mean));
    }

    /**
     * Writes the picture and its manifest entry under {@code src/test/resources/<images root>/<profile>/recorded/}.
     *
     * @return the file written
     */
    public static Path save(BufferedImage crop, int x, int y, String description) {
        String profile = AnchorProfile.current();
        Path root = Paths.get("src", "test", "resources").resolve(ImageManifest.imagesRoot());
        String name = imageName(x, y);
        String key = profile.isEmpty() ? name : profile + "/" + name;
        Path file = root.resolve(key);
        try {
            Files.createDirectories(file.getParent());
            ImageIO.write(crop, "png", file.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot save the anchor " + file, e);
        }
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("similarity", "0.85");
        attributes.put("scale", Long.toString(Math.round(ImageManifest.currentDisplayScalePercent())));
        attributes.put("os", JnlpLauncher.currentOs().name().toLowerCase(Locale.ROOT));
        attributes.put("captured", LocalDate.now().toString());
        attributes.put("description", description);
        ImageManifest.record(root.resolve(ImageManifest.MANIFEST_FILE), key, attributes);
        return file;
    }

    /**
     * Factor to resize a stored picture by so it matches this display: the current display scale over the one it was
     * captured at (1 when the manifest does not say). A picture taken at 200% and replayed at 100% gets 0.5.
     */
    public static double scaleFactor(String effectiveKey) {
        double captured = ImageManifest.getInstance().attribute(effectiveKey, "scale").map(s -> {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException e) {
                return 0.0;
            }
        }).orElse(0.0);
        return captured > 0 ? scaleFactorFor(captured, ImageManifest.currentDisplayScalePercent()) : 1.0;
    }

    /** Resize factor for a picture captured at {@code capturedPercent} display scale, shown at {@code currentPercent}. */
    public static double scaleFactorFor(double capturedPercent, double currentPercent) {
        return currentPercent / capturedPercent;
    }
}
