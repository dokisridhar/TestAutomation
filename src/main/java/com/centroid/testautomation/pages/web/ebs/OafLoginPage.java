package com.centroid.testautomation.pages.web.ebs;

import com.centroid.testautomation.core.forms.FormsLaunchMode;
import com.centroid.testautomation.core.forms.JnlpLauncher;
import com.centroid.testautomation.core.web.BaseWebPage;
import com.centroid.testautomation.core.web.DriverManager;
import com.centroid.testautomation.pages.web.AppLoginPage;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.TimeoutError;

import com.centroid.testautomation.core.Waits;

/**
 * Oracle EBS R12.2 OAF login page and Home Page navigator.
 *
 * <p>All OAF locators live here. If your instance uses a customised login page or the 12.2.4+
 * global "Navigator" menu, adapt the locators in this class only.
 */
public class OafLoginPage extends BaseWebPage implements AppLoginPage {

    private static final String DEFAULT_LOGIN_ERROR = css(".OraErrorText, .errorText, [role='alert']");

    private String currentResponsibility;
    private String lastFunctionPath;
    private boolean sessionReused;
    private boolean formsReused;

    /** Opens {@code app.base.url} + {@code oaf.login.path}. */
    public void openLoginPage() {
        if (tryReuseSession()) {
            return;
        }
        String base = config.getRequired("app.base.url").replaceAll("/+$", "");
        String path = config.get("oaf.login.path", "/OA_HTML/AppsLocalLogin.jsp");
        open(base + (path.startsWith("/") ? path : "/" + path));
        waitVisible(usernameLocator());
    }

    /**
     * {@code reuse.oaf.session}: when a browser window for this EBS instance is already open and signed in, goes
     * to its Home Page instead of logging in again. Returns {@code false} (nothing changed) when there is no such
     * window, or its session has expired.
     */
    private boolean tryReuseSession() {
        if (!DriverManager.reuseEnabled() && config.get("reuse.oaf.debugger.address", "").isBlank()) {
            return false;
        }
        if (!DriverManager.selectInstanceWindow()) {
            return false;
        }
        String base = config.getRequired("app.base.url").replaceAll("/+$", "");
        String home = config.get("oaf.home.path", "/OA_HTML/OA.jsp?OAFunc=OAHOMEPAGE");
        open(base + (home.startsWith("/") ? home : "/" + home));
        if (isDisplayed(usernameLocator(), Duration.ofSeconds(2)) || !isHomePageDisplayed()) {
            log.info("Open EBS window has no active session - logging in normally");
            return false;
        }
        sessionReused = true;
        log.info("Reusing the open, signed-in EBS session");
        return true;
    }

    /** Opens an explicit login URL (used by the offline self-test). */
    public void openLoginPage(String url) {
        open(url);
        waitVisible(usernameLocator());
    }

    public void login(String user, String pass) {
        // The step works on its own: without a "navigates to the login page" step before it, open the page here.
        if (!sessionReused && !isDisplayed(usernameLocator(), Duration.ofSeconds(2))) {
            openLoginPage();
        }
        if (sessionReused) {
            log.info("Already signed in to the open EBS session - skipping login");
            return;
        }
        type(usernameLocator(), user, "username");
        typeSecret(passwordLocator(), pass, "password");
        click(submitLocator(), "Log In");
    }

    public boolean isHomePageDisplayed() {
        return waitForTitleContains(config.get("oaf.home.title.contains", "Home Page"));
    }

    public Optional<String> loginErrorMessage() {
        return firstVisibleText(DEFAULT_LOGIN_ERROR);
    }

    /** Expands a responsibility in the Home Page navigator. */
    public void selectResponsibility(String responsibility) {
        try {
            click(linkWithText(responsibility), "responsibility '" + responsibility + "'");
        } catch (TimeoutError e) {
            String firstWord = responsibility.split("[\\s,]")[0];
            List<String> similar = findAll(xpath("//a[contains(., " + xpathLiteral(firstWord) + ")]")).stream()
                    .map(Locator::innerText)
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .distinct()
                    .limit(15)
                    .toList();
            log.error("Could not find responsibility '{}'. Links containing '{}': {}", responsibility, firstWord, similar);
            throw e;
        }
        currentResponsibility = responsibility;
    }

    /**
     * Clicks a function path (e.g. {@code "Profile > System"}) under the selected responsibility and waits
     * for the Forms launcher ({@code .jnlp}) download. Does not start the Forms client.
     */
    public Path requestFunction(String menuPath) {
        Instant requestedAt = clickMenuPath(menuPath);
        return DriverManager.waitForJnlpDownload(requestedAt,
                Duration.ofSeconds(config.getInt("jnlp.download.timeout.seconds", 60)));
    }

    /**
     * Requests the function and launches the Forms client: either via a downloaded {@code .jnlp} file
     * or directly via a browser-invoked {@code jnlps://} Java Web Start process.
     */
    public Path launchFunction(String menuPath) {
        if (!config.getBoolean("forms.launch.enabled", true)) {
            Path jnlp = requestFunction(menuPath);
            log.info("forms.launch.enabled=false - JNLP downloaded but not launched: {}", jnlp);
            return jnlp;
        }
        lastFunctionPath = menuPath;
        formsReused = false;
        if (JnlpLauncher.reuseEnabled() && JnlpLauncher.findReusableFormsProcess().isPresent()) {
            formsReused = true;
            JnlpLauncher.markExternalLaunch();
            log.info("Forms is already open for this instance - reusing it instead of launching '{}' again", menuPath);
            return null;
        }
        FormsLaunchMode.use(FormsLaunchMode.current());
        Instant requestedAt = clickMenuPath(menuPath);
        Duration timeout = Duration.ofSeconds(config.getInt("jnlp.download.timeout.seconds", 60));
        Optional<Path> downloaded = Waits.until("JNLP download or Java Web Start process within " + timeout.toSeconds() + "s",
                timeout, Duration.ofMillis(500), () -> {
                    Optional<Path> jnlp = DriverManager.pollJnlpDownload(requestedAt);
                    if (jnlp.isPresent()) {
                        return jnlp;
                    }
                    if (JnlpLauncher.isFormsProcessRunning()) {
                        return Optional.empty();
                    }
                    return null;
                });
        if (downloaded.isPresent()) {
            JnlpLauncher.launch(downloaded.get());
            return downloaded.get();
        }
        JnlpLauncher.markExternalLaunch();
        log.info("Java Web Start launched directly by browser protocol handler");
        return null;
    }

    /**
     * Retries the last Forms launch with Oracle Java 8 Web Start after the OpenWebStart attempt failed
     * ({@code forms.launcher.mode=auto}). Stops the failed Forms processes and re-requests the function so the
     * server issues a fresh one-time launch ticket.
     *
     * @return {@code false} when no fallback is available (disabled, already on Java 8, or Java 8 not installed)
     */
    public boolean retryLaunchWithJava8() {
        if (lastFunctionPath == null || !FormsLaunchMode.fallbackAvailable()) {
            return false;
        }
        log.warn("Forms did not start with OpenWebStart - retrying '{}' with Oracle Java 8 Web Start", lastFunctionPath);
        JnlpLauncher.cleanup();
        FormsLaunchMode.use(FormsLaunchMode.Mode.JAVA8);
        launchFunction(lastFunctionPath);
        return true;
    }

    /**
     * When the reused Forms client turned out to be stale (no usable window), stops it and launches the last
     * function from scratch.
     *
     * @return {@code false} when Forms was not reused, so there is nothing to redo
     */
    public boolean relaunchAfterStaleReuse() {
        if (!formsReused || lastFunctionPath == null) {
            return false;
        }
        log.warn("Reused Forms client is not usable - stopping it and launching '{}' again", lastFunctionPath);
        JnlpLauncher.cleanup();
        JnlpLauncher.cleanupOrphans();
        launchFunction(lastFunctionPath);
        return true;
    }

    private Instant clickMenuPath(String menuPath) {
        if (currentResponsibility == null) {
            throw new IllegalStateException("Select a responsibility before requesting function '" + menuPath + "'");
        }
        List<String> segments = Arrays.stream(menuPath.split(">")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("Empty function path");
        }
        DriverManager.purgeJnlpDownloads();
        // The responsibility link is a toggle, and a reused session can show it already expanded: the click that
        // selected it then closed it.
        if (!isDisplayed(menuPath(List.of(currentResponsibility, segments.get(0))), Duration.ofSeconds(5))) {
            click(linkWithText(currentResponsibility), "responsibility '" + currentResponsibility + "' again, to expand it");
        }

        List<String> chain = new ArrayList<>();
        chain.add(currentResponsibility);
        Instant requestedAt = Instant.now();
        for (int i = 0; i < segments.size(); i++) {
            String segment = segments.get(i);
            chain.add(segment);
            if (i < segments.size() - 1) {
                // A folder opened by an earlier attempt is a toggle: clicking it again would collapse it.
                List<String> withNext = new ArrayList<>(chain);
                withNext.add(segments.get(i + 1));
                if (anyVisible(menuPath(withNext))) {
                    log.debug("Menu '{}' already expanded - not clicking it again", segment);
                    continue;
                }
            }
            click(menuPath(chain), "menu '" + segment + "'");
        }
        return requestedAt;
    }

    /** Opens a plain OAF (HTML) function by menu path under the selected responsibility. No Forms client is started. */
    public void openOafFunction(String menuPath) {
        clickMenuPath(menuPath);
        lastFunctionPath = menuPath;
    }

    /** Clicks the Home Page "Logout" link and waits for the login page. Safe to call when already logged out. */
    public void logout() {
        String logout = css(config.get("oaf.logout.selector",
                // the Redwood header shows Logout as an icon link to jtfalout.jsp, with hidden menu copies before it
                "a[href*='jtfalout']:visible, a[href*='OALogout'], a[href*='logout' i], a[title='Logout'], a#Logout"));
        if (isDisplayed(logout, Duration.ofSeconds(config.getInt("oaf.logout.wait.seconds", 5)))) {
            click(logout, "Logout");
        } else {
            log.info("No Logout link visible - session already ended");
        }
        currentResponsibility = null;
    }

    public boolean isLoggedOut() {
        return isDisplayed(usernameLocator(), Duration.ofSeconds(config.getInt("oaf.logout.wait.seconds", 5)));
    }

    public Path selectResponsibilityAndFunction(String responsibility, String functionName) {
        selectResponsibility(responsibility);
        return launchFunction(functionName);
    }

    private static String linkWithText(String text) {
        return xpath("(//a[normalize-space(.)=" + xpathLiteral(text) + "])[1]");
    }

    private String usernameLocator() {
        return css(config.get("oaf.login.username.selector", "#usernameField"));
    }

    private String passwordLocator() {
        return css(config.get("oaf.login.password.selector", "#passwordField"));
    }

    private String submitLocator() {
        return css(config.get("oaf.login.submit.selector",
                "#SubmitButton, button[type='submit'], input[type='submit'], "
                        + "button.OraButton[onclick*='submitCredentials'], button[message='FND_SSO_LOGIN']"));
    }

    /**
     * Link for the last element of {@code chain}, scoped by every earlier element: the first matching link
     * after the responsibility, then the first after that, and so on. Prevents matching an identically named
     * function under a different responsibility or sub-menu.
     */
    public static String menuPath(List<String> chain) {
        StringBuilder path = new StringBuilder("(//a[normalize-space(.)=").append(xpathLiteral(chain.get(0))).append("])[1]");
        for (String segment : chain.subList(1, chain.size())) {
            path.append("/following::a[normalize-space(.)=").append(xpathLiteral(segment)).append("][1]");
        }
        return xpath(path.toString());
    }

    public static String xpathLiteral(String value) {
        if (!value.contains("'")) {
            return "'" + value + "'";
        }
        if (!value.contains("\"")) {
            return "\"" + value + "\"";
        }
        return "concat('" + value.replace("'", "', \"'\", '") + "')";
    }
}
