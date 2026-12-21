package com.centroid.testautomation.core.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.forms.ItemQueryOutcome;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ItemQueryDataTest {

    @TempDir Path tmp;

    @Test
    void parsesRowsCommentsAndQuotes() {
        var rows = ItemQueryData.parse(List.of("# note", "", "Organization,Item,Expected", "M1,A1,found",
                "M2,\"X,\"\"Y\"\"\",not found"), "f.csv");
        assertEquals(2, rows.size());
        assertEquals(new ItemQueryData.Row("M1", "A1", ItemQueryOutcome.FOUND, 4), rows.get(0));
        assertEquals("X,\"Y\"", rows.get(1).item());
        assertEquals(ItemQueryOutcome.NOT_FOUND, rows.get(1).expected());
    }

    @ParameterizedTest
    @ValueSource(strings = {"org,item", "organization,item,expected,extra", "item,organization,expected"})
    void rejectsWrongHeader(String header) {
        var e = assertThrows(IllegalArgumentException.class, () -> ItemQueryData.parse(List.of(header), "f.csv"));
        assertTrue(e.getMessage().contains("f.csv:1"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"M1,A1", "M1,,found", ",A1,found", "M1,A1,maybe", "M1,\"A1,found"})
    void rejectsBadRowsWithLineNumber(String row) {
        var e = assertThrows(IllegalArgumentException.class,
                () -> ItemQueryData.parse(List.of("organization,item,expected", row), "f.csv"));
        assertTrue(e.getMessage().contains("f.csv:2"), e.getMessage());
    }

    @Test
    void emptyFileHasNoHeader() {
        assertThrows(IllegalArgumentException.class, () -> ItemQueryData.parse(List.of("# only a comment"), "f.csv"));
    }

    @Test
    void filtersByOrganizationAndRejectsUnknown() {
        var rows = ItemQueryData.parse(List.of("organization,item,expected", "M1,A,found", "m1,B,found", "M2,C,found"), "f.csv");
        assertEquals(2, ItemQueryData.forOrganization(rows, "M1").size());
        assertThrows(IllegalArgumentException.class, () -> ItemQueryData.forOrganization(rows, "ZZ"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"../secret.csv", "/etc/passwd", "a/../../x.csv", "", ".."})
    void dataFilesCannotLeaveTheDataFolder(String name) {
        assertThrows(IllegalArgumentException.class, () -> ItemQueryData.resolve(tmp, name));
    }

    @Test
    void loadsFileInsideFolderAndReportsMissingFile() throws IOException {
        Files.writeString(tmp.resolve("ok.csv"), "organization,item,expected\nM1,A,found\n");
        assertEquals(1, ItemQueryData.load(ItemQueryData.resolve(tmp, "ok.csv")).size());
        assertThrows(IOException.class, () -> ItemQueryData.load(ItemQueryData.resolve(tmp, "none.csv")));
    }

    @Test
    void runSummaryListsFailuresAndProblems() {
        var ok = new ItemQueryData.Row("M1", "A", ItemQueryOutcome.FOUND, 2);
        var bad = new ItemQueryData.Row("M1", "B", ItemQueryOutcome.FOUND, 3);
        var broken = new ItemQueryData.Row("M1", "C", ItemQueryOutcome.NOT_FOUND, 4);
        var run = new ItemQueryRun();
        run.add(ok, ItemQueryOutcome.FOUND);
        run.add(bad, ItemQueryOutcome.NOT_FOUND);
        run.addProblem(broken, "FormsElementNotFoundException: field missing");
        assertEquals(2, run.failures().size());
        String s = run.summary();
        assertTrue(s.startsWith("1 of 3 items as expected"), s);
        assertTrue(s.contains("PASS  M1 A") && s.contains("FAIL  M1 B  expected=FOUND  actual=NOT_FOUND"), s);
        assertTrue(s.contains("problem=FormsElementNotFoundException"), s);
    }
}
