package com.centroid.testautomation.core.mobile;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.core.report.SecretMasker;

import java.time.Duration;

import org.openqa.selenium.By;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.appium.java_client.AppiumBy;
import io.appium.java_client.android.AndroidDriver;

/**
 * Base class for Android native/hybrid page objects (Appium + UiAutomator2). All interactions use
 * explicit {@link WebDriverWait} and record a pre-action audit screenshot.
 */
public abstract class BaseMobilePage {

    protected final Logger log = LoggerFactory.getLogger(getClass());
    protected final AndroidDriver driver;
    protected final WebDriverWait wait;
    protected final ConfigManager config;

    protected BaseMobilePage() {
        this.config = ConfigManager.getInstance();
        this.driver = MobileDriverManager.getDriver();
        this.wait = new WebDriverWait(driver, Duration.ofSeconds(config.getInt("mobile.timeout.seconds", 20)));
        this.wait.ignoring(StaleElementReferenceException.class);
    }

    protected WebElement waitVisible(By locator) {
        return wait.until(ExpectedConditions.visibilityOfElementLocated(locator));
    }

    protected WebElement waitClickable(By locator) {
        return wait.until(ExpectedConditions.elementToBeClickable(locator));
    }

    protected boolean isDisplayed(By locator, Duration timeout) {
        try {
            new WebDriverWait(driver, timeout).until(ExpectedConditions.visibilityOfElementLocated(locator));
            return true;
        } catch (TimeoutException e) {
            return false;
        }
    }

    protected void tap(By locator, String description) {
        WebElement element = waitClickable(locator);
        AuditScreenshotManager.beforeMobileAction("tap " + description, boundsOf(element));
        log.info("Mobile tap: {}", description);
        element.click();
    }

    protected void type(By locator, String text, String description) {
        WebElement element = waitVisible(locator);
        AuditScreenshotManager.beforeMobileAction("type " + description, boundsOf(element));
        log.info("Mobile type into {}: '{}'", description, SecretMasker.mask(text));
        element.clear();
        element.sendKeys(text);
    }

    private static java.awt.Rectangle boundsOf(WebElement element) {
        try {
            org.openqa.selenium.Rectangle r = element.getRect();
            return new java.awt.Rectangle(r.x, r.y, r.width, r.height);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Types a secret without logging it or taking an audit screenshot. */
    protected void typeSecret(By locator, String secret, String description) {
        SecretMasker.register(secret);
        WebElement element = waitVisible(locator);
        try (AuditScreenshotManager.Suppression ignored = AuditScreenshotManager.suppress()) {
            log.info("Mobile type into {}: <secret>", description);
            element.clear();
            element.sendKeys(secret);
        }
    }

    protected WebElement scrollToText(String visibleText) {
        String escaped = visibleText.replace("\"", "\\\"");
        String uiSelector = "new UiScrollable(new UiSelector().scrollable(true)).scrollIntoView("
                + "new UiSelector().textContains(\"" + escaped + "\"))";
        return wait.until(ExpectedConditions.visibilityOfElementLocated(AppiumBy.androidUIAutomator(uiSelector)));
    }
}
