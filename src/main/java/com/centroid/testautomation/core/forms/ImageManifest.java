package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Per-image metadata from {@code images/forms/<app>/manifest.properties}: similarity overrides and the
 * resolution/scale/OS each anchor was captured at. Warns when the current display differs.
 */
public final class ImageManifest {

    private static final Logger LOG = LoggerFactory.getLogger(ImageManifest.class);
    /**
     * Classpath folder holding the Forms anchors of the selected application: {@code forms.images.root} when set,
     * otherwise {@code images/forms/<app.id>}.
     */
    public static String imagesRoot() {
        String configured = ConfigManager.getInstance().get("forms.images.root", "").trim();
        return configured.isEmpty() ? "images/forms/" + ConfigManager.getInstance().appId() : configured;
    }

    public static final String MANIFEST_FILE = "manifest.properties";

    private static volatile ImageManifest instance;

    private final Properties props = new Properties();
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    private ImageManifest(String imagesRoot) {
        String resource = imagesRoot + "/" + MANIFEST_FILE;
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            if (in != null) {
                props.load(in);
            } else {
                LOG.warn("Image manifest '{}' not found; using default similarity for all anchors", resource);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read image manifest " + resource, e);
        }
    }

    public static ImageManifest getInstance() {
        ImageManifest local = instance;
        if (local == null) {
            synchronized (ImageManifest.class) {
                local = instance;
                if (local == null) {
                    local = new ImageManifest(imagesRoot());
                    instance = local;
                }
            }
        }
        return local;
    }

    /** @param image path relative to the images root, e.g. {@code login/forms_window_anchor.png} */
    public double similarity(String image) {
        return attribute(image, "similarity").map(Double::parseDouble)
                .orElseGet(() -> ConfigManager.getInstance().getDouble("forms.default.similarity", 0.85));
    }

    public Optional<String> attribute(String image, String attribute) {
        return Optional.ofNullable(props.getProperty(image + "." + attribute)).map(String::trim).filter(s -> !s.isEmpty());
    }

    /** Logs a one-time warning if the anchor was captured at a different display scale than the current one. */
    public void warnIfCaptureMismatch(String image) {
        if (!warned.add(image)) {
            return;
        }
        double current = currentDisplayScalePercent();
        attribute(image, "scale").map(Double::parseDouble).ifPresent(captured -> {
            if (Math.abs(captured - current) > 0.5) {
                LOG.warn("Anchor '{}' was captured at {}% scaling but the display is at {}%. Matching may fail - "
                        + "lock scaling to 100% or re-capture.", image, Math.round(captured), Math.round(current));
            }
        });
        if (attribute(image, "scale").isEmpty()) {
            LOG.warn("Anchor '{}' has no capture metadata in {}. Record it with 'desktop-helper crop'.", image, MANIFEST_FILE);
        }
    }

    public static double currentDisplayScalePercent() {
        if (GraphicsEnvironment.isHeadless()) {
            return 100.0;
        }
        try {
            return GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice()
                    .getDefaultConfiguration().getDefaultTransform().getScaleX() * 100.0;
        } catch (RuntimeException e) {
            return 100.0;
        }
    }

    /**
     * Inserts or replaces the metadata block for {@code image} in the manifest file on disk,
     * preserving comments and other entries.
     */
    public static void record(Path manifestFile, String image, Map<String, String> attributes) {
        try {
            List<String> lines = Files.exists(manifestFile)
                    ? new ArrayList<>(Files.readAllLines(manifestFile, StandardCharsets.UTF_8))
                    : new ArrayList<>();
            String prefix = image + ".";
            lines.removeIf(line -> line.startsWith(prefix));
            while (!lines.isEmpty() && lines.get(lines.size() - 1).isBlank()) {
                lines.remove(lines.size() - 1);
            }
            lines.add("");
            for (Map.Entry<String, String> e : new LinkedHashMap<>(attributes).entrySet()) {
                lines.add(prefix + e.getKey() + "=" + e.getValue().replace("\n", " "));
            }
            Files.createDirectories(manifestFile.getParent());
            Files.write(manifestFile, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot update manifest " + manifestFile, e);
        }
    }
}
