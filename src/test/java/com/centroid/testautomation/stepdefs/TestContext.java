package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.forms.FormsElementNotFoundException;
import com.centroid.testautomation.core.Waits;

import java.nio.file.Path;
import java.util.Optional;

import com.centroid.testautomation.pages.forms.ebs.FormsNavigatorPage;
import com.centroid.testautomation.pages.forms.ebs.PoItemSearchPage;
import com.centroid.testautomation.pages.web.AppLoginPage;
import com.centroid.testautomation.pages.web.AppPages;
import com.centroid.testautomation.pages.web.ebs.OafLoginPage;

/**
 * Per-scenario shared state, injected into step classes and hooks by cucumber-picocontainer.
 * Page objects are created lazily so a scenario only starts the browser / SikuliX when it needs them.
 */
public class TestContext {

    private AppLoginPage appLoginPage;
    private FormsNavigatorPage formsNavigatorPage;
    private PoItemSearchPage poItemSearchPage;
    private Path lastJnlp;

    /** The login page of the application selected with {@code app.id}. */
    public AppLoginPage login() {
        if (appLoginPage == null) {
            appLoginPage = AppPages.loginPage();
        }
        return appLoginPage;
    }

    /** Oracle EBS only: the OAF Home Page navigator (responsibilities, Forms launch). */
    public OafLoginPage oaf() {
        if (login() instanceof OafLoginPage oaf) {
            return oaf;
        }
        throw new IllegalStateException("This step is for Oracle EBS (OAF), but the selected application is '"
                + com.centroid.testautomation.core.config.AppProfile.current().id() + "'.");
    }

    public FormsNavigatorPage formsNavigator() {
        if (formsNavigatorPage == null) {
            formsNavigatorPage = new FormsNavigatorPage();
        }
        return formsNavigatorPage;
    }

    /**
     * Waits for the Forms window. If it does not appear and {@code forms.launcher.mode=auto}, retries the launch
     * once with Oracle Java 8 Web Start (OpenWebStart runs Forms on Java 11, which can close the session).
     */
    public void awaitFormsWindow(int timeoutSeconds) {
        try {
            formsNavigator().waitForFormsLaunch(timeoutSeconds);
        } catch (FormsElementNotFoundException e) {
            if (oaf().relaunchAfterStaleReuse()) {
                awaitFormsWindow(timeoutSeconds);
                return;
            }
            if (!oaf().retryLaunchWithJava8()) {
                throw e;
            }
            formsNavigator().waitForFormsLaunch(timeoutSeconds);
        }
    }

    public PoItemSearchPage poItemSearch() {
        if (poItemSearchPage == null) {
            poItemSearchPage = new PoItemSearchPage();
        }
        return poItemSearchPage;
    }

    public Optional<FormsNavigatorPage> formsNavigatorIfUsed() {
        return Optional.ofNullable(formsNavigatorPage);
    }

    public Optional<com.centroid.testautomation.pages.web.AppLoginPage> loginIfUsed() {
        return Optional.ofNullable(appLoginPage);
    }

    private boolean formsOpened;

    public void markFormsOpened() {
        formsOpened = true;
    }

    public boolean formsWereOpened() {
        return formsOpened;
    }

    public Optional<Path> lastJnlp() {
        return Optional.ofNullable(lastJnlp);
    }

    public void setLastJnlp(Path jnlp) {
        this.lastJnlp = jnlp;
    }
}
