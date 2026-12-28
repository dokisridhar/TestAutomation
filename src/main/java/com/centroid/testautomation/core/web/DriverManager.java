package com.centroid.testautomation.core.web;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.Waits;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Download;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Playwright browser factory and lifecycle manager (one browser session per thread).
 *
 * <p>Uses the installed Chrome or Edge ({@code browser=chrome|edge}, Playwright "channel"), so no browser download
 * is needed and {@code jnlps://} links reach the OS protocol handler. Chrome is started with a fresh profile whose
 * preferences allow {@code .jnlp} files and the {@code jnlp(s)} protocol for the EBS origin. Every download is
 * saved into {@code downloads.dir} (see {@link #saveDownload}), which is the contract with the Forms tier.
 */
public final class DriverManager {

    private static final Logger LOG = LoggerFactory.getLogger(DriverManager.class);
    private static final ThreadLocal<Session> SESSION = new ThreadLocal<>();
    private static final List<String> PARTIAL_DOWNLOAD_SUFFIXES = List.of(".crdownload", ".tmp", ".partial");

    /** Every session this JVM created, so a shutdown hook can stop them (the ThreadLocal is not visible there). */
    private static final Set<Session> ALL_SESSIONS = ConcurrentHashMap.newKeySet();
    private static volatile boolean shutdownHookRegistered;

    /** One Playwright connection, its browser context and the page the tests currently drive. */
    private static final class Session {
        final Playwright playwright;
        final Browser browser; // null for a persistent (launched) context
        final BrowserContext context;
        final boolean attached;
        volatile Page page;

        Session(Playwright playwright, Browser browser, BrowserContext context, Page page, boolean attached) {
            this.playwright = playwright;
            this.browser = browser;
            this.context = context;
            this.page = page;
            this.attached = attached;
        }
    }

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
        if (reuseEnabled() && SESSION.get() != null) {
            LOG.info("reuse.oaf.session=true - keeping the browser open for the next scenario");
            return;
        }
        quitDriver();
    }

    /**
     * Brings the browser tab showing the configured application instance ({@code app.base.url} origin) to the
     * front and makes it the page the tests drive. Returns {@code false} when no open tab belongs to that instance.
     */
    public static boolean selectInstanceWindow() {
        Optional<String> origin = configuredOrigin();
        Session session = SESSION.get();
        if (origin.isEmpty() || session == null) {
            return false;
        }
        try {
            List<Page> pages = new ArrayList<>(session.context.pages());
            pages.remove(session.page);
            pages.add(0, session.page);
            for (Page candidate : pages) {
                if (candidate.isClosed()) {
                    continue;
                }
                String url = candidate.url();
                if (url != null && url.regionMatches(true, 0, origin.get(), 0, origin.get().length())) {
                    session.page = candidate;
                    candidate.bringToFront();
                    LOG.info("Reusing open browser window for {} ({})", origin.get(), url);
                    return true;
                }
            }
        } catch (PlaywrightException e) {
            LOG.debug("Could not inspect open browser windows: {}", e.getMessage());
        }
        return false;
    }

    /** The page the tests drive; starts the browser on first use. */
    public static Page getPage() {
        Session session = SESSION.get();
        if (session == null) {
            session = createSession();
            SESSION.set(session);
        }
        if (session.page == null || session.page.isClosed()) {
            session.page = firstOpenPage(session.context).orElseGet(session.context::newPage);
        }
        return session.page;
    }

    public static boolean hasActiveDriver() {
        return SESSION.get() != null;
    }

    /** True while the browser still has at least one open tab (it is false once the person closed the window). */
    public static boolean hasOpenPage() {
        Session session = SESSION.get();
        return session != null && session.context.pages().stream().anyMatch(p -> !p.isClosed());
    }

    public static Optional<Page> activePage() {
        Session session = SESSION.get();
        if (session == null || session.page == null || session.page.isClosed()) {
            return Optional.empty();
        }
        return Optional.of(session.page);
    }

    public static void quitDriver() {
        Session session = SESSION.get();
        if (session == null) {
            return;
        }
        SESSION.remove();
        ALL_SESSIONS.remove(session);
        if (session.attached) {
            // The user's own browser: detach, never close it.
            LOG.info("Detaching from the attached browser (left open)");
        }
        close(session);
    }

    private static void close(Session session) {
        try {
            if (!session.attached) {
                session.context.close();
                if (session.browser != null) {
                    session.browser.close();
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("Error while closing the browser: {}", e.getMessage());
        }
        try {
            session.playwright.close();
        } catch (RuntimeException e) {
            LOG.debug("Error while closing Playwright: {}", e.getMessage());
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

    private static Session createSession() {
        Session session = tryAttach();
        if (session == null) {
            session = launch();
        }
        if (!session.attached) {
            ALL_SESSIONS.add(session);
        }
        registerShutdownHook();
        return session;
    }

    private static Optional<Page> firstOpenPage(BrowserContext context) {
        return context.pages().stream().filter(p -> !p.isClosed()).findFirst();
    }

    /**
     * {@code reuse.oaf.debugger.address} (e.g. {@code localhost:9222}): attaches to a Chrome/Edge that is already
     * open with {@code --remote-debugging-port}, so the run reuses its tabs and login.
     * Returns {@code null} when not configured or nothing is listening there.
     */
    private static Session tryAttach() {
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
        Playwright playwright = null;
        try {
            playwright = Playwright.create();
            Browser browser = playwright.chromium().connectOverCDP("http://" + address);
            BrowserContext context = browser.contexts().isEmpty() ? browser.newContext() : browser.contexts().get(0);
            context.setDefaultTimeout(timeoutMillis(config));
            context.setDefaultNavigationTimeout(config.getInt("web.pageload.timeout.seconds", 60) * 1000.0);
            registerDownloadHandler(context);
            PageSettle.track(context);
            Page page = firstOpenPage(context).orElseGet(context::newPage);
            LOG.info("Attached to the already-open {} on {}", config.get("browser", "chrome"), address);
            return new Session(playwright, browser, context, page, true);
        } catch (RuntimeException e) {
            LOG.warn("Could not attach to the browser on {} ({}); starting a new one", address, firstLine(e.getMessage()));
            if (playwright != null) {
                try {
                    playwright.close();
                } catch (RuntimeException ignored) {
                    // nothing to release
                }
            }
            return null;
        }
    }

    private static double timeoutMillis(ConfigManager config) {
        return config.getInt("web.timeout.seconds", 15) * 1000.0;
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
            for (Session s : ALL_SESSIONS) {
                try {
                    close(s);
                } catch (RuntimeException e) {
                    LOG.debug("Shutdown: could not close the browser: {}", e.getMessage());
                }
            }
        }, "playwright-shutdown"));
    }

    private static Session launch() {
        ConfigManager config = ConfigManager.getInstance();
        String browser = config.get("browser", "chrome").toLowerCase(Locale.ROOT);
        boolean headless = config.getBoolean("browser.headless", false);
        boolean acceptInsecureCerts = config.getBoolean("browser.accept.insecure.certs", true);
        Path downloads = downloadDirectory();
        String channel = switch (browser) {
            case "chrome" -> "chrome";
            case "edge" -> "msedge";
            default -> throw new IllegalStateException("Unsupported browser '" + browser + "'. Use chrome or edge.");
        };

        Path profile = freshProfile(downloads);
        List<String> args = new ArrayList<>(List.of(
                "--safebrowsing-disable-download-protection",
                "--disable-features=DownloadBubble,DownloadBubbleV2,InsecureDownloadWarnings",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-search-engine-choice-screen"));
        // Certificate errors are ignored through setIgnoreHTTPSErrors below. The --ignore-certificate-errors flag
        // does the same but makes Chrome show an "unsupported command-line flag" warning bar.
        if (!headless) {
            args.add("--start-maximized");
        }
        BrowserType.LaunchPersistentContextOptions options = new BrowserType.LaunchPersistentContextOptions()
                .setChannel(channel)
                .setHeadless(headless)
                .setArgs(args)
                .setAcceptDownloads(true)
                .setIgnoreHTTPSErrors(acceptInsecureCerts)
                // A real window size (not the 1280x720 emulation) so the page uses the whole maximized window.
                .setViewportSize(headless ? new com.microsoft.playwright.options.ViewportSize(1920, 1080) : null)
                // Playwright adds --no-sandbox by default, which makes Chrome show a warning bar over the page.
                .setIgnoreDefaultArgs(List.of("--enable-automation", "--no-sandbox"));
        Playwright playwright = Playwright.create();
        try {
            BrowserContext context = playwright.chromium().launchPersistentContext(profile, options);
            context.setDefaultTimeout(timeoutMillis(config));
            context.setDefaultNavigationTimeout(config.getInt("web.pageload.timeout.seconds", 60) * 1000.0);
            registerDownloadHandler(context);
            PageSettle.track(context);
            Page page = firstOpenPage(context).orElseGet(context::newPage);
            LOG.info("Started {} via Playwright (headless={}, acceptInsecureCerts={}) with downloads -> {}",
                    browser, headless, acceptInsecureCerts, downloads);
            return new Session(playwright, null, context, page, false);
        } catch (RuntimeException e) {
            playwright.close();
            throw new IllegalStateException("Could not start " + browser + " through Playwright: " + firstLine(e.getMessage())
                    + ". Install " + (browser.equals("edge") ? "Microsoft Edge" : "Google Chrome")
                    + " or set browser=chrome|edge.", e);
        }
    }

    /**
     * Playwright keeps downloads in a private temp folder; copy each one into {@code downloads.dir} under its
     * suggested name. It is written as {@code .tmp} first and renamed, so the JNLP poller never sees a partial file.
     */
    private static void registerDownloadHandler(BrowserContext context) {
        context.onPage(page -> page.onDownload(DriverManager::saveDownload));
        context.pages().forEach(page -> page.onDownload(DriverManager::saveDownload));
    }

    private static void saveDownload(Download download) {
        try {
            Path dir = downloadDirectory();
            String name = download.suggestedFilename();
            if (name == null || name.isBlank()) {
                name = "download-" + System.currentTimeMillis();
            }
            Path target = dir.resolve(Path.of(name).getFileName().toString());
            Path partial = dir.resolve(target.getFileName() + ".tmp");
            download.saveAs(partial);
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            LOG.info("Browser download saved: {}", target);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not save the browser download: {}", e.getMessage());
        }
    }

    /**
     * A new, empty Chrome profile whose preferences let {@code .jnlp} files download without a prompt or a
     * "dangerous file" hold, and allow the {@code jnlp}/{@code jnlps} protocols for the EBS origin.
     */
    private static Path freshProfile(Path downloadDir) {
        try {
            Path profile = ConfigManager.getInstance().getPath("browser.profile.dir", "target/browser-profile");
            if (Files.isDirectory(profile)) {
                try (Stream<Path> walk = Files.walk(profile)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                }
            }
            Path defaults = profile.resolve("Default");
            Files.createDirectories(defaults);
            Files.writeString(defaults.resolve("Preferences"), preferencesJson(downloadDir));
            return profile.toAbsolutePath();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot prepare the browser profile", e);
        }
    }

    public static String preferencesJson(Path downloadDir) {
        com.google.gson.JsonObject root = new com.google.gson.JsonObject();
        com.google.gson.JsonObject download = new com.google.gson.JsonObject();
        download.addProperty("default_directory", downloadDir.toAbsolutePath().toString());
        download.addProperty("prompt_for_download", false);
        download.addProperty("directory_upgrade", true);
        // 0 = allow all downloads (JNLP is otherwise classified as a potentially dangerous file type).
        download.addProperty("download_restrictions", 0);
        root.add("download", download);
        // Verified with Selenium/Chrome: with Safe Browsing disabled Chrome parks .jnlp as "Unconfirmed *.crdownload";
        // enabled + download protection off saves it without a prompt.
        com.google.gson.JsonObject safe = new com.google.gson.JsonObject();
        safe.addProperty("enabled", true);
        safe.addProperty("disable_download_protection", true);
        root.add("safebrowsing", safe);
        com.google.gson.JsonObject profile = new com.google.gson.JsonObject();
        com.google.gson.JsonObject content = new com.google.gson.JsonObject();
        content.addProperty("automatic_downloads", 1);
        profile.add("default_content_setting_values", content);
        profile.addProperty("password_manager_enabled", false);
        root.add("profile", profile);
        root.addProperty("credentials_enable_service", false);
        configuredOrigin().ifPresent(origin -> {
            com.google.gson.JsonObject pair = new com.google.gson.JsonObject();
            pair.addProperty("jnlp", true);
            pair.addProperty("jnlps", true);
            com.google.gson.JsonObject pairs = new com.google.gson.JsonObject();
            pairs.add(origin, pair);
            com.google.gson.JsonObject handler = new com.google.gson.JsonObject();
            handler.add("allowed_origin_protocol_pairs", pairs);
            root.add("protocol_handler", handler);
        });
        return root.toString();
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
