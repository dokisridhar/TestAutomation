package com.centroid.testautomation.core.data;

import com.centroid.testautomation.core.forms.ItemQueryOutcome;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads the item lookup data from a CSV file: header {@code organization,item,expected}, one row per item.
 * Blank lines and lines starting with {@code #} are ignored; values may be quoted ({@code "A,B"}, {@code ""} for a quote).
 * Pure parsing, so every error names the file and line. The file must live inside the test data folder.
 */
public final class ItemQueryData {

    /** @param line 1-based line in the file, used in reports and error messages */
    public record Row(String organization, String item, ItemQueryOutcome expected, int line) {
    }

    private ItemQueryData() {
    }

    /** Resolves {@code name} inside {@code dataDir}; rejects absolute paths and {@code ..}. */
    public static Path resolve(Path dataDir, String name) {
        Path base = dataDir.toAbsolutePath().normalize();
        Path file = base.resolve(name).normalize();
        if (name.isBlank() || !file.startsWith(base) || file.equals(base)) {
            throw new IllegalArgumentException("Data file '" + name + "' must be inside " + base);
        }
        return file;
    }

    public static List<Row> load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("Data file not found: " + file);
        }
        return parse(Files.readAllLines(file, StandardCharsets.UTF_8), file.getFileName().toString());
    }

    public static List<Row> parse(List<String> lines, String fileName) {
        List<Row> rows = new ArrayList<>();
        boolean headerSeen = false;
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            if (raw.isBlank() || raw.trim().startsWith("#")) {
                continue;
            }
            List<String> cells = splitLine(raw, fileName, i + 1);
            if (!headerSeen) {
                List<String> header = cells.stream().map(c -> c.toLowerCase(Locale.ROOT)).toList();
                if (!header.equals(List.of("organization", "item", "expected"))) {
                    throw new IllegalArgumentException(fileName + ":" + (i + 1)
                            + ": the header must be 'organization,item,expected' but was '" + raw.trim() + "'");
                }
                headerSeen = true;
                continue;
            }
            if (cells.size() != 3 || cells.get(0).isEmpty() || cells.get(1).isEmpty()) {
                throw new IllegalArgumentException(fileName + ":" + (i + 1)
                        + ": expected 3 values (organization,item,expected) with organization and item filled in");
            }
            try {
                rows.add(new Row(cells.get(0), cells.get(1), ItemQueryOutcome.expected(cells.get(2)), i + 1));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(fileName + ":" + (i + 1) + ": " + e.getMessage(), e);
            }
        }
        if (!headerSeen) {
            throw new IllegalArgumentException(fileName + ": no header row 'organization,item,expected'");
        }
        return rows;
    }

    /** Rows of one organization (case-insensitive); fails when there are none so a typo cannot pass silently. */
    public static List<Row> forOrganization(List<Row> rows, String organization) {
        List<Row> selected = rows.stream().filter(r -> r.organization().equalsIgnoreCase(organization.trim())).toList();
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("The data file has no rows for organization '" + organization + "'");
        }
        return selected;
    }

    static List<String> splitLine(String line, String fileName, int lineNo) {
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    cur.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                cells.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (quoted) {
            throw new IllegalArgumentException(fileName + ":" + lineNo + ": unterminated quote");
        }
        cells.add(cur.toString().trim());
        return cells;
    }
}
