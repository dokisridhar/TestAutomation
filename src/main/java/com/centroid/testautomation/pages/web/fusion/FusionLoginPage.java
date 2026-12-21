package com.centroid.testautomation.pages.web.fusion;

import com.centroid.testautomation.core.web.BaseWebPage;
import com.centroid.testautomation.pages.web.AppLoginPage;

import java.time.Duration;
import java.util.Optional;

import org.openqa.selenium.By;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebElement;

/**
 * Oracle Fusion Applications sign-in (Oracle Identity Cloud "Cloud Sign In") and home page.
 *
 * <p>Opening {@code app.base.url} + {@code fusion.login.path} while signed out redirects to the identity cloud
 * sign-in page. The sign-in locators below were read from a real sign-in page; the home-page check, the error
 * message and the logout path have not been verified against a signed-in session yet, so each is configurable
 * ({@code fusion.home.url.contains}, {@code fusion.login.error.selector}, {@code fusion.logout.path}).
 * All Fusion web locators live here.
 */
public class FusionLoginPage extends BaseWebPage implements AppLoginPage {

    private static final By USERNAME = By.xpath("//input[@id='idcs-signin-basic-signin-form-username|input']");
    private static final By PASSWORD = By.xpath("//input[@id='idcs-signin-basic-signin-form-password|input']");
    private static final By SUBMIT = By.cssSelector("#idcs-signin-basic-signin-form-submit button, #idcs-signin-basic-signin-form-submit");

    @Override
    public void openLoginPage() {
        String base = config.getRequired("app.base.url").replaceAll("/+$", "");
        String path = config.get("fusion.login.path", "/fscmUI/faces/FuseWelcome");
        open(base + (path.startsWith("/") ? path : "/" + path));
        waitVisible(USERNAME);
    }

    @Override
    public void login(String user, String pass) {
        type(USERNAME, user, "username");
        typeSecret(PASSWORD, pass, "password");
        click(SUBMIT, "Sign In");
    }

    /** Home page = the browser has left the identity cloud sign-in and is on the application host. */
    @Override
    public boolean isHomePageDisplayed() {
        String host = hostOf(config.getRequired("app.base.url"));
        String fragment = config.get("fusion.home.url.contains", "/faces/");
        try {
            wait.until(d -> {
                String url = d.getCurrentUrl();
                return url.contains(host) && url.contains(fragment) && !url.contains("identity.oraclecloud.com");
            });
            return true;
        } catch (TimeoutException e) {
            return false;
        }
    }

    @Override
    public Optional<String> loginErrorMessage() {
        By error = By.cssSelector(config.get("fusion.login.error.selector", "[role='alert'], .oj-message-error, .oj-messages"));
        return findAll(error).stream()
                .filter(WebElement::isDisplayed)
                .map(WebElement::getText)
                .filter(t -> !t.isBlank())
                .findFirst();
    }

    @Override
    public void logout() {
        String base = config.getRequired("app.base.url").replaceAll("/+$", "");
        String path = config.get("fusion.logout.path", "/fscmUI/adfAuthentication?logout=true");
        open(base + (path.startsWith("/") ? path : "/" + path));
    }

    @Override
    public boolean isLoggedOut() {
        return isDisplayed(USERNAME, Duration.ofSeconds(config.getInt("fusion.logout.wait.seconds", 15)));
    }

    private static String hostOf(String url) {
        try {
            String h = java.net.URI.create(url).getHost();
            return h == null ? url : h;
        } catch (IllegalArgumentException e) {
            return url;
        }
    }
}
