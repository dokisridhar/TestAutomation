package com.centroid.testautomation.core.config;

import com.centroid.testautomation.core.config.Platform;
import com.centroid.testautomation.core.forms.JnlpLauncher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

public class PlatformTest {

    @Test
    public void osSettingOverridesDetection() {
        assertEquals(JnlpLauncher.Os.WINDOWS, Platform.resolveOs("windows", JnlpLauncher.Os.MAC));
        assertEquals(JnlpLauncher.Os.MAC, Platform.resolveOs(" Mac ", JnlpLauncher.Os.LINUX));
        assertEquals(JnlpLauncher.Os.LINUX, Platform.resolveOs("auto", JnlpLauncher.Os.LINUX));
        assertEquals(JnlpLauncher.Os.MAC, Platform.resolveOs("nonsense", JnlpLauncher.Os.MAC));
    }

    @Test
    public void altMnemonicsAreOffOnMacOnly() {
        assertFalse(Platform.resolveAltMnemonics("auto", JnlpLauncher.Os.MAC));
        assertTrue(Platform.resolveAltMnemonics("auto", JnlpLauncher.Os.WINDOWS));
        assertTrue(Platform.resolveAltMnemonics("auto", JnlpLauncher.Os.LINUX));
        assertTrue(Platform.resolveAltMnemonics("true", JnlpLauncher.Os.MAC));
        assertFalse(Platform.resolveAltMnemonics("false", JnlpLauncher.Os.WINDOWS));
    }

    @Test
    public void navigatorOpenOrderIsKeyboardFirstWhereMnemonicsWork() {
        assertEquals(List.of("click-open", "double-click"), Platform.resolveNavigatorOpenOrder("auto", true));
        assertEquals(List.of("double-click"), Platform.resolveNavigatorOpenOrder("auto", false));
        assertEquals(List.of("double-click"), Platform.resolveNavigatorOpenOrder("double-click", true));
        assertEquals(List.of("click-open"), Platform.resolveNavigatorOpenOrder("CLICK-OPEN", false));
    }
}
