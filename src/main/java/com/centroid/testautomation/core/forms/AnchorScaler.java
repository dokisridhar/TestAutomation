package com.centroid.testautomation.core.forms;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.imageio.ImageIO;

/**
 * Produces resized copies of anchor images so matching can survive a different font size, Java runtime or
 * display scale. Resized files are cached in the temp directory for the life of the JVM.
 */
final class AnchorScaler {

    private static final Map<String, Path> CACHE = new ConcurrentHashMap<>();

    private AnchorScaler() {
    }

    /** Parses a comma-separated list of positive scale factors, ignoring blanks, invalid values and 1.0. */
    static List<Double> parseFactors(String csv) {
        List<Double> factors = new ArrayList<>();
        if (csv == null) {
            return factors;
        }
        for (String part : csv.split(",")) {
            String s = part.trim();
            if (s.isEmpty()) {
                continue;
            }
            try {
                double f = Double.parseDouble(s);
                if (f > 0 && Math.abs(f - 1.0) > 0.001 && !factors.contains(f)) {
                    factors.add(f);
                }
            } catch (NumberFormatException ignored) {
                // skip invalid entry
            }
        }
        return factors;
    }

    /** Target size of {@code size} after scaling, never below 1 pixel. */
    static int scaledSize(int size, double factor) {
        return Math.max(1, (int) Math.round(size * factor));
    }

    /** Returns a PNG file holding {@code original} resized by {@code factor} (cached). */
    static Path scaled(Path original, double factor) {
        String key = original.toAbsolutePath() + "@" + String.format(Locale.ROOT, "%.3f", factor);
        return CACHE.computeIfAbsent(key, k -> {
            try {
                BufferedImage src = ImageIO.read(original.toFile());
                if (src == null) {
                    throw new IOException("Not a readable image: " + original);
                }
                BufferedImage dst = resize(src, scaledSize(src.getWidth(), factor), scaledSize(src.getHeight(), factor));
                Path out = Files.createTempFile("ebs-anchor-scaled-", ".png");
                ImageIO.write(dst, "png", out.toFile());
                out.toFile().deleteOnExit();
                return out;
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot scale anchor " + original, e);
            }
        });
    }

    static BufferedImage resize(BufferedImage src, int width, int height) {
        BufferedImage dst = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(src, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return dst;
    }
}
