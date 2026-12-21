package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

public class DesktopAgentHelperTest {

    @Test
    public void desktopAgentHelperParsesValidRegions() {
        assertArrayEquals(new int[] {10, 20, 300, 40}, DesktopAgentHelper.parseRegion("10, 20, 300, 40"));
    }

    @Test
    public void desktopAgentHelperRejectsMalformedRegions()  {
        assertThrows(DesktopAgentHelper.UsageException.class, () -> {
        DesktopAgentHelper.parseRegion("10,20,300");
        });
    }
}
