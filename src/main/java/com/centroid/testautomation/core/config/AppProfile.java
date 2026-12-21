package com.centroid.testautomation.core.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The application under test, for example Oracle EBS or Oracle Fusion. Chosen with {@code app.id}
 * (default {@code ebs}); the details come from {@code apps/<id>.properties} on the classpath and the id must be
 * listed in {@code apps/apps.txt}. Framework code asks the profile for names and tiers and never hardcodes an app.
 */
public record AppProfile(String id, String displayName, String tag, Set<String> tiers) {

    public static final String DEFAULT_ID = "ebs";
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,30}");

    public static boolean isValidId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    /**
     * True when a feature or scenario with these tags belongs to this application: it carries this application's
     * tag, or it carries no application tag at all and this is the default application (features written before
     * applications were tagged).
     */
    public boolean owns(java.util.Collection<String> featureTags) {
        if (featureTags.contains(tag)) {
            return true;
        }
        if (!DEFAULT_ID.equals(id)) {
            return false;
        }
        return available().stream().map(a -> load(a).tag()).noneMatch(featureTags::contains);
    }

    public boolean hasTier(String tier) {
        return tiers.contains(tier.toLowerCase(Locale.ROOT));
    }

    /** The profile for the configured {@code app.id}. */
    public static AppProfile current() {
        return load(ConfigManager.getInstance().appId());
    }

    /** Ids listed in {@code apps/apps.txt}, in file order. */
    public static List<String> available() {
        List<String> ids = new ArrayList<>();
        try (InputStream in = open("apps/apps.txt")) {
            if (in != null) {
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                    String id = line.trim();
                    if (isValidId(id) && !ids.contains(id)) {
                        ids.add(id);
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read apps/apps.txt", e);
        }
        return ids;
    }

    public static AppProfile load(String id) {
        if (!isValidId(id) || !available().contains(id)) {
            throw new IllegalStateException("Unknown application '" + id + "'. Available: " + available()
                    + ". Add apps/" + id + ".properties and list it in apps/apps.txt.");
        }
        Properties p = new Properties();
        try (InputStream in = open("apps/" + id + ".properties")) {
            if (in == null) {
                throw new IllegalStateException("Missing application profile apps/" + id + ".properties");
            }
            p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read application profile " + id, e);
        }
        Set<String> tiers = new LinkedHashSet<>();
        Arrays.stream(p.getProperty("tiers", "web").split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .forEach(t -> tiers.add(t.toLowerCase(Locale.ROOT)));
        String tag = p.getProperty("tag", Character.toUpperCase(id.charAt(0)) + id.substring(1)).trim();
        return new AppProfile(id, p.getProperty("display.name", id).trim(), tag.startsWith("@") ? tag : "@" + tag, Set.copyOf(tiers));
    }

    private static InputStream open(String resource) {
        return AppProfile.class.getClassLoader().getResourceAsStream(resource);
    }
}
