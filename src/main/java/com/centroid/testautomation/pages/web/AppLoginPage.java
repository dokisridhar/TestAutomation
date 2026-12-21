package com.centroid.testautomation.pages.web;

import java.util.Optional;

/**
 * What every application under test offers on the web tier: open the login page, sign in, check the home page,
 * sign out. Implementations live in {@code pages/web/<app>/} and own all of that application's locators.
 * Steps that are not application specific talk to this interface only.
 */
public interface AppLoginPage {

    void openLoginPage();

    void login(String user, String pass);

    boolean isHomePageDisplayed();

    Optional<String> loginErrorMessage();

    void logout();

    boolean isLoggedOut();
}
