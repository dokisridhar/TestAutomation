package com.centroid.testautomation.core.data;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * A data file as text: the header row and the data rows, from the first sheet of an Excel workbook (.xlsx, .xls) or
 * from a CSV file. Blank rows are skipped. Excel dates become {@code 26-DEC-2027}, the way Forms takes them.
 */
public record DataSheet(List<String> columns, List<List<String>> rows) {

    public static final int MAX_ROWS = 200;
    private static final DateTimeFormatter FORMS_DATE = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH);

    public static DataSheet read(String fileName, byte[] content) throws IOException {
        String name = fileName.toLowerCase(Locale.ROOT);
        List<List<String>> all;
        if (name.endsWith(".xlsx") || name.endsWith(".xls")) {
            all = excel(content);
        } else if (name.endsWith(".csv")) {
            all = csv(fileName, content);
        } else {
            throw new IllegalArgumentException("Use an Excel (.xlsx, .xls) or .csv file, not " + fileName);
        }
        all.removeIf(r -> r.stream().allMatch(String::isBlank));
        if (all.size() < 2) {
            throw new IllegalArgumentException("The file needs a header row and at least one data row");
        }
        List<String> columns = new ArrayList<>(all.get(0));
        while (!columns.isEmpty() && columns.get(columns.size() - 1).isBlank()) {
            columns.remove(columns.size() - 1);
        }
        HashSet<String> seen = new HashSet<>();
        for (String c : columns) {
            if (c.isBlank() || !seen.add(c.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Every column needs its own name in the header row: " + columns);
            }
        }
        if (all.size() - 1 > MAX_ROWS) {
            throw new IllegalArgumentException("At most " + MAX_ROWS + " data rows");
        }
        List<List<String>> rows = new ArrayList<>();
        for (List<String> r : all.subList(1, all.size())) {
            List<String> row = new ArrayList<>();
            for (int i = 0; i < columns.size(); i++) {
                row.add(i < r.size() ? r.get(i) : "");
            }
            rows.add(row);
        }
        return new DataSheet(columns, rows);
    }

    private static List<List<String>> csv(String fileName, byte[] content) {
        String text = new String(content, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1); // Excel's "CSV UTF-8" starts with a byte order mark
        }
        List<List<String>> out = new ArrayList<>();
        String[] lines = text.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            out.add(ItemQueryData.splitLine(lines[i], fileName, i + 1));
        }
        return out;
    }

    private static List<List<String>> excel(byte[] content) throws IOException {
        List<List<String>> out = new ArrayList<>();
        DataFormatter formatter = new DataFormatter(Locale.US);
        try (Workbook book = WorkbookFactory.create(new ByteArrayInputStream(content))) {
            Sheet sheet = book.getSheetAt(0);
            for (Row row : sheet) {
                List<String> cells = new ArrayList<>();
                for (int i = 0; i < row.getLastCellNum(); i++) {
                    cells.add(text(row.getCell(i), formatter));
                }
                out.add(cells);
            }
        }
        return out;
    }

    private static String text(Cell cell, DataFormatter formatter) {
        if (cell == null) {
            return "";
        }
        CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        if (type == CellType.NUMERIC) {
            if (DateUtil.isCellDateFormatted(cell)) {
                return FORMS_DATE.format(cell.getLocalDateTimeCellValue()).toUpperCase(Locale.ROOT);
            }
            // the value itself, not the cell's display format: no thousands separators or rounding
            return java.math.BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros().toPlainString();
        }
        return type == CellType.STRING ? cell.getStringCellValue().trim() : formatter.formatCellValue(cell).trim();
    }
}
