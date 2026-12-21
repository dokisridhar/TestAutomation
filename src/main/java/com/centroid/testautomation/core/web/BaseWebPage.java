package com.centroid.testautomation.core.web;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.core.report.SecretMasker;

import java.time.Duration;
import java.util.List;

import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Base class for Selenium OAF page objects. All interactions go through explicit waits and record a
 * pre-click audit screenshot with the target element outlined.
 */
public abstract class BaseWebPage {

    protected final Logger log = LoggerFactory.getLogger(getClass());
    protected final WebDriver driver;
    protected final WebDriverWait wait;
    protected final ConfigManager config;

    protected BaseWebPage() {
        this.config = ConfigManager.getInstance();
        this.driver = DriverManager.getDriver();
        this.wait = new WebDriverWait(driver, Duration.ofSeconds(config.getInt("web.timeout.seconds", 15)));
        this.wait.ignoring(StaleElementReferenceException.class);
    }

    protected void open(String url) {
        log.info("Opening {}", url);
        driver.get(url);
    }

    /**
     * Stops the run with a clear message when a recorded target is not on the page. Lists a few visible link texts so
     * the reader can see what the logged-in user does have (for EBS Home: the user's responsibilities).
     */
    protected RecordedTargetNotFoundException targetNotFound(String label) {
        java.util.List<String> seen = new java.util.ArrayList<>();
        try {
            for (WebElement a : driver.findElements(By.tagName("a"))) {
                String text = a.getText() == null ? "" : a.getText().strip();
                if (!text.isEmpty() && a.isDisplayed() && !seen.contains(text) && seen.size() < 25) {
                    seen.add(text);
                }
            }
        } catch (RuntimeException e) {
            log.debug("Could not list the visible links: {}", e.toString());
        }
        String msg = "No valid responsibility or link '" + label + "' for the logged-in user: it is not on the page. "
                + "If it is a responsibility, this user does not have it - run with a user that does, or assign it. "
                + "Stopping the test. Visible links: " + seen;
        log.error(msg);
        return new RecordedTargetNotFoundException(msg);
    }

    /**
     * First candidate that is visible within a short probe; otherwise waits the normal timeout for the first one and,
     * if it never shows, stops the run with {@link #targetNotFound}.
     */
    protected By firstVisibleOrFail(java.util.List<By> candidates, String label) {
        for (By by : candidates) {
            if (isDisplayed(by, Duration.ofSeconds(2))) {
                return by;
            }
        }
        try {
            waitVisible(candidates.get(0));
            return candidates.get(0);
        } catch (TimeoutException e) {
            throw targetNotFound(label);
        }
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

    protected boolean waitForTitleContains(String fragment) {
        try {
            return wait.until(ExpectedConditions.titleContains(fragment));
        } catch (TimeoutException e) {
            return false;
        }
    }

    /** Clicks after an audit screenshot showing the element outlined; retries on stale references. */
    protected void click(By locator, String description) {
        WebElement element = waitClickable(locator);
        auditWithHighlight(element, "click " + description);
        log.info("Web click: {}", description);
        wait.until(d -> {
            d.findElement(locator).click();
            return true;
        });
    }

    protected void type(By locator, String text, String description) {
        WebElement element = waitVisible(locator);
        auditWithHighlight(element, "type " + description);
        log.info("Web type into {}: '{}'", description, SecretMasker.mask(text));
        element.clear();
        element.sendKeys(text);
    }

    /** Types a secret without logging it or taking an audit screenshot. */
    protected void typeSecret(By locator, String secret, String description) {
        SecretMasker.register(secret);
        WebElement element = waitVisible(locator);
        try (AuditScreenshotManager.Suppression ignored = AuditScreenshotManager.suppress()) {
            log.info("Web type into {}: <secret>", description);
            element.clear();
            element.sendKeys(secret);
        }
    }

    protected List<WebElement> findAll(By locator) {
        return driver.findElements(locator);
    }

    protected WebElement find(By locator) {
        try {
            return driver.findElement(locator);
        } catch (NoSuchElementException e) {
            throw new NoSuchElementException("Element not found: " + locator, e);
        }
    }

    private void auditWithHighlight(WebElement element, String action) {
        String previous = null;
        JavascriptExecutor js = (JavascriptExecutor) driver;
        try {
            js.executeScript("arguments[0].scrollIntoView({block:'center', inline:'nearest'});", element);
            previous = (String) js.executeScript(
                    "var o = arguments[0].style.outline; arguments[0].style.outline = '3px solid #e60000'; return o;",
                    element);
        } catch (RuntimeException e) {
            log.debug("Could not highlight element for audit: {}", e.getMessage());
        }
        AuditScreenshotManager.beforeWebAction(action);
        if (previous != null) {
            try {
                js.executeScript("arguments[0].style.outline = arguments[1];", element, previous);
            } catch (RuntimeException e) {
                log.debug("Could not restore element outline: {}", e.getMessage());
            }
        }
    }
}
