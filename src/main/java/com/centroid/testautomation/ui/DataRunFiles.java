package com.centroid.testautomation.ui;

import com.centroid.testautomation.core.data.DataRun;
import com.centroid.testautomation.core.data.DataSheet;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Files behind "Run with data": the uploaded sheet and the generated feature (both under {@code target/data-run}) and
 * the column mapping remembered per scenario (under {@code src/test/resources/testdata/mappings}).
 */
final class DataRunFiles {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path root;

    DataRunFiles(Path root) {
        this.root = root;
    }

    /** Reads an uploaded file, keeps it for the run, and returns what the mapping screen shows. */
    Map<String, Object> inspect(String feature, int line, String fileName, byte[] content) throws IOException {
        DataSheet data = DataSheet.read(fileName, content);
        DataRun.Plan plan = DataRun.plan(read(feature), line);
        if (plan.fields().isEmpty()) {
            throw new IllegalArgumentException("This scenario types no Forms values, so there is nothing to map");
        }
        Path dir = workDir();
        for (String ext : List.of("csv", "xls", "xlsx")) {
            Files.deleteIfExists(dir.resolve("upload." + ext));
        }
        Files.write(dir.resolve("upload." + extension(fileName)), content);

        Map<String, String> mapping = new LinkedHashMap<>();
        Path saved = mappingFile(feature, line);
        if (Files.isRegularFile(saved)) {
            ((Map<?, ?>) readSaved(saved).getOrDefault("fields", Map.of())).forEach((key, value) -> {
                String field = String.valueOf(key);
                String column = String.valueOf(value);
                if (data.columns().contains(column) && plan.fields().stream().anyMatch(f -> f.key().equals(field))) {
                    mapping.put(field, column);
                }
            });
        }
        String group = data.columns().stream().filter(c -> c.toLowerCase(Locale.ROOT).contains("group")).findFirst().orElse("");
        if (Files.isRegularFile(saved)) {
            String kept = String.valueOf(readSaved(saved).getOrDefault("group", ""));
            group = data.columns().contains(kept) ? kept : group;
        }
        String responsibility = remembered(saved, "responsibility", data.columns(), "responsibility");
        String function = remembered(saved, "function", data.columns(), "function");
        if (mapping.isEmpty()) {
            mapping.putAll(suggest(plan, data.columns()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("columns", data.columns());
        out.put("rows", data.rows().size());
        out.put("preview", data.rows().subList(0, Math.min(5, data.rows().size())));
        out.put("fields", plan.fields());
        out.put("steps", plan.steps());
        out.put("mapping", mapping);
        out.put("group", group);
        out.put("responsibility", responsibility);
        out.put("function", function);
        Map<String, Object> kept = Files.isRegularFile(saved) ? readSaved(saved) : Map.of();
        Map<?, ?> changed = kept.get("auto") instanceof Map<?, ?> m ? m : Map.of();
        out.put("autoSteps", Arrays.stream(DataRun.AutoStep.values()).map(a -> Map.of("key", a.name(), "title", a.title(),
                "standard", a.text(), "warning", a.warning(), "text", changed.containsKey(a.name()) ? changed.get(a.name()) : a.text())).toList());
        out.put("from", kept.getOrDefault("from", 0));
        out.put("to", kept.getOrDefault("to", 0));
        out.put("lastSuccess", lastSuccess(feature, line));
        out.put("upload", "upload." + extension(fileName));
        return out;
    }

    /** Writes the multi-line feature for the uploaded file and returns its path relative to the project. */
    String prepare(String feature, int line, String upload, Map<String, String> mapping, int from, int to,
                   String groupColumn, DataRun.Navigation navigation, Map<String, String> auto) throws IOException {
        DataRun.Expanded expanded = generate(feature, line, upload, mapping, from, to, groupColumn, navigation, auto);
        Path saved = mappingFile(feature, line);
        Files.createDirectories(saved.getParent());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fields", mapping);
        details.put("group", groupColumn == null ? "" : groupColumn);
        details.put("responsibility", navigation.responsibilityColumn());
        details.put("function", navigation.functionColumn());
        details.put("from", from);
        details.put("to", to);
        details.put("auto", auto);
        JSON.writerWithDefaultPrettyPrinter().writeValue(saved.toFile(), details);
        Map<String, Object> run = new LinkedHashMap<>(details);
        run.put("feature", feature);
        run.put("line", line);
        run.put("upload", upload);
        JSON.writeValue(workDir().resolve("run.json").toFile(), run);
        String name = feature.replace(".feature", "") + "_data.feature";
        Files.writeString(workDir().resolve(name), expanded.feature(), StandardCharsets.UTF_8);
        DataResults.saveManifest(root, expanded.groups());
        return "target/data-run/" + name;
    }

    /**
     * Keeps what a successful data run used: the settings, the data file, the generated feature and the row results,
     * in a new folder under {@code recordings/data-runs} (not in git). Returns that folder.
     */
    Path saveSuccess(String env, boolean headless) throws IOException {
        Map<String, Object> run = readSaved(workDir().resolve("run.json"));
        String feature = String.valueOf(run.get("feature"));
        String upload = String.valueOf(run.get("upload"));
        String at = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path dir = Files.createDirectories(successDir(feature, ((Number) run.get("line")).intValue()).resolve(at));
        run.put("env", env == null ? "" : env);
        run.put("headless", headless);
        JSON.writerWithDefaultPrettyPrinter().writeValue(dir.resolve("details.json").toFile(), run);
        for (Path file : List.of(workDir().resolve(upload), workDir().resolve(feature.replace(".feature", "") + "_data.feature"),
                root.resolve("target/cucumber-html-reports/data-rows.csv"))) {
            if (Files.isRegularFile(file)) {
                Files.copy(file, dir.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return dir;
    }

    /** Folder of the latest successful run of this scenario, relative to the project; empty when there is none. */
    private String lastSuccess(String feature, int line) throws IOException {
        Path dir = successDir(feature, line);
        if (!Files.isDirectory(dir)) {
            return "";
        }
        try (Stream<Path> runs = Files.list(dir)) {
            return runs.filter(Files::isDirectory).max(Comparator.naturalOrder())
                    .map(p -> root.relativize(p).toString()).orElse("");
        }
    }

    private Path successDir(String feature, int line) {
        return root.resolve("recordings/data-runs").resolve(feature.replace(".feature", "") + "-" + line);
    }

    /** The feature a run would use. Writes nothing. */
    DataRun.Expanded generate(String feature, int line, String upload, Map<String, String> mapping, int from, int to,
                              String groupColumn, DataRun.Navigation navigation, Map<String, String> auto) throws IOException {
        if (!upload.matches("upload\\.(csv|xls|xlsx)") || !Files.isRegularFile(workDir().resolve(upload))) {
            throw new IllegalArgumentException("Attach the data file again");
        }
        DataSheet data = DataSheet.read(upload, Files.readAllBytes(workDir().resolve(upload)));
        return DataRun.expand(read(feature), line, data, mapping, from, to, groupColumn, navigation, auto);
    }

    /** Columns matched to fields by name: "Qty" fits "Quantity Required", "Supplier Site" fits "Site". */
    static Map<String, String> suggest(DataRun.Plan plan, List<String> columns) {
        Map<String, String> out = new LinkedHashMap<>();
        List<String> free = new java.util.ArrayList<>(columns);
        for (boolean exact : new boolean[] {true, false}) {
            for (DataRun.Field f : plan.fields()) {
                String label = plain(f.label());
                if (out.containsKey(f.key())) {
                    continue;
                }
                free.stream().filter(c -> exact ? plain(c).equals(label) : plain(c).endsWith(label)).findFirst().ifPresent(c -> {
                    out.put(f.key(), c);
                    free.remove(c);
                });
            }
        }
        return out;
    }

    private static String plain(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("\\bqty\\b", "quantity").replaceAll("\\brequired\\b|\\bnumber\\b", "")
                .replaceAll("[^a-z0-9]", "");
    }

    /** The column used last time if the file still has it, else one whose name contains {@code word}. */
    private static String remembered(Path saved, String key, List<String> columns, String word) throws IOException {
        if (Files.isRegularFile(saved)) {
            Object kept = readSaved(saved).get(key);
            if (kept != null && (kept.equals("") || columns.contains(kept))) {
                return String.valueOf(kept);
            }
        }
        return columns.stream().filter(c -> c.toLowerCase(Locale.ROOT).contains(word)).findFirst().orElse("");
    }

    private static Map<String, Object> readSaved(Path file) throws IOException {
        return JSON.readValue(file.toFile(), new TypeReference<Map<String, Object>>() { });
    }

    private String read(String feature) throws IOException {
        if (!feature.matches("[A-Za-z0-9_.-]+\\.feature") || feature.contains("..")) {
            throw new IllegalArgumentException("No such feature: " + feature);
        }
        return Files.readString(root.resolve("src/test/resources/features").resolve(feature), StandardCharsets.UTF_8);
    }

    private Path workDir() throws IOException {
        return Files.createDirectories(root.resolve("target/data-run"));
    }

    private Path mappingFile(String feature, int line) {
        return root.resolve("src/test/resources/testdata/mappings").resolve(feature.replace(".feature", "") + "-" + line + ".json");
    }

    private static String extension(String fileName) {
        return fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }
}
