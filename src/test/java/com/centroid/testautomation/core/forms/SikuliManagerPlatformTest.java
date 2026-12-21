package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** SikuliX 2.0.5 cannot load OpenCV on an arm64 macOS JVM; the framework must detect that and fail fast. */
public class SikuliManagerPlatformTest {

    @Test
    public void detectsOnlyArm64Mac() {
        assertTrue(SikuliManager.isUnsupportedAppleSilicon("Mac OS X", "aarch64"));
        assertTrue(SikuliManager.isUnsupportedAppleSilicon("Mac OS X", "arm64"));
        assertFalse(SikuliManager.isUnsupportedAppleSilicon("Mac OS X", "x86_64"));
        assertFalse(SikuliManager.isUnsupportedAppleSilicon("Windows 11", "aarch64"));
        assertFalse(SikuliManager.isUnsupportedAppleSilicon("Linux", "amd64"));
    }

    @Test
    public void screenFailsFastWithRemediationOnArm64Mac() {
        String os = System.getProperty("os.name");
        String arch = System.getProperty("os.arch");
        try {
            System.setProperty("os.name", "Mac OS X");
            System.setProperty("os.arch", "aarch64");
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> SikuliManager.getInstance().screen());
            assertTrue(e.getMessage().contains("x86_64 JDK 17"), e.getMessage());
            assertFalse(SikuliManager.isInitialized(), "SikuliX must not have been initialised");
        } finally {
            System.setProperty("os.name", os);
            System.setProperty("os.arch", arch);
        }
    }
}
