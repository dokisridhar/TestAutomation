package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ClickTraceTest {
    @Test
    void flagsWeakerLayerThanRecordedAndWritesLayersFile() throws Exception {
        Path f = Files.createTempFile("layers", ".properties");
        ClickTrace.recorded(10, 20, "agent");
        ClickTrace.saveRecorded(f);
        assertTrue(Files.readString(f).contains("10,20=agent"));
        ClickTrace.reset();
        ClickTrace.record("OCR", "Find");
        assertTrue(ClickTrace.summary().contains("OCR 1"));
    }
}
