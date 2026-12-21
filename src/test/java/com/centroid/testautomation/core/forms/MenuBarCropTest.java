package com.centroid.testautomation.core.forms;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class MenuBarCropTest {

    /** Builds a strip with one 20px-wide "word" per item, 2px apart inside a word, 14px between words. */
    private static BufferedImage strip(int items) {
        BufferedImage img = new BufferedImage(items * 34 + 10, 16, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, img.getWidth(), 16);
        g.setColor(Color.BLACK);
        for (int i = 0; i < items; i++) {
            int x = 2 + i * 34;
            g.fillRect(x, 3, 8, 10);
            g.fillRect(x + 10, 3, 8, 10);
        }
        g.dispose();
        return img;
    }

    @Test
    void keepsOnlyLeadingItems() {
        BufferedImage cropped = MenuBarCrop.leadingItems(strip(7), 3);
        assertEquals(2 + 2 * 34 + 17 + 3, cropped.getWidth());
    }

    @Test
    void returnsWholeImageWhenFewerItems() {
        BufferedImage s = strip(2);
        assertSame(s, MenuBarCrop.leadingItems(s, 3));
    }
}
