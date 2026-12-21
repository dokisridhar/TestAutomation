package com.centroid.testautomation.core.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

public class AppProfileTest {

    @AfterEach
    public void reset() {
        System.clearProperty("app.id");
        System.clearProperty("app.fusion.base.url");
        System.clearProperty("ebs.base.url");
        System.clearProperty("app.ebs.base.url");
        ConfigManager.reload();
    }

    @Test
    public void defaultsToEbsAndKnowsItsTiers() {
        AppProfile p = AppProfile.current();
        assertEquals("ebs", p.id());
        assertEquals("Oracle EBS", p.displayName());
        assertTrue(p.hasTier("forms") && p.hasTier("web"));
    }

    @Test
    public void fusionIsWebOnly() {
        System.setProperty("app.id", "fusion");
        ConfigManager.reload();
        AppProfile p = AppProfile.current();
        assertEquals("Oracle Fusion", p.displayName());
        assertFalse(p.hasTier("forms"));
    }

    @Test
    public void unknownOrUnsafeIdsAreRejected() {
        assertThrows(IllegalStateException.class, () -> AppProfile.load("nope"));
        assertThrows(IllegalStateException.class, () -> AppProfile.load("../ebs"));
        System.setProperty("app.id", "Bad Id");
        ConfigManager.reload();
        assertThrows(IllegalStateException.class, () -> ConfigManager.getInstance().appId());
    }

    @Test
    public void connectionKeysResolvePerApplication() {
        System.setProperty("ebs.base.url", "https://legacy.ebs"); // legacy key still honoured for ebs
        assertEquals("https://legacy.ebs", ConfigManager.getInstance().getRequired("app.base.url"));
        System.setProperty("app.id", "fusion");
        System.setProperty("app.fusion.base.url", "https://fusion.example");
        ConfigManager.reload();
        assertEquals("https://fusion.example", ConfigManager.getInstance().getRequired("app.base.url"));
    }

    @Test
    public void anotherApplicationNeverFallsBackToEbsCredentials() {
        System.setProperty("app.id", "fusion");
        ConfigManager.reload();
        // the committed app.ebs.base.url default must not leak into a fusion run
        String url = ConfigManager.getInstance().getRequired("app.base.url");
        assertEquals("https://dabiqy.ds-fa.oraclepdemos.com", url);
        assertFalse(ConfigManager.getInstance().find("app.password").isPresent());
    }

    @Test
    public void featuresBelongToTheirApplicationAndUntaggedOnesToEbs() {
        AppProfile ebs = AppProfile.load("ebs");
        AppProfile fusion = AppProfile.load("fusion");
        assertTrue(ebs.owns(java.util.List.of("@Smoke", "@EBS")));
        assertTrue(ebs.owns(java.util.List.of("@Smoke")));
        assertFalse(fusion.owns(java.util.List.of("@Smoke")));
        assertTrue(fusion.owns(java.util.List.of("@Fusion")));
        assertFalse(ebs.owns(java.util.List.of("@Fusion")));
        assertEquals("@Fusion", fusion.tag());
    }
}
