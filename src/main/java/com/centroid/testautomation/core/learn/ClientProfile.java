package com.centroid.testautomation.core.learn;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Properties;

/**
 * What the probe found out about the client that runs Oracle Forms. It is plain facts (versions, vendor,
 * launcher), never credentials or field values. The {@link #fingerprint()} scopes the {@link LearningStore}:
 * a different Java, launcher or OS yields different learned knowledge.
 */
public record ClientProfile(String formsJavaVersion, String formsJavaVendor, String launcher, String os,
                            String testJdkVersion, String jnlpJavaRequest, String jnlpMainClass, String agentVersion) {

    public static final String UNPROFILED = "unprofiled";

    public static ClientProfile unknown() {
        return new ClientProfile("", "", "", "", "", "", "", "");
    }

    /** Java feature version of the Forms client ("1.8.0_351" -> 8, "11.0.2" -> 11); 0 when unknown. */
    public int formsJavaMajor() {
        return majorOf(formsJavaVersion);
    }

    static int majorOf(String version) {
        if (version == null || version.isBlank()) {
            return 0;
        }
        String v = version.trim();
        try {
            if (v.startsWith("1.")) {
                return Integer.parseInt(v.substring(2).split("[._-]")[0]);
            }
            return Integer.parseInt(v.split("[._+-]")[0]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public boolean isKnown() {
        return !formsJavaVersion.isBlank();
    }

    /** Stable id of this client environment, 12 hex characters. */
    public String fingerprint() {
        if (!isKnown()) {
            return UNPROFILED;
        }
        String basis = String.join("|", formsJavaVersion, formsJavaVendor, launcher, os, jnlpJavaRequest, jnlpMainClass);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(basis.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Values here override what is known, fields that are blank in {@code newer} keep the current value. */
    public ClientProfile merge(ClientProfile newer) {
        return new ClientProfile(pick(newer.formsJavaVersion, formsJavaVersion), pick(newer.formsJavaVendor, formsJavaVendor),
                pick(newer.launcher, launcher), pick(newer.os, os), pick(newer.testJdkVersion, testJdkVersion),
                pick(newer.jnlpJavaRequest, jnlpJavaRequest), pick(newer.jnlpMainClass, jnlpMainClass),
                pick(newer.agentVersion, agentVersion));
    }

    private static String pick(String preferred, String fallback) {
        return preferred == null || preferred.isBlank() ? fallback : preferred;
    }

    public void save(Path file) throws IOException {
        Properties p = new Properties();
        p.setProperty("fingerprint", fingerprint());
        p.setProperty("forms.java.version", formsJavaVersion);
        p.setProperty("forms.java.vendor", formsJavaVendor);
        p.setProperty("forms.launcher", launcher);
        p.setProperty("os", os);
        p.setProperty("test.jdk.version", testJdkVersion);
        p.setProperty("jnlp.java.request", jnlpJavaRequest);
        p.setProperty("jnlp.main.class", jnlpMainClass);
        p.setProperty("agent.version", agentVersion);
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "profile", ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            p.store(out, "Auto-discovered client profile - do not edit, do not commit");
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    public static Optional<ClientProfile> load(Path file) {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        } catch (IOException e) {
            return Optional.empty();
        }
        return Optional.of(new ClientProfile(p.getProperty("forms.java.version", ""), p.getProperty("forms.java.vendor", ""),
                p.getProperty("forms.launcher", ""), p.getProperty("os", ""), p.getProperty("test.jdk.version", ""),
                p.getProperty("jnlp.java.request", ""), p.getProperty("jnlp.main.class", ""),
                p.getProperty("agent.version", "")));
    }
}
