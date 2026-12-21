package com.centroid.testautomation.pages.web;

import com.centroid.testautomation.core.config.AppProfile;
import com.centroid.testautomation.pages.web.ebs.OafLoginPage;
import com.centroid.testautomation.pages.web.fusion.FusionLoginPage;

/** Picks the web page objects for the application selected with {@code app.id}. */
public final class AppPages {

    private AppPages() {
    }

    public static AppLoginPage loginPage() {
        return loginPage(AppProfile.current());
    }

    public static AppLoginPage loginPage(AppProfile app) {
        if ("ebs".equals(app.id())) {
            return new OafLoginPage();
        }
        if ("fusion".equals(app.id())) {
            return new FusionLoginPage();
        }
        throw new IllegalStateException("No web login page is implemented for application '" + app.id() + "' ("
                + app.displayName() + "). Add pages/web/" + app.id() + "/<Name>LoginPage implementing AppLoginPage"
                + " (all locators there) and register it in AppPages.");
    }
}
