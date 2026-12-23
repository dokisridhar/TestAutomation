package com.centroid.testautomation.ui;

import com.centroid.testautomation.core.data.DataRun;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataResultsTest {

    private static DataRun.Group group(String name, int line) {
        return new DataRun.Group(name, "s [group " + name + "]", line, List.of(
                new DataRun.RowRef(1, Map.of("Item", "A"), List.of(line + 1)),
                new DataRun.RowRef(2, Map.of("Item", "B"), List.of(line + 2))), line + 3, line + 4);
    }

    private static String scenario(String name, int line, String... statuses) {
        StringBuilder steps = new StringBuilder();
        for (int i = 0; i < statuses.length; i++) {
            steps.append(i > 0 ? "," : "").append("{\"line\":").append(line + 1 + i).append(",\"name\":\"step ").append(i + 1)
                    .append("\",\"result\":{\"status\":\"").append(statuses[i]).append('"')
                    .append(statuses[i].equals("failed") ? ",\"error_message\":\"APP-1 bad item\\n\\tat x.Y\"" : "").append("}}");
        }
        return "{\"name\":\"s [group " + name + "]\",\"steps\":[" + steps + "]}";
    }

    @Test
    void reportsEachRowAndKeepsGroupsApart() throws IOException {
        String json = "[{\"elements\":[" + scenario("A", 10, "passed", "failed", "skipped", "skipped") + ","
                + scenario("B", 20, "passed", "passed", "passed", "passed") + "]}]";
        DataResults.Report report = DataResults.build(List.of(group("A", 10), group("B", 20), group("C", 30)),
                new ObjectMapper().readTree(json));
        assertEquals(List.of("Entered", "Failed", "Entered", "Entered", "Not run", "Not run"),
                report.rows().stream().map(DataResults.RowResult::result).toList());
        assertEquals(List.of("No", "No", "Yes", "Yes", "No", "No"),
                report.rows().stream().map(DataResults.RowResult::saved).toList());
        assertTrue(report.rows().get(1).message().contains("APP-1 bad item"));
        assertTrue(report.rows().get(0).message().startsWith("Group stopped"));
        assertEquals(Set.of(20), report.savedGroups());
        assertTrue(DataResults.csv(report.rows()).contains("2,A,B,Failed,No,"));
    }
}
