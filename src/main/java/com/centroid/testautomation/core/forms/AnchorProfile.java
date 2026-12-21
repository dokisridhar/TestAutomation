package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;

import java.util.Locale;

/**
 * Names the environment an anchor image set was captured in, so one repository can hold anchors for several
 * machines. A profile is a folder under {@code images/forms/<app>/}, for example {@code mac-java8-200/login/...}.
 * Anchors found there win over the generic ones in {@code images/forms/<app>/<module>/}.
 *
 * <p>The default name is {@code <os>-<launcher runtime>-<display scale %>}, e.g. {@code mac-java8-200} or
 * {@code windows-java8-100}. Override with {@code forms.anchor.profile}; use {@code none} to disable profiles.
 */
public final class AnchorProfile {

    private AnchorProfile() {
    }

    /** @return the profile folder name, or an empty string when profiles are disabled */
    public static String current() {
        String configured = ConfigManager.getInstance().get("forms.anchor.profile", "auto").trim();
        if (configured.equalsIgnoreCase("none")) {
            return "";
        }
        if (configured.isEmpty() || configured.equalsIgnoreCase("auto")) {
            return auto();
        }
        return configured;
    }

    static String auto() {
        String os = JnlpLauncher.currentOs().name().toLowerCase(Locale.ROOT);
        String runtime = FormsLaunchMode.initialMode().name().toLowerCase(Locale.ROOT);
        long scale = Math.round(ImageManifest.currentDisplayScalePercent());
        return os + "-" + runtime + "-" + scale;
    }
}
