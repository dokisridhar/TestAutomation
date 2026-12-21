package com.centroid.testautomation.core.mobile;

import com.centroid.testautomation.core.config.ConfigManager;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.android.options.UiAutomator2Options;
import io.appium.java_client.service.local.AppiumDriverLocalService;
import io.appium.java_client.service.local.AppiumServiceBuilder;

/**
 * AndroidDriver factory and lifecycle manager (one driver per thread) for Appium 2 + UiAutomator2.
 *
 * <p>Supports an already-running Appium server ({@code mobile.appium.url}) or auto-starting a local
 * Appium service ({@code mobile.appium.autostart=true}), as well as auto-launching an AVD emulator
 * when {@code mobile.avd.name} is set.
 */
public final class MobileDriverManager {

    private static final Logger LOG = LoggerFactory.getLogger(MobileDriverManager.class);
    private static final ThreadLocal<AndroidDriver> DRIVER = new ThreadLocal<>();
    private static volatile AppiumDriverLocalService localService;

    private MobileDriverManager() {
    }

    public static AndroidDriver getDriver() {
        AndroidDriver driver = DRIVER.get();
        if (driver == null) {
            driver = createDriver();
            DRIVER.set(driver);
        }
        return driver;
    }

    public static boolean hasActiveDriver() {
        return DRIVER.get() != null;
    }

    public static Optional<AndroidDriver> activeDriver() {
        return Optional.ofNullable(DRIVER.get());
    }

    public static void quitDriver() {
        AndroidDriver driver = DRIVER.get();
        if (driver != null) {
            try {
                driver.quit();
            } catch (RuntimeException e) {
                LOG.warn("Error while quitting AndroidDriver: {}", e.getMessage());
            } finally {
                DRIVER.remove();
            }
        }
        stopLocalServiceIfRunning();
    }

    private static AndroidDriver createDriver() {
        ConfigManager config = ConfigManager.getInstance();
        UiAutomator2Options options = new UiAutomator2Options()
                .setAutomationName("UiAutomator2")
                .setNoReset(config.getBoolean("mobile.no.reset", false))
                .setNewCommandTimeout(Duration.ofSeconds(config.getInt("mobile.command.timeout.seconds", 120)));

        config.find("mobile.avd.name").ifPresent(avd -> {
            options.setAvd(avd);
            options.setAvdLaunchTimeout(Duration.ofSeconds(config.getInt("mobile.avd.timeout.seconds", 120)));
        });
        config.find("mobile.app.path")
                .map(p -> config.getPath("mobile.app.path", p).toString())
                .ifPresent(options::setApp);
        config.find("mobile.app.package").ifPresent(options::setAppPackage);
        config.find("mobile.app.activity").ifPresent(options::setAppActivity);

        URL serverUrl = resolveServerUrl(config);
        LOG.info("Starting AndroidDriver via {} (avd={}, package={})",
                serverUrl,
                config.find("mobile.avd.name").orElse("<attached>"),
                config.find("mobile.app.package").orElse("<from-apk>"));
        return new AndroidDriver(serverUrl, options);
    }

    private static synchronized URL resolveServerUrl(ConfigManager config) {
        if (config.getBoolean("mobile.appium.autostart", false)) {
            if (localService == null || !localService.isRunning()) {
                localService = new AppiumServiceBuilder().usingAnyFreePort().build();
                localService.start();
                LOG.info("Started local Appium server at {}", localService.getUrl());
            }
            return localService.getUrl();
        }
        String raw = config.get("mobile.appium.url", "http://127.0.0.1:4723");
        try {
            return URI.create(raw).toURL();
        } catch (MalformedURLException | IllegalArgumentException e) {
            throw new IllegalStateException("Invalid mobile.appium.url: '" + raw + "'", e);
        }
    }

    private static synchronized void stopLocalServiceIfRunning() {
        if (localService != null && localService.isRunning()) {
            try {
                localService.stop();
            } catch (RuntimeException e) {
                LOG.warn("Error stopping local Appium service: {}", e.getMessage());
            } finally {
                localService = null;
            }
        }
    }
}
