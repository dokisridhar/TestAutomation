package com.centroid.testautomation.core.config;

import com.centroid.testautomation.core.report.SecretMasker;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Thread-safe singleton for framework configuration.
 *
 * <p>Resolution order (highest first): JVM system property, environment variable
 * ({@code app.fusion.password -> APP_FUSION_PASSWORD}; the legacy {@code EBS_PASSWORD} still works for {@code ebs}), {@code config.local.properties} (git-ignored),
 * {@code config-<env>.properties} (selected with {@code -Denv=}), {@code config.properties}.
 */
public final class ConfigManager {

    private static final Logger LOG = LoggerFactory.getLogger(ConfigManager.class);
    private static final String BASE_FILE = "config.properties";
    private static final String LOCAL_FILE = "config.local.properties";
    private static final List<String> CONNECTION_KEYS = List.of("base.url", "username", "password");

    private static volatile ConfigManager instance;

    private final Properties fileProperties = new Properties();
    private final Map<String, String> environment;
    private final String environmentName;

    private ConfigManager(Map<String, String> environment) {
        this.environment = environment;
        this.environmentName = System.getProperty("env", environment.getOrDefault("EBS_ENV", "")).trim();

        List<String> loaded = new ArrayList<>();
        loadInto(BASE_FILE, true, loaded);
        if (!environmentName.isEmpty()) {
            loadInto("config-" + environmentName + ".properties", true, loaded);
        }
        loadInto(LOCAL_FILE, false, loaded);
        loadLocalFileFromWorkingDirectory(loaded);

        LOG.info("Configuration loaded from {} (env profile: {})", loaded,
                environmentName.isEmpty() ? "<none>" : environmentName);
        registerSecrets();
    }

    public static ConfigManager getInstance() {
        ConfigManager local = instance;
        if (local == null) {
            synchronized (ConfigManager.class) {
                local = instance;
                if (local == null) {
                    local = new ConfigManager(System.getenv());
                    instance = local;
                }
            }
        }
        return local;
    }

    /** Re-reads configuration (useful after changing system properties in a self-test). */
    public static synchronized void reload() {
        instance = null;
    }

    public String environmentName() {
        return environmentName;
    }

    /** The application under test (for example {@code ebs} or {@code fusion}), from {@code app.id}; default {@code ebs}. */
    public String appId() {
        String id = rawFind("app.id").orElse(AppProfile.DEFAULT_ID).toLowerCase(Locale.ROOT);
        if (!AppProfile.isValidId(id)) {
            throw new IllegalStateException("Invalid app.id '" + id + "': use lower-case letters, digits and '-'.");
        }
        return id;
    }

    /**
     * Looks a key up by source priority (system property, environment variable, files). The connection keys
     * {@code app.base.url}, {@code app.username} and {@code app.password} resolve per application:
     * {@code app.<id>.<name>}, then {@code app.<name>}, then (only for {@code ebs}) the legacy {@code ebs.<name>}.
     * Another application never falls back to the EBS credentials.
     */
    public Optional<String> find(String key) {
        List<String> candidates = candidates(key);
        for (int source = 0; source < 3; source++) {
            for (String candidate : candidates) {
                Optional<String> value = fromSource(source, candidate);
                if (value.isPresent()) {
                    return value;
                }
            }
        }
        return Optional.empty();
    }

    private Optional<String> rawFind(String key) {
        for (int source = 0; source < 3; source++) {
            Optional<String> value = fromSource(source, key);
            if (value.isPresent()) {
                return value;
            }
        }
        return Optional.empty();
    }

    private Optional<String> fromSource(int source, String key) {
        String value = switch (source) {
            case 0 -> System.getProperty(key);
            case 1 -> environment.get(toEnvName(key));
            default -> fileProperties.getProperty(key);
        };
        return isSet(value) ? Optional.of(value.trim()) : Optional.empty();
    }

    private List<String> candidates(String key) {
        if (!key.startsWith("app.")) {
            // any plain key may be overridden for one application as app.<id>.<key>, which wins over the shared value
            return List.of("app." + appId() + "." + key, key);
        }
        String name = key.substring("app.".length());
        if (!CONNECTION_KEYS.contains(name)) {
            return List.of(key);
        }
        String id = appId();
        List<String> list = new ArrayList<>(List.of("app." + id + "." + name, key));
        if (AppProfile.DEFAULT_ID.equals(id)) {
            list.add("ebs." + name);
        }
        return list;
    }

    /** Renames legacy {@code ebs.<name>} entries to {@code app.ebs.<name>} unless the new key is already present. */
    private static Properties migrateLegacy(Properties props) {
        Properties out = new Properties();
        out.putAll(props);
        for (String name : CONNECTION_KEYS) {
            String legacy = "ebs." + name;
            String current = "app.ebs." + name;
            if (out.containsKey(legacy)) {
                Object value = out.remove(legacy);
                out.putIfAbsent(current, value);
            }
        }
        return out;
    }

    public String get(String key, String defaultValue) {
        return find(key).orElse(defaultValue);
    }

    public String getRequired(String key) {
        return find(key).orElseThrow(() -> new IllegalStateException(
                "Missing required configuration '" + key + "'. Set it via -D" + key + "=..., environment variable "
                        + toEnvName(key) + ", or src/test/resources/" + LOCAL_FILE
                        + " (copy config.local.properties.example)."));
    }

    public int getInt(String key, int defaultValue) {
        return find(key).map(v -> parse(key, v, Integer::parseInt)).orElse(defaultValue);
    }

    public double getDouble(String key, double defaultValue) {
        return find(key).map(v -> parse(key, v, Double::parseDouble)).orElse(defaultValue);
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        return find(key).map(v -> Boolean.parseBoolean(v.trim())).orElse(defaultValue);
    }

    public List<String> getList(String key) {
        return find(key)
                .map(v -> List.of(v.split(",")).stream().map(String::trim).filter(s -> !s.isEmpty()).toList())
                .orElse(Collections.emptyList());
    }

    public Path getPath(String key, String defaultValue) {
        return Paths.get(get(key, defaultValue)).toAbsolutePath().normalize();
    }

    static String toEnvName(String key) {
        return key.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
    }

    private void registerSecrets() {
        for (String key : fileProperties.stringPropertyNames()) {
            if (SecretMasker.isSecretKey(key)) {
                find(key).ifPresent(SecretMasker::register);
            }
        }
        find("app.password").ifPresent(SecretMasker::register);
    }

    private void loadInto(String resource, boolean warnIfMissing, List<String> loaded) {
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                if (warnIfMissing) {
                    LOG.warn("Configuration resource '{}' not found on classpath", resource);
                }
                return;
            }
            Properties props = new Properties();
            props.load(in);
            fileProperties.putAll(migrateLegacy(props));
            loaded.add("classpath:" + resource);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read configuration resource " + resource, e);
        }
    }

    private void loadLocalFileFromWorkingDirectory(List<String> loaded) {
        Path local = Paths.get(LOCAL_FILE);
        if (!Files.isRegularFile(local)) {
            return;
        }
        try (InputStream in = Files.newInputStream(local)) {
            Properties props = new Properties();
            props.load(in);
            fileProperties.putAll(migrateLegacy(props));
            loaded.add(local.toAbsolutePath().toString());
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read " + local.toAbsolutePath(), e);
        }
    }

    private static boolean isSet(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static <T> T parse(String key, String value, java.util.function.Function<String, T> parser) {
        try {
            return parser.apply(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Configuration '" + key + "' has invalid numeric value '" + value + "'", e);
        }
    }
}
