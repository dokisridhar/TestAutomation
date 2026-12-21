package com.centroid.testautomation.core.web;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.Waits;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.chromium.ChromiumOptions;
import org.openqa.selenium.edge.EdgeDriver;
import org.openqa.selenium.edge.EdgeOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * WebDriver factory and lifecycle manager (one driver per thread).
 *
 * <p>Chrome/Edge are configured to save {@code .jnlp} files silently into {@code downloads.dir}:
 * no "Save as" prompt, no "This type of file can harm your computer" hold.
 */
public final class DriverManager {

    private static final Logger LOG = LoggerFactory.getLogger(DriverManager.class);
    private static final ThreadLocal<WebDriver> DRIVER = new ThreadLocal<>();
    private static final List<String> PARTIAL_DOWNLOAD_SUFFIXES = List.of(".crdownload", ".tmp", ".partial");

    /** Every driver this JVM created, so a shutdown hook can stop them (the ThreadLocal is not visible there). */
    private static final Set<WebDriver> ALL_DRIVERS = ConcurrentHashMap.newKeySet();
    /** Drivers attached to a browser that was already open; their browser is never closed by the framework. */
    private static final Set<WebDriver> ATTACHED = ConcurrentHashMap.newKeySet();
    private static volatile boolean shutdownHookRegistered;

    private DriverManager() {
    }

    /** {@code reuse.oaf.session}: keep the browser (and its login) open between scenarios. */
    public static boolean reuseEnabled() {
        return ConfigManager.getInstance().getBoolean("reuse.oaf.session", true);
    }

    /**
     * End-of-scenario release: quits the browser unless session reuse is on. Use {@link #quitDriver()}
     * to force a clean slate (e.g. after a failure).
     */
    public static void releaseDriver() {
        if (reuseEnabled() && DRIVER.get() != null) {
            LOG.info("reuse.oaf.session=true - keeping the browser open for the next scenario");
            return;
        }
        quitDriver();
    }

    /**
     * Brings the browser tab/window showing the configured application instance ({@code app.base.url} origin) to the
     * front. Returns {@code false} when no open tab belongs to that instance.
     */
    public static boolean selectInstanceWindow(WebDriver driver) {
        Optional<String> origin = configuredOrigin();
        if (origin.isEmpty()) {
            return false;
        }
        try {
            String current = driver.getWindowHandle();
            List<String> handles = new java.util.ArrayList<>(driver.getWindowHandles());
            handles.remove(current);
            handles.add(0, current);
            for (String handle : handles) {
                driver.switchTo().window(handle);
                String url = driver.getCurrentUrl();
                if (url != null && url.regionMatches(true, 0, origin.get(), 0, origin.get().length())) {
                    LOG.info("Reusing open browser window for {} ({})", origin.get(), url);
                    return true;
                }
            }
            driver.switchTo().window(current);
        } catch (WebDriverException e) {
            LOG.debug("Could not inspect open browser windows: {}", e.getMessage());
        }
        return false;
    }

    public static WebDriver getDriver() {
        WebDriver driver = DRIVER.get();
        if (driver == null) {
            driver = createDriver();
            DRIVER.set(driver);
        }
        return driver;
    }

    public static boolean hasActiveDriver() {
        return DRIVER.get() != null;
    }

    public static Optional<WebDriver> activeDriver() {
        return Optional.ofNullable(DRIVER.get());
    }

    public static void quitDriver() {
        WebDriver driver = DRIVER.get();
        if (driver == null) {
            return;
        }
        if (ATTACHED.contains(driver)) {
            // The user's own browser: detach, never close it.
            LOG.info("Detaching from the attached browser (left open)");
            DRIVER.remove();
            return;
        }
        try {
            ALL_DRIVERS.remove(driver);
            driver.quit();
        } catch (RuntimeException e) {
            LOG.warn("Error while quitting WebDriver: {}", e.getMessage());
        } finally {
            DRIVER.remove();
        }
    }

    public static Path downloadDirectory() {
        Path dir = ConfigManager.getInstance().getPath("downloads.dir", "target/downloads");
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create download directory " + dir, e);
        }
        return dir;
    }

    /** Deletes stale launcher files so a fresh (non-expired ICX ticket) JNLP is always used. */
    public static void purgeJnlpDownloads() {
        Path dir = downloadDirectory();
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(DriverManager::isJnlpOrPartial).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    LOG.warn("Could not delete stale download {}: {}", p, e.getMessage());
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot list download directory " + dir, e);
        }
    }

    /**
     * Waits for a complete {@code .jnlp} file modified after {@code since}.
     * A file counts as complete when no partial-download files remain and its size is stable across two polls.
     */
    public static Path waitForJnlpDownload(Instant since, Duration timeout) {
        Path dir = downloadDirectory();
        AtomicReference<Path> lastCandidate = new AtomicReference<>();
        AtomicLong lastSize = new AtomicLong(-1);

        Path jnlp = Waits.until("JNLP download in " + dir + " within " + timeout.toSeconds() + "s",
                timeout, Duration.ofMillis(500), () -> pollJnlpDownload(dir, since, lastCandidate, lastSize).orElse(null));
        LOG.info("JNLP downloaded: {}", jnlp);
        return jnlp;
    }

    /** Non-blocking single poll for a stable, completed {@code .jnlp} file in {@code downloads.dir}. */
    public static Optional<Path> pollJnlpDownload(Instant since) {
        Path dir = downloadDirectory();
        if (hasPartialDownloads(dir)) {
            return Optional.empty();
        }
        Optional<Path> newest = newestJnlpSince(dir, since);
        return newest.filter(p -> sizeOf(p) > 0);
    }

    private static Optional<Path> pollJnlpDownload(
            Path dir, Instant since, AtomicReference<Path> lastCandidate, AtomicLong lastSize) {
        if (hasPartialDownloads(dir)) {
            return Optional.empty();
        }
        Optional<Path> newest = newestJnlpSince(dir, since);
        if (newest.isEmpty()) {
            return Optional.empty();
        }
        long size = sizeOf(newest.get());
        boolean stable = newest.get().equals(lastCandidate.get()) && size > 0 && size == lastSize.get();
        lastCandidate.set(newest.get());
        lastSize.set(size);
        return stable ? newest : Optional.empty();
    }

    private static WebDriver createDriver() {
        WebDriver driver = tryAttach();
        if (driver == null) {
            driver = launchDriver();
        }
        if (!ATTACHED.contains(driver)) {
            ALL_DRIVERS.add(driver);
            registerShutdownHook();
        }
        return driver;
    }

    /**
     * {@code reuse.oaf.debugger.address} (e.g. {@code localhost:9222}): attaches to a Chrome/Edge that is already
     * open with {@code --remote-debugging-port}, so the run reuses its tabs and login.
     * Returns {@code null} when not configured or nothing is listening there.
     */
    private static WebDriver tryAttach() {
        ConfigManager config = ConfigManager.getInstance();
        String address = config.get("reuse.oaf.debugger.address", "").trim();
        if (address.isEmpty()) {
            return null;
        }
        if (!isListening(address)) {
            LOG.info("No browser is listening on {} - starting a new one. To reuse a browser next time, start it with "
                    + "--remote-debugging-port={}", address, address.substring(address.lastIndexOf(':') + 1));
            return null;
        }
        String browser = config.get("browser", "chrome").toLowerCase(Locale.ROOT);
        try {
            WebDriver driver;
            if (browser.equals("edge")) {
                EdgeOptions options = new EdgeOptions();
                options.setExperimentalOption("debuggerAddress", address);
                driver = new EdgeDriver(options);
            } else {
                ChromeOptions options = new ChromeOptions();
                options.setExperimentalOption("debuggerAddress", address);
                driver = new ChromeDriver(options);
            }
            ATTACHED.add(driver);
            driver.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(config.getInt("web.pageload.timeout.seconds", 60)));
            applyDownloadDirectory(driver);
            LOG.info("Attached to the already-open {} on {}", browser, address);
            return driver;
        } catch (WebDriverException e) {
            LOG.warn("Could not attach to the browser on {} ({}); starting a new one", address, firstLine(e.getMessage()));
            return null;
        }
    }

    /** An attached browser keeps its own prefs, so point JNLP downloads at {@code downloads.dir} through CDP. */
    private static void applyDownloadDirectory(WebDriver driver) {
        try {
            ((org.openqa.selenium.chromium.ChromiumDriver) driver).executeCdpCommand("Browser.setDownloadBehavior",
                    Map.of("behavior", "allow", "downloadPath", downloadDirectory().toAbsolutePath().toString()));
        } catch (RuntimeException e) {
            LOG.warn("Could not set the download directory on the attached browser: {}", firstLine(e.getMessage()));
        }
    }

    private static boolean isListening(String address) {
        int colon = address.lastIndexOf(':');
        if (colon < 0) {
            return false;
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address.substring(0, colon), Integer.parseInt(address.substring(colon + 1))), 1000);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static String firstLine(String message) {
        return message == null ? "" : message.lines().findFirst().orElse("");
    }

    private static synchronized void registerShutdownHook() {
        if (shutdownHookRegistered) {
            return;
        }
        shutdownHookRegistered = true;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (WebDriver d : ALL_DRIVERS) {
                try {
                    d.quit();
                } catch (RuntimeException e) {
                    LOG.debug("Shutdown: could not quit WebDriver: {}", e.getMessage());
                }
            }
        }, "webdriver-shutdown"));
    }

    private static WebDriver launchDriver() {
        ConfigManager config = ConfigManager.getInstance();
        String browser = config.get("browser", "chrome").toLowerCase(Locale.ROOT);
        boolean headless = config.getBoolean("browser.headless", false);
        boolean acceptInsecureCerts = config.getBoolean("browser.accept.insecure.certs", true);
        Path downloads = downloadDirectory();

        WebDriver driver = switch (browser) {
            case "chrome" -> new ChromeDriver(configure(new ChromeOptions(), downloads, headless, acceptInsecureCerts));
            case "edge" -> new EdgeDriver(configure(new EdgeOptions(), downloads, headless, acceptInsecureCerts));
            default -> throw new IllegalStateException("Unsupported browser '" + browser + "'. Use chrome or edge.");
        };
        driver.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(config.getInt("web.pageload.timeout.seconds", 60)));
        if (!headless) {
            driver.manage().window().maximize();
        }
        LOG.info("Started {} (headless={}, acceptInsecureCerts={}) with downloads -> {}",
                browser, headless, acceptInsecureCerts, downloads);
        return driver;
    }

    private static <T extends ChromiumOptions<T>> T configure(
            T options, Path downloadDir, boolean headless, boolean acceptInsecureCerts) {
        Map<String, Object> prefs = new HashMap<>();
        prefs.put("download.default_directory", downloadDir.toString());
        prefs.put("download.prompt_for_download", false);
        prefs.put("download.directory_upgrade", true);
        // 0 = allow all downloads (JNLP is otherwise classified as a potentially dangerous file type).
        prefs.put("download_restrictions", 0);
        // Counter-intuitive but verified: with Safe Browsing disabled Chrome parks .jnlp as
        // "Unconfirmed *.crdownload"; enabled + download protection off saves it without a prompt.
        prefs.put("safebrowsing.enabled", true);
        prefs.put("safebrowsing.disable_download_protection", true);
        prefs.put("profile.default_content_setting_values.automatic_downloads", 1);
        prefs.put("credentials_enable_service", false);
        prefs.put("profile.password_manager_enabled", false);
        configuredOrigin().ifPresent(origin -> prefs.put(
                "protocol_handler.allowed_origin_protocol_pairs",
                Map.of(origin, Map.of("jnlp", true, "jnlps", true))));
        options.setExperimentalOption("prefs", prefs);

        if (acceptInsecureCerts) {
            options.setAcceptInsecureCerts(true);
            options.addArguments("--ignore-certificate-errors");
        }

        options.addArguments(
                "--safebrowsing-disable-download-protection",
                "--disable-features=DownloadBubble,DownloadBubbleV2,InsecureDownloadWarnings",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-search-engine-choice-screen",
                "--window-size=1920,1080");
        if (headless) {
            options.addArguments("--headless=new");
        }
        return options;
    }

    private static Optional<String> configuredOrigin() {
        return ConfigManager.getInstance().find("app.base.url").flatMap(raw -> {
            try {
                URI uri = URI.create(raw.trim());
                if (uri.getScheme() != null && uri.getAuthority() != null) {
                    return Optional.of(uri.getScheme() + "://" + uri.getAuthority());
                }
            } catch (IllegalArgumentException e) {
                LOG.debug("Ignoring invalid app.base.url '{}' for protocol_handler prefs: {}", raw, e.getMessage());
            }
            return Optional.empty();
        });
    }

    private static boolean hasPartialDownloads(Path dir) {
        try (Stream<Path> files = Files.list(dir)) {
            return files.anyMatch(p -> {
                String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                return PARTIAL_DOWNLOAD_SUFFIXES.stream().anyMatch(name::endsWith);
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Optional<Path> newestJnlpSince(Path dir, Instant since) {
        try (Stream<Path> files = Files.list(dir)) {
            return files
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jnlp"))
                    .filter(p -> modified(p).isAfter(since.minusSeconds(2)))
                    .max((a, b) -> modified(a).compareTo(modified(b)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean isJnlpOrPartial(Path p) {
        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".jnlp") || PARTIAL_DOWNLOAD_SUFFIXES.stream().anyMatch(name::endsWith);
    }

    private static Instant modified(Path p) {
        try {
            return Files.getLastModifiedTime(p).toInstant();
        } catch (IOException e) {
            return Instant.EPOCH;
        }
    }

    private static long sizeOf(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return -1;
        }
    }
}
