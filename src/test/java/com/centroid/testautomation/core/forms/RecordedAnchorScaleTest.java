package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sikuli.script.Finder;
import org.sikuli.script.Match;
import org.sikuli.script.Pattern;

/**
 * An anchor cut at 200% display scale must still be found on a 100% display (and the other way round). The same toy
 * window is drawn natively at both scales, the way a real display renders it, so this is not just a resize of one image.
 */
public class RecordedAnchorScaleTest {

    @BeforeAll
    static void needsOpenCv() {
        assumeFalse(SikuliManager.isUnsupportedAppleSilicon(), SikuliManager.APPLE_SILICON_HINT);
    }

    private static BufferedImage window(double scale) {
        int w = (int) (500 * scale);
        int h = (int) (200 * scale);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.scale(scale, scale);
        g.setColor(new Color(0xE8EEF7));
        g.fillRect(0, 0, 500, 200);
        g.setFont(new Font("SansSerif", Font.PLAIN, 12));
        String[] tabs = {"Location", "Intransit", "Reason", "Transaction ID", "Type"};
        int x = 10;
        for (String t : tabs) {
            int tw = g.getFontMetrics().stringWidth(t) + 20;
            g.setColor(t.equals("Location") ? new Color(0xC9D8EE) : new Color(0xB4C6E0));
            g.fillRect(x, 20, tw, 24);
            g.setColor(Color.DARK_GRAY);
            g.drawRect(x, 20, tw, 24);
            g.setColor(Color.BLACK);
            g.drawString(t, x + 10, 36);
            x += tw + 3;
        }
        g.setColor(Color.WHITE);
        g.fillRect(10, 60, 480, 120);
        g.setColor(new Color(0x2B5EA7));
        g.fillOval(30, 90, 40, 40);
        g.setColor(Color.BLACK);
        g.drawString("Distributions", 200, 120);
        g.dispose();
        return img;
    }

    private Match find(BufferedImage screen, BufferedImage anchor, double factor) throws Exception {
        Path file = Files.createTempFile("anchor-", ".png");
        ImageIO.write(anchor, "png", file.toFile());
        Path use = Math.abs(factor - 1.0) < 0.01 ? file : AnchorScaler.scaled(file, factor);
        Finder finder = new Finder(screen);
        finder.find(new Pattern(use.toString()).similar(0.80));
        return finder.hasNext() ? finder.next() : null;
    }

    @Test
    public void anchorCutAt200PercentMatchesAt100Percent() throws Exception {
        BufferedImage retina = window(2.0);
        BufferedImage normal = window(1.0);
        BufferedImage anchor = retina.getSubimage(2 * 90, 2 * 10, 2 * 76, 2 * 40); // around the "Intransit" tab
        Match plain = find(normal, anchor, 1.0);
        Match scaled = find(normal, anchor, RecordedAnchors.scaleFactorFor(200, 100));
        assertEquals(0.5, RecordedAnchors.scaleFactorFor(200, 100), 1e-9);
        assertTrue(scaled != null, "the scaled anchor must be found at 100%");
        assertTrue(Math.abs(scaled.x - 90) <= 3 && Math.abs(scaled.y - 10) <= 3,
                "found at " + scaled.x + "," + scaled.y + " expected about 90,10");
        // the unscaled anchor is the wrong size, so the factor is what makes the match work
        assertFalse(plain != null && plain.getScore() >= scaled.getScore(), "unscaled should not be better than scaled");
    }

    @Test
    public void anchorCutAt100PercentMatchesAt200Percent() throws Exception {
        BufferedImage retina = window(2.0);
        BufferedImage normal = window(1.0);
        BufferedImage anchor = normal.getSubimage(90, 10, 76, 40);
        Match scaled = find(retina, anchor, RecordedAnchors.scaleFactorFor(100, 200));
        assertTrue(scaled != null, "the scaled anchor must be found at 200%");
        assertTrue(Math.abs(scaled.x - 180) <= 6 && Math.abs(scaled.y - 20) <= 6,
                "found at " + scaled.x + "," + scaled.y + " expected about 180,20");
    }
}
