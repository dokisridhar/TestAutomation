package com.centroid.testautomation.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CapturedValuesFileTest {

    @Test
    void readsRowsWrittenByARun(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("captured-values.tsv");
        Files.writeString(f, "run\treq\t1001\nrun\tmsg\t\nchain:a\treq\ta\\tb\n");
        List<String[]> rows = CapturedValues.readFile(f);
        assertEquals(3, rows.size());
        assertEquals("1001", rows.get(0)[2]);
        assertEquals("", rows.get(1)[2], "an empty value is kept");
        assertEquals("a\tb", rows.get(2)[2]);
        assertEquals(0, CapturedValues.readFile(dir.resolve("none.tsv")).size());
    }

    @Test
    void secretLookingNamesAreHiddenForDisplayOnly() {
        assertEquals("******", CapturedValues.display("login_password", "abc123"));
        assertEquals("1001", CapturedValues.display("req", "1001"));
        assertEquals("", CapturedValues.display("req", ""));
    }

    @Test
    void markedNamesAreHiddenWithTheirParts() {
        java.util.Set<String> secrets = java.util.Set.of("pay");
        assertEquals("******", CapturedValues.display("pay", "4111", secrets));
        assertEquals("******", CapturedValues.display("pay.code", "x", secrets));
        assertEquals("4111", CapturedValues.display("payment", "4111", secrets));
    }
}
