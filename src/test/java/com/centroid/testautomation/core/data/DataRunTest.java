package com.centroid.testautomation.core.data;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataRunTest {

    private static final String WINDOW = " | Requisitions - [New]";
    private static final Map<String, String> MAPPING = Map.of("Item" + WINDOW, "Item", "Quantity Required" + WINDOW, "Qty",
            "Supplier" + WINDOW, "Supplier", "Site" + WINDOW, "Supplier Site");

    private static String feature() throws IOException {
        return Files.readString(Path.of("src/test/resources/testdata/fixtures/data_run_pr.feature"));
    }

    private static int scenarioLine(String feature) {
        return List.of(feature.split("\\R")).indexOf("  Scenario: create_new_pr_and_po_flow") + 1;
    }

    private static DataSheet csv(String text) throws IOException {
        return DataSheet.read("lines.csv", text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void theUserCanChangeOrClearTheAddedSteps() throws IOException {
        String feature = "Feature: f\n  Scenario: s\n"
                + "    And in Forms the user enters \"A\" in the \"Item\" field of \"W\"\n";
        DataSheet data = csv("Item\nX\nY\n");
        Map<String, String> mapping = Map.of("Item | W", "Item");
        String newLine = DataRun.AutoStep.NEW_LINE.text() + "\nin Forms the user presses \"Tab\"\n";
        String out = DataRun.expand(feature, 2, data, mapping, 0, 0, "", DataRun.Navigation.RECORDED,
                Map.of("NEW_LINE", newLine, "ROW_CHECK", "")).feature();
        assertTrue(out.contains("starts a new record from the \"Item\" field of \"W\"\n    And in Forms the user presses \"Tab\"\n"));
        assertEquals(0, count(out, "status bar"));
        String cleared = DataRun.expand(feature, 2, data, mapping, 0, 0, "", DataRun.Navigation.RECORDED,
                Map.of("NEW_LINE", "")).feature();
        assertEquals(0, count(cleared, "starts a new record")); // the user's choice; the screen warns about it
    }

    @Test
    void repeatsTheLineStepsPerRowAndRunsTheRestOnce() throws IOException {
        DataSheet data = csv("Item,Qty,Supplier,Supplier Site\nAS54888,1,Advanced Network Devices,SANTA CLARA-ERS\n"
                + "X2,3,\"Acme, Inc\",SITE B\n");
        String out = DataRun.expand(feature(), scenarioLine(feature()), data, MAPPING, 0, 0, "").feature();
        assertEquals(1, count(out, "starts a new record from the \"Item\" field of \"Requisitions - [New]\""));
        assertEquals(1, count(out, "enters \"X2\" in the \"Item\""));
        assertEquals(1, count(out, "enters \"Acme, Inc\" in the \"Supplier\""));
        assertEquals(2, count(out, "enters \"26-DEC-2027\" in the \"Need-By Required\"")); // unmapped: recorded value
        assertEquals(1, count(out, "presses \"Commit\""));
        assertEquals(1, count(out, "user logs in"));
        assertTrue(out.indexOf("entered the last line") < out.indexOf("presses \"Commit\""));
        assertTrue(out.startsWith("@recorded @wip @EBS @flow:create_new_pr_and_po_flow"));
    }

    @Test
    void makesOneScenarioPerGroupAndRecordsWhereEachRowIs() throws IOException {
        DataSheet data = csv("Req Group,Item,Qty,Supplier,Supplier Site\nA,I1,1,S,T\nB,I2,2,S,T\nA,I3,3,S,T\n");
        DataRun.Expanded out = DataRun.expand(feature(), scenarioLine(feature()), data, MAPPING, 0, 0, "Req Group");
        List<String> lines = List.of(out.feature().split("\n"));
        assertEquals(List.of("A", "B"), out.groups().stream().map(DataRun.Group::name).toList());
        assertEquals(List.of(1, 3), out.groups().get(0).rows().stream().map(DataRun.RowRef::row).toList());
        for (DataRun.Group g : out.groups()) {
            assertEquals("Scenario: " + g.scenario(), lines.get(g.line() - 1).trim());
            assertTrue(lines.get(g.commitLine() - 1).contains("presses \"Commit\""));
            assertTrue(lines.get(g.savedLine() - 1).contains("status bar should show no error"));
            g.rows().forEach(r -> assertTrue(r.stepLines().stream()
                    .anyMatch(l -> lines.get(l - 1).contains("enters \"I" + r.row() + "\""))));
        }
        assertEquals(1, count(out.feature(), "user logs in")); // one sign-in: group B continues in the open Forms
        assertEquals(1, count(out.feature(), "Given in Forms the user returns to the Navigator"));
        assertEquals(1, count(out.feature(), "opens \"Requisitions > Requisitions\" from the Navigator"));
        assertEquals(1, count(out.feature(), DataRun.LAST_GROUP));
    }

    @Test
    void takesResponsibilityAndFunctionFromTheFileAndKeepsTheRecordedOnesForBlanks() throws IOException {
        DataSheet data = csv("Group,Item,Responsibility,Function\nA,I1,,\nB,I2,Purchasing Super User,Buying>Setup->Reqs\n");
        Map<String, String> items = Map.of("Item" + WINDOW, "Item");
        DataRun.Navigation columns = new DataRun.Navigation("Responsibility", "Function");
        String out = DataRun.expand(feature(), scenarioLine(feature()), data, items, 0, 0, "Group", columns).feature();
        assertEquals(1, count(out, "selects \"Purchasing, Vision Operations (USA) \u203a Requisitions \u203a Requisitions\""));
        // group B stays signed in: it switches inside Forms and opens its menu from the Navigator
        assertEquals(1, count(out, "switches the responsibility to \"Purchasing Super User\""));
        assertEquals(1, count(out, "opens \"Buying > Setup > Reqs\" from the Navigator"));
        assertEquals(0, count(out, "selects \"Purchasing Super User"));
        DataSheet mixed = csv("Group,Item,Responsibility\nA,I1,\nA,I2,Other\n");
        String feature = feature();
        assertThrows(IllegalArgumentException.class, () -> DataRun.expand(feature, scenarioLine(feature), mixed, items, 0, 0,
                "Group", new DataRun.Navigation("Responsibility", "")));
    }

    @Test
    void readsExcelNumbersAndDates() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            Sheet sheet = book.createSheet();
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("Qty");
            header.createCell(1).setCellValue("Need By");
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue(1500);
            var style = book.createCellStyle();
            style.setDataFormat((short) 14);
            var date = row.createCell(1);
            date.setCellValue(java.time.LocalDate.of(2027, 12, 26));
            date.setCellStyle(style);
            book.write(bytes);
        }
        assertEquals(List.of("1500", "26-DEC-2027"), DataSheet.read("a.xlsx", bytes.toByteArray()).rows().get(0));
    }

    @Test
    void rejectsBadDataBeforeAnyRun() throws IOException {
        DataSheet empty = csv("Item,Qty,Supplier,Supplier Site\nA,,S,T\n");
        String feature = feature();
        assertThrows(IllegalArgumentException.class, () -> DataRun.expand(feature, scenarioLine(feature), empty, MAPPING, 0, 0, ""));
        DataSheet missing = csv("Item\nA\n");
        assertThrows(IllegalArgumentException.class, () -> DataRun.expand(feature, scenarioLine(feature), missing, MAPPING, 0, 0, ""));
    }

    private static int count(String text, String part) {
        return text.split(java.util.regex.Pattern.quote(part), -1).length - 1;
    }
}
