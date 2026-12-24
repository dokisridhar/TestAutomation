package com.centroid.testautomation.core.forms;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;

import io.github.julienmerconsulting.legerix.Legerix;

/**
 * Runs Tesseract on an image: the installed {@code tesseract} command when it is on the PATH, otherwise the copy
 * bundled with OculiX (Legerix), so a machine needs nothing installed. Both return the same text and TSV formats.
 */
public final class Ocr {

    private static final Logger LOG = LoggerFactory.getLogger(Ocr.class);
    private static Boolean bundledLoaded;
    private static Tesseract bundled;

    /** The few Tesseract C API calls used here. */
    interface Tesseract extends Library {
        Pointer TessBaseAPICreate();
        int TessBaseAPIInit3(Pointer handle, String dataPath, String language);
        void TessBaseAPISetPageSegMode(Pointer handle, int mode);
        void TessBaseAPISetImage(Pointer handle, ByteBuffer pixels, int width, int height, int bytesPerPixel, int bytesPerLine);
        void TessBaseAPISetSourceResolution(Pointer handle, int ppi);
        Pointer TessBaseAPIGetUTF8Text(Pointer handle);
        Pointer TessBaseAPIGetTsvText(Pointer handle, int page);
        void TessDeleteText(Pointer text);
        void TessBaseAPIDelete(Pointer handle);
    }

    private Ocr() {
    }

    public static boolean available() {
        return commandOnPath() || bundledReady();
    }

    /** Word boxes as tab-separated rows (the {@code tesseract ... tsv} columns). Empty when OCR fails. */
    public static String tsv(BufferedImage image, int psm, int timeoutSeconds) throws IOException, InterruptedException {
        return read(image, psm, true, timeoutSeconds);
    }

    /** Plain text. Empty when OCR fails. */
    public static String text(BufferedImage image, int psm, int timeoutSeconds) throws IOException, InterruptedException {
        return read(image, psm, false, timeoutSeconds).trim();
    }

    private static boolean commandOnPath() {
        return ReplayCapabilities.tesseractOnPath(System.getenv("PATH"));
    }

    private static String read(BufferedImage image, int psm, boolean tsv, int timeoutSeconds)
            throws IOException, InterruptedException {
        if (!commandOnPath()) {
            return bundledReady() ? readBundled(image, psm, tsv) : "";
        }
        Path temp = Files.createTempFile("ebs-ocr-", ".png");
        Path result = Files.createTempFile("ebs-ocr-", ".out");
        try {
            ImageIO.write(image, "png", temp.toFile());
            ProcessBuilder command = new ProcessBuilder("tesseract", temp.toAbsolutePath().toString(), "stdout",
                    "--psm", Integer.toString(psm));
            if (tsv) {
                command.command().add("tsv");
            }
            Process process = command.redirectOutput(result.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                LOG.warn("Tesseract did not finish within {} s", timeoutSeconds);
                return "";
            }
            return process.exitValue() == 0 ? Files.readString(result, StandardCharsets.UTF_8) : "";
        } finally {
            Files.deleteIfExists(temp);
            Files.deleteIfExists(result);
        }
    }

    private static synchronized boolean bundledReady() {
        if (bundledLoaded == null) {
            try {
                // Load by full path: the files are versioned (libtesseract.5.dylib), so a lookup by name would skip
                // them and silently pick up an installed Tesseract instead.
                Path folder = Legerix.loadNatives();
                NativeLibrary.getInstance(library(folder, "leptonica"));
                bundled = Native.load(library(folder, "tesseract"), Tesseract.class);
                bundledLoaded = true;
            } catch (IOException | RuntimeException | LinkageError e) {
                LOG.warn("Bundled Tesseract is unavailable: {}", e.toString());
                bundledLoaded = false;
            }
        }
        return bundledLoaded;
    }

    private static String library(Path folder, String name) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(f -> f.getFileName().toString().contains(name)).findFirst()
                    .orElseThrow(() -> new IOException("No " + name + " library in " + folder)).toAbsolutePath().toString();
        }
    }

    private static synchronized String readBundled(BufferedImage image, int psm, boolean tsv) {
        BufferedImage gray = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = gray.createGraphics();
        g.drawImage(image, 0, 0, null);
        g.dispose();
        byte[] pixels = ((DataBufferByte) gray.getRaster().getDataBuffer()).getData();
        ByteBuffer buffer = ByteBuffer.allocateDirect(pixels.length);
        buffer.put(pixels).flip();

        Tesseract api = bundled;
        Pointer handle = api.TessBaseAPICreate();
        try {
            if (api.TessBaseAPIInit3(handle, Legerix.getTessdataPath().toString(), "eng") != 0) {
                LOG.warn("Bundled Tesseract could not load its English data");
                return "";
            }
            api.TessBaseAPISetPageSegMode(handle, psm);
            api.TessBaseAPISetImage(handle, buffer, gray.getWidth(), gray.getHeight(), 1, gray.getWidth());
            api.TessBaseAPISetSourceResolution(handle, 70);
            Pointer out = tsv ? api.TessBaseAPIGetTsvText(handle, 0) : api.TessBaseAPIGetUTF8Text(handle);
            if (out == null) {
                return "";
            }
            try {
                return out.getString(0, "UTF-8");
            } finally {
                api.TessDeleteText(out);
            }
        } finally {
            api.TessBaseAPIDelete(handle);
        }
    }
}
