package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.forms.AnchorScaler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.List;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Unit tests for the anchor resizing and factor parsing used by the scaled-matching fallback. */
public class AnchorScalerTest {

    @TempDir Path tmp;

    @Test
    public void parsesFactorsIgnoringBlanksInvalidDuplicatesAndOne() {
        assertEquals(List.of(0.8, 1.25, 2.0), AnchorScaler.parseFactors(" 0.8, ,x,1.0,1.25,0.8,-1,2.0 "));
        assertTrue(AnchorScaler.parseFactors(null).isEmpty());
    }

    @Test
    public void scaledSizeRoundsAndNeverDropsBelowOnePixel() {
        assertEquals(24, AnchorScaler.scaledSize(20, 1.2));
        assertEquals(1, AnchorScaler.scaledSize(1, 0.1));
    }

    @Test
    public void scaledImageHasExpectedDimensionsAndIsCached() throws Exception {
        Path src = TempFiles.newFile(tmp, "anchor.png").toPath();
        ImageIO.write(new BufferedImage(100, 20, BufferedImage.TYPE_INT_RGB), "png", src.toFile());
        Path scaled = AnchorScaler.scaled(src, 1.5);
        BufferedImage out = ImageIO.read(scaled.toFile());
        assertEquals(150, out.getWidth());
        assertEquals(30, out.getHeight());
        assertEquals(scaled, AnchorScaler.scaled(src, 1.5));
    }
}
