package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class FormsKeyTest {

    @Test
    void everydayWordsBecomeTheOracleKey() {
        assertEquals(new KeyNames.Parsed("DOWN", "CTRL"), KeyNames.parse("new record"));
        assertEquals(new KeyNames.Parsed("DOWN", "CTRL"), KeyNames.parse("Insert Record"));
        assertEquals(new KeyNames.Parsed("s", "CTRL"), KeyNames.parse("Commit"));
        assertEquals(new KeyNames.Parsed("DOWN", ""), KeyNames.parse("Down"));
    }

    @Test
    void recordedKeysBecomeFunctionsOnlyWhenUnambiguous() {
        assertEquals(FormsKey.INSERT_RECORD, FormsKey.pressed("Ctrl+Down").orElseThrow());
        assertEquals(FormsKey.ACTIONS_LOV, FormsKey.pressed("Ctrl+Shift+F8").orElseThrow());
        assertEquals(FormsKey.EXECUTE_QUERY, FormsKey.pressed("Ctrl+F11").orElseThrow());
        assertTrue(FormsKey.pressed("Down").isEmpty());
        assertTrue(FormsKey.pressed("Tab").isEmpty());
    }

    @Test
    void everyKeyIsListedInTheSettingsWithItsDefault() throws IOException {
        Properties p = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/config.properties")) {
            p.load(in);
        }
        for (FormsKey k : FormsKey.values()) {
            String listed = p.getProperty("forms.key." + k.name().toLowerCase(Locale.ROOT));
            KeyNames.Parsed parsed = KeyNames.parseStroke(listed);
            assertTrue(parsed.key().equalsIgnoreCase(k.key()), k + " " + listed);
            assertEquals(k.modifier() == null ? "" : k.modifier(), parsed.modifier(), k.name());
        }
    }
}
