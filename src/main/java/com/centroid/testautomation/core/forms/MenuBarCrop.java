package com.centroid.testautomation.core.forms;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Keeps only the first N items of a captured menu-bar strip ("File Edit View ..."), because the items after
 * the first few differ from form to form (for example an extra Actions menu). Items are told apart by the
 * wide empty gaps between words; the gaps inside a word are narrow.
 */
public final class MenuBarCrop {

    private MenuBarCrop() {
    }

    /** @return the leading {@code items} menu entries of the strip; the whole image if it has fewer or none are found */
    public static BufferedImage leadingItems(BufferedImage strip, int items) {
        if (items <= 0 || strip.getWidth() < 4 || strip.getHeight() < 4) {
            return strip;
        }
        int w = strip.getWidth();
        int h = strip.getHeight();
        int minGap = Math.max(4, Math.round(h * 0.6f));
        int count = 0;
        int run = 0;
        boolean inItem = false;
        int lastInk = -1;
        for (int x = 0; x < w; x++) {
            if (columnIsBackground(strip, x)) {
                run++;
                if (inItem && run >= minGap) {
                    inItem = false;
                    count++;
                    if (count == items) {
                        return strip.getSubimage(0, 0, Math.min(w, lastInk + 3), h);
                    }
                }
            } else {
                inItem = true;
                run = 0;
                lastInk = x;
            }
        }
        return strip;
    }

    /** Writes the cropped strip to a temporary PNG and returns its path. */
    public static Path cropToTemp(Path image, int items) throws IOException {
        BufferedImage src = ImageIO.read(image.toFile());
        BufferedImage out = leadingItems(src, items);
        if (out == src) {
            return image;
        }
        Path tmp = Files.createTempFile("menubar-first" + items + "-", ".png");
        tmp.toFile().deleteOnExit();
        ImageIO.write(out, "png", tmp.toFile());
        return tmp;
    }

    /** Background is read per row from the left margin column, because the strip has a vertical gradient. */
    private static boolean columnIsBackground(BufferedImage img, int x) {
        for (int y = 0; y < img.getHeight(); y++) {
            if (distance(img.getRGB(x, y), img.getRGB(0, y)) > 60) {
                return false;
            }
        }
        return true;
    }

    private static int distance(int a, int b) {
        return Math.abs(((a >> 16) & 255) - ((b >> 16) & 255))
                + Math.abs(((a >> 8) & 255) - ((b >> 8) & 255))
                + Math.abs((a & 255) - (b & 255));
    }
}
