package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.centroid.testautomation.core.config.ConfigManager;

public class AnchorRootTest {

    @AfterEach
    public void reset() {
        System.clearProperty("app.id");
        ConfigManager.reload();
    }

    @Test
    public void anchorsAreFoundUnderTheSelectedApplication() {
        assertEquals("images/forms/ebs", ImageManifest.imagesRoot());
        assertNotNull(getClass().getClassLoader().getResource("images/forms/ebs/manifest.properties"));
        assertNotNull(getClass().getClassLoader().getResource("images/forms/ebs/login/forms_window_anchor.png"));
        System.setProperty("app.id", "fusion");
        ConfigManager.reload();
        assertEquals("images/forms/fusion", ImageManifest.imagesRoot());
    }
}
