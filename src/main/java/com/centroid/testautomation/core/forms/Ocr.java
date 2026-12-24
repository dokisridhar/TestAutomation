package com.centroid.testautomation.core.forms;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * Runs Tesseract on an image with the copy bundled with OculiX (Legerix), so a machine needs no Tesseract installed.
 * An installed {@code tesseract} command is never used.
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
        return bundledReady();
    }

    /** Word boxes as tab-separated rows (Tesseract's TSV columns). Empty when OCR fails. */
    public static String tsv(BufferedImage image, int psm) {
        return read(image, psm, true);
    }

    /** Plain text. Empty when OCR fails. */
    public static String text(BufferedImage image, int psm) {
        return read(image, psm, false).trim();
    }

    private static String read(BufferedImage image, int psm, boolean tsv) {
        return bundledReady() ? readBundled(image, psm, tsv) : "";
    }

    private static synchronized boolean bundledReady() {
        if (bundledLoaded == null) {
            try {
                // Load by full path: the files are versioned (libtesseract.5.dylib), so a lookup by name would skip
                // them and could silently pick up a system Tesseract instead.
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
