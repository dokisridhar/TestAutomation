package com.centroid.testautomation.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

public class ReportHistoryTest {

    @TempDir Path folder;

    @Test
    public void archivesCopiesImagesAndPrunesOldest() throws Exception {
        Path tmp = folder.toFile().toPath();
        Path report = Files.createDirectories(tmp.resolve("report/images"));
        Files.writeString(report.getParent().resolve("index.html"), "<html/>");
        Files.writeString(report.resolve("a.png"), "x");
        Path history = tmp.resolve("history");

        String first = ReportHistory.archive(report.getParent(), history, false, "@Smoke", 2);
        String second = ReportHistory.archive(report.getParent(), history, true, "", 2);
        String third = ReportHistory.archive(report.getParent(), history, true, "@x", 2);

        assertTrue(ReportHistory.ID.matcher(first).matches());
        assertTrue(Files.isRegularFile(history.resolve(third).resolve("images/a.png")));
        List<ReportHistory.Entry> runs = ReportHistory.list(history);
        assertEquals(2, runs.size());
        assertEquals(third, runs.get(0).id());
        assertEquals("@x", runs.get(0).label());
        assertTrue(runs.get(0).passed());
        assertFalse(Files.exists(history.resolve(first)), "oldest pruned");
        assertTrue(Files.exists(history.resolve(second)));
    }

    @Test
    public void nothingToArchiveWithoutReport() {
        Path tmp = folder.toFile().toPath();
        assertNull(ReportHistory.archive(tmp, tmp.resolve("h"), true, "", 5));
        assertTrue(ReportHistory.list(tmp.resolve("h")).isEmpty());
    }
}
