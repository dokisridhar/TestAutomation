package com.centroid.testautomation.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

public class ConfigCatalogTest {
    @TempDir Path tmp;

    @Test
    public void parsesGroupsDescriptionsAndSkipsSecrets() throws Exception {
        Path f = tmp.toFile().toPath().resolve("config.properties");
        Files.writeString(f, "# ---- Browser ----\n# Which browser\nbrowser=chrome\napp.x.password=bad\n");
        var entries = new ConfigCatalog(f).entries();
        assertEquals(1, entries.size());
        assertEquals("Browser", entries.get(0).group());
        assertEquals("Which browser", entries.get(0).description());
    }

    @Test
    public void overridesCanBeSetAndRemoved() throws Exception {
        LocalSettings s = new LocalSettings(tmp.toFile().toPath().resolve("config.local.properties"));
        Map<String, String> m = new HashMap<>();
        m.put("app.ebs.forms.menu.shortcuts", "file>save=Ctrl+S");
        s.setOverrides(m);
        assertTrue(s.overrides().containsKey("app.ebs.forms.menu.shortcuts"));
        m.put("app.ebs.forms.menu.shortcuts", null);
        s.setOverrides(m);
        assertFalse(s.overrides().containsKey("app.ebs.forms.menu.shortcuts"));
        assertTrue(ConfigCatalog.isPerApp("forms.keys.function"));
    }
}
