package com.centroid.testautomation.core.learn;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.centroid.testautomation.core.learn.LearnedEntry.State;

/**
 * Process-wide access to the learning store, the client profile and the change journal (AGENTS.md rule 12).
 * Locations: {@code .ta-profile/} under the working directory (override with {@code -Dta.profile.dir}), journal
 * under {@code target/run/}. Anything learned goes through {@link #learn} so it is journaled and logged.
 */
public final class Learned {

    private static final Logger LOG = LoggerFactory.getLogger(Learned.class);

    public static final String CAT_COMPONENT = "component-class";
    public static final String CAT_JVM = "jvm";

    private static ClientProfile profile;
    private static LearningStore store;
    private static ChangeJournal journal;

    private Learned() {
    }

    /** The base derived-data folder ({@code .ta-profile/}); holds trash and report history. */
    public static Path baseDir() {
        Path base = Path.of(System.getProperty("ta.profile.dir", ".ta-profile"));
        LegacyLayout.migrate(base);
        return base;
    }

    /**
     * Where learned knowledge for the selected application lives. {@code ebs} keeps the base folder (so what was
     * learned before applications existed is still used); every other application gets {@code apps/<id>/}.
     */
    public static Path profileDir() {
        String id = com.centroid.testautomation.core.config.ConfigManager.getInstance().appId();
        Path base = baseDir();
        return com.centroid.testautomation.core.config.AppProfile.DEFAULT_ID.equals(id) ? base : base.resolve("apps").resolve(id);
    }

    public static synchronized ClientProfile profile() {
        if (profile == null) {
            profile = ClientProfile.load(profileDir().resolve("profile.properties")).orElse(ClientProfile.unknown());
        }
        return profile;
    }

    public static synchronized LearningStore store() {
        if (store == null) {
            store = new LearningStore(profileDir().resolve("learned.properties"), profile().fingerprint());
        }
        return store;
    }

    public static synchronized ChangeJournal journal() {
        if (journal == null) {
            journal = new ChangeJournal(Path.of(System.getProperty("ta.run.dir", "target/run"), "changes.txt"));
        }
        return journal;
    }

    /** Remembers what the last discovery survey saw, so the GUI can show it after a restart. No field values. */
    public static synchronized void saveDiscovery(int windows, int components, int surveys) {
        java.util.Properties p = new java.util.Properties();
        p.setProperty("at", java.time.LocalDateTime.now().withNano(0).toString());
        p.setProperty("windows", Integer.toString(windows));
        p.setProperty("components", Integer.toString(components));
        p.setProperty("surveys", Integer.toString(surveys));
        p.setProperty("learned.entries", Integer.toString(store().view().size()));
        try {
            java.nio.file.Files.createDirectories(profileDir());
            try (java.io.OutputStream out = java.nio.file.Files.newOutputStream(profileDir().resolve("last-discovery.properties"))) {
                p.store(out, "Last discovery survey");
            }
        } catch (java.io.IOException e) {
            LOG.warn("Cannot save discovery summary: {}", e.getMessage());
        }
    }

    /** The last discovery summary; values are empty if none was recorded. */
    public static synchronized java.util.Map<String, String> discovery() {
        java.util.Properties p = new java.util.Properties();
        java.nio.file.Path f = profileDir().resolve("last-discovery.properties");
        if (java.nio.file.Files.isRegularFile(f)) {
            try (java.io.InputStream in = java.nio.file.Files.newInputStream(f)) {
                p.load(in);
            } catch (java.io.IOException e) {
                LOG.warn("Cannot read discovery summary: {}", e.getMessage());
            }
        }
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        for (String k : List.of("at", "windows", "components", "surveys", "learned.entries")) {
            out.put(k, p.getProperty(k, ""));
        }
        return out;
    }

    /** Forgets cached instances (after the profile changed, or in tests). */
    public static synchronized void reset() {
        profile = null;
        store = null;
        journal = null;
    }

    /** Saves a new profile, which switches the store to the new fingerprint. */
    public static synchronized void adopt(ClientProfile newer) {
        ClientProfile merged = profile().merge(newer);
        try {
            merged.save(profileDir().resolve("profile.properties"));
        } catch (java.io.IOException e) {
            LOG.warn("Cannot save client profile: {}", e.getMessage());
        }
        boolean fingerprintChanged = !merged.fingerprint().equals(profile().fingerprint());
        profile = merged;
        if (fingerprintChanged) {
            store = null;
            LOG.info("Client environment changed (fingerprint {}); learned knowledge for it starts fresh", merged.fingerprint());
        }
    }

    /**
     * Records something learned. Returns true when it changes behaviour, in which case it is also journaled so the
     * orchestrator can rerun a failed scenario once.
     */
    public static boolean learn(String category, String key, String value, State state) {
        boolean changed = store().record(category, key, value, state);
        if (changed) {
            String id = category + "|" + key + "=" + value;
            journal().note(id);
            LOG.info("Learned [{}] {} -> {} ({})", category, key, value, state);
        }
        return changed;
    }

    /** Value learned for this key, unless it was marked suspect. */
    public static Optional<String> known(String category, String key) {
        return store().usable(category, key);
    }

    /** Extra JVM flags for the Forms client, learned for this environment (empty until something was learned). */
    public static List<String> formsJvmFlags() {
        return known(CAT_JVM, "forms.jvm.flags").map(v -> List.of(v.trim().split("\\s+"))).orElse(List.of());
    }
}
