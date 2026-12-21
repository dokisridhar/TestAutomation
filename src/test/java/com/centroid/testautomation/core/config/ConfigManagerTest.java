package com.centroid.testautomation.core.config;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

public class ConfigManagerTest {

    @Test
    public void configManagerMapsDottedKeysToEnvNames() {
        assertEquals("EBS_BASE_URL", ConfigManager.toEnvName("ebs.base.url"));
        assertEquals("OAF_LOGIN_USERNAME_SELECTOR", ConfigManager.toEnvName("oaf.login.username.selector"));
    }
}
