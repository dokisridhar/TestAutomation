package com.centroid.testautomation.core.report;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

public class ReportTest {

    @TempDir Path tmp;

    @Test
    public void secretMaskerMasksRegisteredValues() {
        SecretMasker.register("S3cretPass!");
        assertEquals("login user=SYSADMIN pass=******",
                SecretMasker.mask("login user=SYSADMIN pass=S3cretPass!"));
        assertTrue(SecretMasker.isSecretKey("ebs.password"));
        assertTrue(SecretMasker.isSecretKey("api.token"));
        assertFalse(SecretMasker.isSecretKey("ebs.username"));
    }

    @Test
    public void auditHighlightDrawsRedBorderWithinImageBounds() {
        BufferedImage img = new BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB);
        AuditScreenshotManager.highlight(img, new Rectangle(10, 15, 30, 20));
        int topEdgeRgb = img.getRGB(15, 15) & 0xFFFFFF;
        assertEquals(0xE60000, topEdgeRgb);
    }

    @Test
    public void modernHtmlReportExternalizesImagesAndCopiesStylesheet() throws Exception {
        BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        String b64 = Base64.getEncoder().encodeToString(baos.toByteArray());

        String json = "[{\"name\":\"Sample Feature\",\"elements\":[{\"name\":\"Sample Scenario\",\"steps\":[{"
                + "\"keyword\":\"Given \",\"name\":\"step\",\"result\":{\"status\":\"passed\",\"duration\":1000000},"
                + "\"embeddings\":[{\"mime_type\":\"image/png\",\"name\":\"001 before click\",\"data\":\"" + b64 + "\"}]"
                + "}]}]}]";

        Path dir = TempFiles.newFolder(tmp, "report").toPath();
        Path inputJson = dir.resolve("cucumber.json");
        Path outputHtml = dir.resolve("index.html");
        Files.writeString(inputJson, json, StandardCharsets.UTF_8);

        boolean hasFailures = ModernHtmlReportGenerator.generate(inputJson, outputHtml, "Test Project");
        assertFalse(hasFailures);
        assertTrue(Files.isRegularFile(outputHtml));
        assertTrue(Files.isRegularFile(dir.resolve("report.css")));
        assertTrue(Files.isRegularFile(dir.resolve("images/001_001_before_click.png")));

        String html = Files.readString(outputHtml, StandardCharsets.UTF_8);
        assertTrue(html.contains("./report.css"));
        assertFalse(html.contains("cdn.tailwindcss.com"));
        assertFalse(html.contains(b64));
    }

    @Test
    public void ebsMarkersBecomeStepAndScenarioFieldsAndAreRemovedFromEmbeddings() throws Exception {
        String skipped = Base64.getEncoder().encodeToString(
                "{\"skipped\":true,\"reason\":\"FRM-40350\"}".getBytes(StandardCharsets.UTF_8));
        String summary = Base64.getEncoder().encodeToString(
                ("{\"items\":[{\"item\":\"A1\",\"result\":\"NO_DATA\",\"detail\":\"FRM-40350\","
                        + "\"params\":{\"Organizations\":\"m1\"},\"skippedSteps\":2}],\"findings\":[]}")
                        .getBytes(StandardCharsets.UTF_8));
        String json = "[{\"name\":\"F\",\"elements\":[{\"name\":\"S\",\"steps\":[{\"keyword\":\"And \","
                + "\"name\":\"click\",\"result\":{\"status\":\"passed\",\"duration\":1},\"embeddings\":[{"
                + "\"mime_type\":\"application/x-ebs-step\",\"name\":\"ebs-step\",\"data\":\"" + skipped + "\"}]}],"
                + "\"after\":[{\"result\":{\"status\":\"passed\",\"duration\":1},\"embeddings\":[{"
                + "\"mime_type\":\"application/x-ebs-summary\",\"name\":\"ebs-summary\",\"data\":\"" + summary + "\"}]}]}]}]";
        Path dir = TempFiles.newFolder(tmp, "markers").toPath();
        Files.writeString(dir.resolve("cucumber.json"), json, StandardCharsets.UTF_8);
        ModernHtmlReportGenerator.generate(dir.resolve("cucumber.json"), dir.resolve("index.html"), "P");
        String html = Files.readString(dir.resolve("index.html"), StandardCharsets.UTF_8);
        Files.writeString(Path.of("/tmp/sample-report.html"), html);
        html = html.replaceAll("\\s+", "");
        assertTrue(html.contains("\"ebs_step\":{\"skipped\":true"), html);
        assertTrue(html.contains("\"ebs_summary\":{\"items\""), html);
        assertFalse(html.contains("application/x-ebs"), "markers must not stay as attachments");
    }
}
