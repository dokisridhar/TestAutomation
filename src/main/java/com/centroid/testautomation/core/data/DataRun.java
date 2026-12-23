package com.centroid.testautomation.core.data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes a feature that enters one record per data row from a recorded single-record scenario. The steps of one record
 * (the "line block") are repeated per row, with a "new record" step between them; the steps before and after run once.
 * Pure text rewriting: the recorded feature is not changed.
 */
public final class DataRun {

    /** A value the scenario types: {@code step} is 1-based within the scenario. */
    public record Field(String key, int step, String label, String window, String value) {
    }

    public record Plan(List<Field> fields, List<String> steps) {
    }

    /** One data row in the generated feature: its number in the file, its mapped values and the lines of its steps. */
    public record RowRef(int row, Map<String, String> values, List<Integer> stepLines) {
    }

    /**
     * One group: one scenario of the generated feature. {@code commitLine} and {@code savedLine} (the status bar check
     * after it) are 0 when the scenario has no Commit.
     */
    public record Group(String name, String scenario, int line, List<RowRef> rows, int commitLine, int savedLine) {
    }

    public record Expanded(String feature, List<Group> groups) {
    }

    /** Columns naming the responsibility and menu function of a group; blank, or a blank cell, keeps the recorded one. */
    public record Navigation(String responsibilityColumn, String functionColumn) {
        public static final Navigation RECORDED = new Navigation("", "");

        boolean fromFile() {
            return !responsibilityColumn.isBlank() || !functionColumn.isBlank();
        }
    }

    /**
     * The steps a data run adds by itself. The user may change or clear each one ({@code overrides}: name to text, one
     * step per line); {@code {field}}, {@code {window}}, {@code {responsibility}} and {@code {menu}} are filled in.
     */
    public enum AutoStep {
        NEW_LINE("Before each further row: start a new line",
                "And in Forms the user starts a new record from the \"{field}\" field of \"{window}\"",
                "If the 'starts a new record' line is removed or replaced, the next row can be typed over the current one."),
        ROW_CHECK("After each row", "And the Forms status bar should show no error",
                "If removed, a rejected value may not stop the group before Commit."),
        LAST_LINE("After the last row of a group", "And in Forms the user has entered the last line",
                "If removed, later steps may still act on the last line's row."),
        SAVE_CHECK("After Commit", "And the Forms status bar should show no error",
                "If removed, rows are reported as \"Check in EBS\" instead of saved."),
        BACK_TO_NAVIGATOR("Next group, same sign-in: go back", "Given in Forms the user returns to the Navigator"),
        SWITCH_RESPONSIBILITY("Next group, when responsibilities differ",
                "And in Forms the user switches the responsibility to \"{responsibility}\""),
        OPEN_FUNCTION("Next group: open the form again", "And in Forms the user opens \"{menu}\" from the Navigator");

        private final String title;
        private final String text;

        private final String warning;

        AutoStep(String title, String text) {
            this(title, text, "");
        }

        AutoStep(String title, String text, String warning) {
            this.title = title;
            this.text = text;
            this.warning = warning;
        }

        /** What goes wrong if the step is changed or cleared; empty when there is nothing to warn about. */
        public String warning() {
            return warning;
        }

        public String title() {
            return title;
        }

        public String text() {
            return text;
        }

        private List<String> lines(Map<String, String> overrides, Map<String, String> values) {
            String chosen = overrides.getOrDefault(name(), text);
            for (Map.Entry<String, String> v : values.entrySet()) {
                chosen = chosen.replace("{" + v.getKey() + "}", v.getValue());
            }
            return chosen.lines().map(String::trim).filter(l -> !l.isEmpty())
                    .map(l -> "    " + (STEP.matcher(l).matches() ? l : "And " + l)).toList();
        }
    }

    /** The web menu clicks of the scenario: steps {@code first} to {@code last} open {@code responsibility > path...}. */
    private record Menu(int first, int last, String responsibility, List<String> path) {
    }

    private static final Pattern WEB_SELECT = Pattern.compile("^(?:Given|When|Then|And|But|\\*) the user selects \"([^\"]*)\"$");
    private static final String LEVEL = " \u203a ";

    private static Menu menu(List<String> steps) {
        for (int i = 0; i < steps.size(); i++) {
            Matcher m = WEB_SELECT.matcher(steps.get(i));
            if (!m.matches() || m.group(1).contains(LEVEL)) {
                continue;
            }
            String responsibility = m.group(1);
            String chain = responsibility;
            List<String> path = new ArrayList<>();
            int last = i;
            while (last + 1 < steps.size()) {
                Matcher next = WEB_SELECT.matcher(steps.get(last + 1));
                if (!next.matches() || !next.group(1).startsWith(chain + LEVEL)) {
                    break;
                }
                path.add(next.group(1).substring(chain.length() + LEVEL.length()));
                chain = next.group(1);
                last++;
            }
            if (!path.isEmpty()) {
                return new Menu(i + 1, last + 1, responsibility, path);
            }
        }
        return null;
    }

    /** The group's menu: what the file says, else the recorded one. Every row of the group must lead to the same place. */
    private static Menu menuFor(Menu recorded, DataSheet data, Navigation navigation, List<Integer> members) {
        Menu chosen = null;
        for (int r : members) {
            String responsibility = cell(data, r, navigation.responsibilityColumn());
            String function = cell(data, r, navigation.functionColumn());
            if (UNSAFE.matcher(responsibility + function).find()) {
                throw new IllegalArgumentException("Data row " + (r + 1) + ": the responsibility or function has a quote, backslash, tab or line break");
            }
            List<String> path = function.isEmpty() ? recorded.path()
                    : java.util.Arrays.stream(function.split("->|\u2192|>|\u203a")).map(String::trim).filter(p -> !p.isEmpty()).toList();
            Menu menu = new Menu(recorded.first(), recorded.last(),
                    responsibility.isEmpty() ? recorded.responsibility() : responsibility, path);
            if (chosen != null && !chosen.equals(menu)) {
                throw new IllegalArgumentException("Data row " + (r + 1) + ": the responsibility and function must be the same on every row of a group");
            }
            chosen = menu;
        }
        return chosen;
    }

    private static String cellOf(DataSheet data, List<String> row, String columnName) {
        return columnName.isBlank() ? "" : row.get(column(data, columnName)).trim();
    }

    private static String cell(DataSheet data, int row, String columnName) {
        return columnName.isBlank() ? "" : data.rows().get(row).get(column(data, columnName)).trim();
    }

    private static List<String> menuSteps(Menu menu, Menu recorded) {
        List<String> out = new ArrayList<>();
        // the recorded page only knows the recorded responsibility; any other is found by its link text
        out.add("    When the user selects " + (menu.responsibility().equals(recorded.responsibility()) ? "" : "the responsibility ")
                + "\"" + menu.responsibility() + "\"");
        String chain = menu.responsibility();
        for (String level : menu.path()) {
            chain += LEVEL + level;
            out.add("    And the user selects \"" + chain + "\"");
        }
        return out;
    }

    private static final Pattern COMMIT = Pattern.compile("^(?:And|When|Then|\\*) in Forms the user presses \"(?:Commit|Save)\"$");
    /** Scenario tags of a run that stays signed in: the group continues in the open Forms; the group after which to close. */
    public static final String NEXT_GROUP = "@data-next-group";
    public static final String LAST_GROUP = "@data-last-group";
    private static final Pattern FORMS_OPEN = Pattern.compile("^(?:Given|When|Then|And|\\*) the Oracle Forms window should be open$");
    private static final Pattern ENTER = Pattern.compile(
            "^(?:Given|When|Then|And|But|\\*) in Forms the user (?:enters|chooses) \"([^\"]*)\" in the \"([^\"]*)\" (?:field|list) of \"([^\"]*)\"$");
    private static final Pattern PRESS = Pattern.compile("^(?:And|When|Then|\\*) in Forms the user presses \"(?:Tab|Shift\\+Tab)\"$");
    private static final Pattern STEP = Pattern.compile("^(Given|When|Then|And|But|\\*) .*");
    private static final Pattern UNSAFE = Pattern.compile("[\"\\\\\\r\\n\\t]");

    private DataRun() {
    }

    /** The typed values of the scenario whose header is at {@code line} (1-based). */
    public static Plan plan(String feature, int line) {
        List<String> lines = List.of(feature.split("\\R", -1));
        List<Field> fields = new ArrayList<>();
        List<String> steps = new ArrayList<>();
        Map<String, Integer> seen = new LinkedHashMap<>();
        for (int i : stepLines(lines, line)) {
            String text = lines.get(i).trim();
            steps.add(text);
            Matcher m = ENTER.matcher(text);
            if (m.matches()) {
                String name = m.group(2) + " | " + m.group(3);
                int n = seen.merge(name, 1, Integer::sum);
                fields.add(new Field(n == 1 ? name : name + " #" + n, steps.size(), m.group(2), m.group(3), m.group(1)));
            }
        }
        return new Plan(fields, steps);
    }

    /** The steps of one record: from the first mapped field to the last, with the Tab presses that follow it. */
    public static int[] suggestBlock(Plan plan, Map<String, String> mapping) {
        List<Integer> used = plan.fields().stream().filter(f -> mapping.containsKey(f.key())).map(Field::step).toList();
        if (used.isEmpty()) {
            throw new IllegalArgumentException("Map at least one column to a field");
        }
        int from = used.get(0);
        int to = used.get(used.size() - 1);
        while (to < plan.steps().size() && PRESS.matcher(plan.steps().get(to)).matches()) {
            to++;
        }
        return new int[] {from, to};
    }

    /**
     * @param mapping     field key to column name
     * @param from        first step of the line block, 0 to work it out from the mapping
     * @param groupColumn rows with the same value here go into one document (one scenario each); blank for one document
     * @return a feature with one scenario per group (and the feature's tags and Background)
     */
    public static Expanded expand(String feature, int line, DataSheet data, Map<String, String> mapping, int from, int to,
                                  String groupColumn) {
        return expand(feature, line, data, mapping, from, to, groupColumn, Navigation.RECORDED);
    }

    public static Expanded expand(String feature, int line, DataSheet data, Map<String, String> mapping, int from, int to,
                                  String groupColumn, Navigation navigation) {
        return expand(feature, line, data, mapping, from, to, groupColumn, navigation, Map.of());
    }

    public static Expanded expand(String feature, int line, DataSheet data, Map<String, String> mapping, int from, int to,
                                  String groupColumn, Navigation navigation, Map<String, String> overrides) {
        Plan plan = plan(feature, line);
        Menu recorded = menu(plan.steps());
        Map<Integer, Integer> columnOfStep = new LinkedHashMap<>();
        for (Map.Entry<String, String> m : mapping.entrySet()) {
            Field field = plan.fields().stream().filter(f -> f.key().equals(m.getKey())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("The scenario no longer types into " + m.getKey() + ": map it again"));
            columnOfStep.put(field.step(), column(data, m.getValue()));
        }
        if (from <= 0 || to <= 0) {
            int[] block = suggestBlock(plan, mapping);
            from = block[0];
            to = block[1];
        }
        if (to < from || to > plan.steps().size()) {
            throw new IllegalArgumentException("Line steps " + from + " to " + to + " are outside the scenario");
        }

        int groupAt = groupColumn == null || groupColumn.isBlank() ? -1 : column(data, groupColumn);
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (int r = 0; r < data.rows().size(); r++) {
            String group = groupAt < 0 ? "" : data.rows().get(r).get(groupAt).trim();
            if (groupAt >= 0 && (group.isEmpty() || UNSAFE.matcher(group).find())) {
                throw new IllegalArgumentException("Data row " + (r + 1) + ": the group column '" + groupColumn
                        + "' is empty or has a quote, backslash, tab or line break");
            }
            groups.computeIfAbsent(group, g -> new ArrayList<>()).add(r);
        }
        for (List<Integer> members : groups.values()) {
            for (int r : members) {
                for (Map.Entry<Integer, Integer> e : columnOfStep.entrySet()) {
                    String value = data.rows().get(r).get(e.getValue());
                    String at = "Data row " + (r + 1) + ", column '" + data.columns().get(e.getValue()) + "'";
                    if (value.isBlank()) {
                        throw new IllegalArgumentException(at + " is empty");
                    }
                    if (UNSAFE.matcher(value).find()) {
                        throw new IllegalArgumentException(at + " has a quote, backslash, tab or line break");
                    }
                    if ((e.getKey() < from || e.getKey() > to) && !value.equals(data.rows().get(members.get(0)).get(e.getValue()))) {
                        throw new IllegalArgumentException(at + " differs within a group but its field is outside the line steps");
                    }
                }
            }
        }
        int first = from;
        Field anchor = plan.fields().stream().filter(f -> f.step() >= first).findFirst().orElse(null);
        if (anchor == null || anchor.step() > to) {
            throw new IllegalArgumentException("The line steps type into no field");
        }

        int formsOpen = 0;
        for (int step = 1; step < from; step++) {
            if (FORMS_OPEN.matcher(plan.steps().get(step - 1)).matches()) {
                formsOpen = step;
            }
        }
        // one sign-in: later groups go back to the Navigator, switching responsibility there if they differ
        boolean oneSignIn = groups.size() > 1 && recorded != null && formsOpen > recorded.last();
        boolean switches = !navigation.responsibilityColumn().isBlank() && data.rows().stream()
                .map(r -> cellOf(data, r, navigation.responsibilityColumn()))
                .map(c -> c.isEmpty() ? recorded == null ? "" : recorded.responsibility() : c).distinct().count() > 1;

        if (navigation.fromFile() && (recorded == null || recorded.last() >= from)) {
            throw new IllegalArgumentException("This scenario has no recorded responsibility and menu clicks before the line steps to replace");
        }

        List<String> lines = List.of(feature.split("\\R", -1));
        List<Integer> at = stepLines(lines, line);
        List<String> head = header(lines, line);
        List<String> preamble = head.subList(0, head.size() - scenarioHeader(lines, line).size());
        List<String> out = new ArrayList<>(preamble);
        List<Group> result = new ArrayList<>();
        for (Map.Entry<String, List<Integer>> group : groups.entrySet()) {
            List<String> title = new ArrayList<>(scenarioHeader(lines, line));
            String scenario = title.get(title.size() - 1).trim().substring("Scenario:".length()).trim()
                    + (group.getKey().isEmpty() ? "" : " [group " + group.getKey() + "]");
            title.set(title.size() - 1, "  Scenario: " + scenario);
            boolean next = oneSignIn && !result.isEmpty();
            if (next) {
                title.add(title.size() - 1, "  " + NEXT_GROUP);
            }
            if (oneSignIn && result.size() == groups.size() - 1) {
                title.add(title.size() - 1, "  " + LAST_GROUP);
            }
            out.addAll(title);
            int headerLine = out.size();
            List<Integer> members = group.getValue();
            Menu menu = navigation.fromFile() ? menuFor(recorded, data, navigation, members) : null;
            if (next) {
                String responsibility = menu == null ? recorded.responsibility() : menu.responsibility();
                Map<String, String> where = Map.of("responsibility", responsibility,
                        "menu", String.join(" > ", menu == null ? recorded.path() : menu.path()));
                out.addAll(AutoStep.BACK_TO_NAVIGATOR.lines(overrides, where));
                if (switches) { // does nothing when the Navigator already shows it
                    out.addAll(AutoStep.SWITCH_RESPONSIBILITY.lines(overrides, where));
                }
                out.addAll(AutoStep.OPEN_FUNCTION.lines(overrides, where));
            }
            for (int step = next ? formsOpen + 1 : 1; step < from; step++) {
                if (menu != null && step >= menu.first() && step <= menu.last()) {
                    if (step == menu.first()) {
                        out.addAll(menuSteps(menu, recorded));
                    }
                    continue;
                }
                out.add(step(lines, at, step, data, members.get(0), columnOfStep));
            }
            List<RowRef> rows = new ArrayList<>();
            for (int n = 0; n < members.size(); n++) {
                int r = members.get(n);
                out.add("    # data row " + (r + 1));
                List<Integer> mine = new ArrayList<>();
                if (n > 0) {
                    for (String text : AutoStep.NEW_LINE.lines(overrides,
                            Map.of("field", anchor.label(), "window", anchor.window()))) {
                        out.add(text);
                        mine.add(out.size());
                    }
                }
                Map<String, String> values = new LinkedHashMap<>();
                for (int step = from; step <= to; step++) {
                    out.add(step(lines, at, step, data, r, columnOfStep));
                    mine.add(out.size());
                    Integer c = columnOfStep.get(step);
                    if (c != null) {
                        values.put(data.columns().get(c), data.rows().get(r).get(c));
                    }
                }
                // a rejected value stops the group here, before anything is saved
                for (String text : AutoStep.ROW_CHECK.lines(overrides, Map.of())) {
                    out.add(text);
                    mine.add(out.size());
                }
                rows.add(new RowRef(r + 1, values, mine));
            }
            out.addAll(AutoStep.LAST_LINE.lines(overrides, Map.of()));
            int commitLine = 0;
            int savedLine = 0;
            for (int step = to + 1; step <= at.size(); step++) {
                String text = step(lines, at, step, data, members.get(0), columnOfStep);
                if (menu != null) { // the Navigator window title carries the responsibility
                    text = text.replace("\"Navigator - " + recorded.responsibility() + "\"", "\"Navigator - " + menu.responsibility() + "\"");
                }
                out.add(text);
                if (commitLine == 0 && COMMIT.matcher(lines.get(at.get(step - 1)).trim()).matches()) {
                    commitLine = out.size();
                    List<String> check = AutoStep.SAVE_CHECK.lines(overrides, Map.of());
                    out.addAll(check);
                    savedLine = check.isEmpty() ? 0 : out.size(); // 0: not confirmed, reported as "Check in EBS"
                }
            }
            out.add("");
            result.add(new Group(group.getKey(), scenario, headerLine, rows, commitLine, savedLine));
        }
        return new Expanded(String.join("\n", out), result);
    }

    private static int column(DataSheet data, String name) {
        int column = data.columns().indexOf(name);
        if (column < 0) {
            throw new IllegalArgumentException("The file has no column '" + name + "'. It has: " + data.columns());
        }
        return column;
    }

    /** The scenario's own tags and its header line. */
    private static List<String> scenarioHeader(List<String> lines, int line) {
        int tags = line - 1;
        while (tags > 0 && lines.get(tags - 1).trim().startsWith("@")) {
            tags--;
        }
        return lines.subList(tags, line);
    }

    private static String step(List<String> lines, List<Integer> at, int step, DataSheet data, int row, Map<Integer, Integer> columnOfStep) {
        String text = lines.get(at.get(step - 1));
        Integer column = columnOfStep.get(step);
        if (column == null) {
            return text;
        }
        Matcher m = ENTER.matcher(text.trim());
        if (!m.matches()) {
            throw new IllegalStateException("Not a field step: " + text);
        }
        int indent = text.indexOf(text.trim());
        String t = text.trim();
        return text.substring(0, indent) + t.substring(0, m.start(1)) + data.rows().get(row).get(column) + t.substring(m.end(1));
    }

    /** Everything up to the first scenario (tags, Feature, Background), then this scenario's tags and header. */
    private static List<String> header(List<String> lines, int line) {
        int first = 0;
        while (first < lines.size() && !lines.get(first).trim().startsWith("Scenario")) {
            first++;
        }
        while (first > 0 && lines.get(first - 1).trim().startsWith("@")) {
            first--;
        }
        List<String> out = new ArrayList<>(lines.subList(0, first));
        out.addAll(scenarioHeader(lines, line));
        return out;
    }

    private static List<Integer> stepLines(List<String> lines, int line) {
        if (line < 1 || line > lines.size() || !lines.get(line - 1).trim().startsWith("Scenario:")) {
            throw new IllegalArgumentException("Only a plain Scenario can run with a data file");
        }
        List<Integer> out = new ArrayList<>();
        for (int i = line; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (t.startsWith("@") || t.startsWith("Scenario") || t.startsWith("Rule:") || t.startsWith("Examples")) {
                break;
            }
            if (t.startsWith("|") || t.startsWith("\"\"\"")) {
                throw new IllegalArgumentException("Scenarios with tables or doc strings cannot run with a data file");
            }
            if (STEP.matcher(t).matches()) {
                out.add(i);
            }
        }
        return out;
    }
}
