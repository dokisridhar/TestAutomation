package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class ReplayCapabilitiesTest {

    @Test
    public void keysOnlyWhenTheOsAllowsThemAndAKeyIsKnown() {
        assertEquals(ReplayCapabilities.MenuRoute.KEY, ReplayCapabilities.menuRoute(true, true));
        assertEquals(ReplayCapabilities.MenuRoute.CLICKS, ReplayCapabilities.menuRoute(false, true));
        assertEquals(ReplayCapabilities.MenuRoute.CLICKS, ReplayCapabilities.menuRoute(true, false));
    }
}
