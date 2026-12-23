package com.centroid.testautomation.ui;

import com.centroid.testautomation.core.Json;
import com.centroid.testautomation.core.data.DataRun;
import com.centroid.testautomation.core.run.RunRequest;
import com.centroid.testautomation.core.run.RunSummary;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What happened to each row of a data file run: worked out from the Cucumber JSON of the run and the manifest of which
 * steps belong to which row. Written beside the HTML report as {@code data-rows.csv} and {@code data-rows.html}.
 */
final class DataResults {

    /** One data row's outcome. {@code saved} is "Yes", "No", "Check in EBS" or empty when the flow has no Commit. */
    record RowResult(String group, int row, Map<String, String> values, String result, String saved, String message,
                     Map<String, String> captured) {
    }

    record Report(List<RowResult> rows, Map<Integer, String> screenshots, Set<Integer> savedGroups) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private DataResults() {
    }

    static void saveManifest(Path root, List<DataRun.Group> groups) throws IOException {
        Path file = root.resolve("target/data-run/manifest.json");
        Files.createDirectories(file.getParent());
        JSON.writeValue(file.toFile(), groups);
    }

    private static Path reportDir(Path root) {
        return root.resolve("target/cucumber-html-reports");
    }

    /** Removes the previous run's row report so it is not shown or archived with another run. */
    static void clear(Path root) {
        for (String name : List.of("data-rows.csv", "data-rows.html", "data-rows.json")) {
            try {
                Files.deleteIfExists(reportDir(root).resolve(name));
            } catch (IOException e) {
                // left in place; the next data run overwrites it
            }
        }
    }

    /** Writes the row report of a data run; returns the scenario lines of the groups that were saved in EBS. */
    static Set<Integer> write(Path root, RunRequest request, RunSummary summary) throws IOException {
        if (!request.extra().contains("-Ddata.run=true")) {
            return Set.of();
        }
        List<DataRun.Group> groups = JSON.readValue(root.resolve("target/data-run/manifest.json").toFile(),
                new TypeReference<List<DataRun.Group>>() { });
        Path json = summary.attempts().isEmpty() ? null : summary.attempts().get(summary.attempts().size() - 1).json();
        JsonNode cucumber = json == null || !Files.isRegularFile(json) ? JSON.createArrayNode() : JSON.readTree(json.toFile());
        Report report = build(groups, cucumber);
        Path dir = Files.createDirectories(reportDir(root));
        String csv = csv(report.rows());
        Files.writeString(dir.resolve("data-rows.csv"), csv, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("data-rows.html"), html(report), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("data-rows.json"), new Json().toJson(Map.of("rows", report.rows().stream()
                .map(DataResults::asMap).toList(), "csv", csv)), StandardCharsets.UTF_8);
        return report.savedGroups();
    }

    /** The last data run's rows for the control panel; empty when the last run used no data file. */
    static Object read(Path root) throws IOException {
        Path file = reportDir(root).resolve("data-rows.json");
        return Files.isRegularFile(file) ? JSON.readTree(file.toFile()) : Map.of("rows", List.of());
    }

    static Report build(List<DataRun.Group> groups, JsonNode cucumber) {
        List<RowResult> rows = new ArrayList<>();
        Map<Integer, String> screenshots = new LinkedHashMap<>();
        Set<Integer> savedGroups = new HashSet<>();
        for (DataRun.Group group : groups) {
            JsonNode scenario = null;
            for (JsonNode feature : cucumber) {
                for (JsonNode element : feature.path("elements")) {
                    if (element.path("name").asText().equals(group.scenario())) {
                        scenario = element;
                    }
                }
            }
            if (scenario == null) {
                for (DataRun.RowRef r : group.rows()) {
                    rows.add(new RowResult(group.name(), r.row(), r.values(), "Not run", "No", "This group did not run", Map.of()));
                }
                continue;
            }

            Map<Integer, String> status = new LinkedHashMap<>();
            String error = "";
            String failedStep = "";
            String image = "";
            Map<String, String> captured = new LinkedHashMap<>();
            List<JsonNode> parts = new ArrayList<>();
            scenario.path("before").forEach(parts::add);
            scenario.path("steps").forEach(parts::add);
            scenario.path("after").forEach(parts::add);
            for (JsonNode part : parts) {
                String s = part.path("result").path("status").asText();
                boolean step = part.has("line");
                if (step) {
                    status.put(part.path("line").asInt(), s);
                }
                if (error.isEmpty() && !"passed".equals(s) && !"skipped".equals(s)) {
                    error = firstLines(part.path("result").path("error_message").asText("Step " + s));
                    failedStep = step ? part.path("name").asText() : "";
                }
                for (JsonNode e : part.path("embeddings")) {
                    String mime = e.path("mime_type").asText();
                    if ("application/x-ebs-captured".equals(mime)) {
                        captured.putAll(captured(e.path("data").asText()));
                    } else if (!error.isEmpty() && mime.startsWith("image/")) {
                        image = "data:" + mime + ";base64," + e.path("data").asText();
                    }
                }
            }

            String saved = "";
            if (group.commitLine() > 0) {
                boolean committed = "passed".equals(status.get(group.commitLine()));
                boolean confirmed = committed && "passed".equals(status.get(group.savedLine()));
                boolean attempted = committed || "failed".equals(status.get(group.commitLine()));
                saved = confirmed ? "Yes" : attempted ? "Check in EBS" : "No";
                if (attempted) {
                    savedGroups.add(group.line());
                }
            }
            String where = failedStep.isEmpty() ? error : "at \"" + failedStep + "\": " + error;
            for (DataRun.RowRef r : group.rows()) {
                long passed = r.stepLines().stream().filter(l -> "passed".equals(status.get(l))).count();
                boolean failedHere = r.stepLines().stream()
                        .anyMatch(l -> status.containsKey(l) && !"passed".equals(status.get(l)) && !"skipped".equals(status.get(l)));
                String result = failedHere ? "Failed" : passed == r.stepLines().size() ? "Entered" : "Not reached";
                String message = error.isEmpty() ? "" : failedHere ? where : "Group stopped " + where;
                rows.add(new RowResult(group.name(), r.row(), r.values(), result, saved, message, captured));
            }
            if (!image.isEmpty()) {
                screenshots.put(group.rows().get(0).row(), image);
            }
        }
        return new Report(rows, screenshots, savedGroups);
    }

    private static Map<String, String> captured(String base64) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            for (JsonNode v : JSON.readTree(Base64.getDecoder().decode(base64)).path("values")) {
                out.put(v.path("name").asText(), v.path("value").asText());
            }
        } catch (IOException | IllegalArgumentException e) {
            // not readable: the report goes without captured values
        }
        return out;
    }

    private static String firstLines(String error) {
        String text = error.lines().map(String::trim).filter(l -> !l.isEmpty() && !l.startsWith("at "))
                .limit(3).reduce((a, b) -> a + " " + b).orElse("");
        return text.length() > 500 ? text.substring(0, 500) + "..." : text;
    }

    private static List<List<String>> table(List<RowResult> rows) {
        LinkedHashSet<String> values = new LinkedHashSet<>();
        LinkedHashSet<String> captured = new LinkedHashSet<>();
        rows.forEach(r -> {
            values.addAll(r.values().keySet());
            captured.addAll(r.captured().keySet());
        });
        List<List<String>> out = new ArrayList<>();
        List<String> head = new ArrayList<>(List.of("Data row", "Group"));
        head.addAll(values);
        head.addAll(List.of("Result", "Saved"));
        head.addAll(captured);
        head.add("Message");
        out.add(head);
        for (RowResult r : rows) {
            List<String> line = new ArrayList<>(List.of(String.valueOf(r.row()), r.group()));
            values.forEach(v -> line.add(r.values().getOrDefault(v, "")));
            line.add(r.result());
            line.add(r.saved());
            captured.forEach(c -> line.add(r.captured().getOrDefault(c, "")));
            line.add(r.message());
            out.add(line);
        }
        return out;
    }

    static String csv(List<RowResult> rows) {
        StringBuilder out = new StringBuilder("\uFEFF"); // so that Excel reads it as UTF-8
        for (List<String> line : table(rows)) {
            out.append(line.stream().map(DataResults::csvCell).reduce((a, b) -> a + "," + b).orElse("")).append("\r\n");
        }
        return out.toString();
    }

    private static String csvCell(String value) {
        // a leading = + - @ would be run as a formula by Excel
        String v = value.matches("(?s)^[=+@-].*") && !value.matches("-?\\d+(\\.\\d+)?") ? "'" + value : value;
        return v.matches("(?s).*[\",\\r\\n].*") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }

    private static String html(Report report) {
        List<List<String>> table = table(report.rows());
        StringBuilder out = new StringBuilder("<!doctype html><meta charset=\"utf-8\"><title>Data file results</title>"
                + "<style>body{font:14px system-ui,sans-serif;margin:24px}table{border-collapse:collapse}"
                + "td,th{border:1px solid #ccc;padding:5px 9px;text-align:left;vertical-align:top}img{max-width:100%;border:1px solid #ccc}</style>"
                + "<h1>Data file results</h1><p>" + report.rows().stream().filter(r -> "Entered".equals(r.result())).count()
                + " of " + report.rows().size() + " rows entered. Step detail and all screenshots are in <a href=\"index.html\">the full report</a>.</p><table><tr>");
        table.get(0).forEach(h -> out.append("<th>").append(escape(h)).append("</th>"));
        out.append("</tr>");
        for (List<String> line : table.subList(1, table.size())) {
            out.append("<tr>");
            line.forEach(c -> out.append("<td>").append(escape(c)).append("</td>"));
            out.append("</tr>");
        }
        out.append("</table>");
        report.screenshots().forEach((row, image) -> out.append("<h2>Failure screenshot, group starting at data row ").append(row)
                .append("</h2><img src=\"").append(escape(image)).append("\">"));
        return out.toString();
    }

    private static Map<String, Object> asMap(RowResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("row", r.row());
        m.put("group", r.group());
        m.put("values", r.values());
        m.put("result", r.result());
        m.put("saved", r.saved());
        m.put("message", r.message());
        m.put("captured", r.captured());
        return m;
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
