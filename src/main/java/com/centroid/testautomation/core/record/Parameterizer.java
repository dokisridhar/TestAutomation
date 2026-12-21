package com.centroid.testautomation.core.record;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns one quoted value in a scenario into a list of items, in one of two ways. Pure text rewriting of a revision
 * working copy (see {@link Revisions}); the live feature is never touched.
 *
 * <ul>
 *   <li>{@link Mode#OUTLINE}: the scenario becomes a {@code Scenario Outline} with an {@code Examples} table, so every
 *       item runs as its own scenario (own login, own report entry).</li>
 *   <li>{@link Mode#SESSION}: the chosen block of steps is repeated once per item inside the same scenario, so the
 *       items run one after the other in one session (one login, one Forms window). No new step glue is needed.</li>
 * </ul>
 */
public final class Parameterizer {

    public enum Mode { OUTLINE, SESSION }

    public static final int MAX_ITEMS = 200;
    private static final Pattern PARAM = Pattern.compile("[a-z][a-z0-9_]{0,30}");
    private static final Pattern BAD_ITEM = Pattern.compile("[\"|<>\\\\\\r\\n]");
    private static final String[] STOPS = {"@", "Scenario", "Examples", "Rule:", "Feature:", "Background:"};

    private Parameterizer() {
    }

    /** Splits the text box content (one item per line), trims, drops blanks and repeats, and rejects unsafe characters. */
    public static List<String> parseItems(String raw) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String line : (raw == null ? "" : raw).split("\\R")) {
            String item = line.trim();
            if (item.isEmpty()) {
                continue;
            }
            if (BAD_ITEM.matcher(item).find()) {
                throw new IllegalArgumentException("Item \"" + item + "\" contains a character that cannot be used (a quote, | < > or backslash)");
            }
            out.add(item);
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("Enter at least one item (one per line)");
        }
        if (out.size() > MAX_ITEMS) {
            throw new IllegalArgumentException("At most " + MAX_ITEMS + " items");
        }
        return new ArrayList<>(out);
    }

    /**
     * Rewrites the revision working copy in place.
     *
     * @param line   1-based line of the {@code Scenario:} header (as listed by the feature catalog)
     * @param from   first step of the scenario to use, 1-based (Background steps are not counted)
     * @param to     last step to use, inclusive
     * @param value  the quoted value to replace, without quotes; must occur in a selected step
     * @param param  column name for {@link Mode#OUTLINE}
     */
    public static void apply(Path root, String feature, int line, int from, int to, String value, String param,
                             List<String> items, Mode mode) throws IOException {
        apply(root, feature, line, from, to, value, param, items, mode, "");
    }

    /** @param between in {@link Mode#SESSION}: a Forms key pressed after each item but the last, e.g. F11 to return to the Find window */
    public static void apply(Path root, String feature, int line, int from, int to, String value, String param,
                             List<String> items, Mode mode, String between) throws IOException {
        apply(root, feature, line, from, to, value, param, items, mode, between, 0);
    }

    /**
     * @param checkAfter 0 for none; otherwise the number (within the selected steps) of the step after which the Forms status
     *                   bar is read. No data or an error there skips the rest of that item (conditional loop).
     */
    public static void apply(Path root, String feature, int line, int from, int to, String value, String param,
                             List<String> items, Mode mode, String between, int checkAfter) throws IOException {
        Path file = root.resolve("recordings/revisions").resolve(feature).normalize();
        if (!file.startsWith(root.resolve("recordings/revisions")) || !Files.isRegularFile(file)) {
            throw new IOException("No revision in progress for " + feature + ". Use Revise on the feature first.");
        }
        String text = Files.readString(file, StandardCharsets.UTF_8);
        Files.writeString(file, rewrite(text, line, from, to, value, param, items, mode, between, checkAfter), StandardCharsets.UTF_8);
    }

    static String rewrite(String text, int line, int from, int to, String value, String param, List<String> items, Mode mode) {
        return rewrite(text, line, from, to, value, param, items, mode, "");
    }

    static String rewrite(String text, int line, int from, int to, String value, String param, List<String> items, Mode mode,
                          String between) {
        return rewrite(text, line, from, to, value, param, items, mode, between, 0);
    }

    static String rewrite(String text, int line, int from, int to, String value, String param, List<String> items, Mode mode,
                          String between, int checkAfter) {
        String key = between == null ? "" : between.trim();
        if (!key.isEmpty()) {
            if (mode != Mode.SESSION) {
                throw new IllegalArgumentException("A key between items only applies to One session");
            }
            if (BAD_ITEM.matcher(key).find()) {
                throw new IllegalArgumentException("The key contains a character that cannot be used");
            }
            com.centroid.testautomation.core.forms.KeyNames.parse(key); // a name the replay cannot send fails here, not mid-run
        }
        if (checkAfter < 0 || checkAfter > to - from + 1) {
            throw new IllegalArgumentException("The status bar check must come after one of the selected steps (1 to " + (to - from + 1) + ")");
        }
        if (value == null || value.isBlank() || BAD_ITEM.matcher(value).find()) {
            throw new IllegalArgumentException("Pick the quoted value to replace");
        }
        if (mode == Mode.OUTLINE && !PARAM.matcher(param == null ? "" : param).matches()) {
            throw new IllegalArgumentException("Column name must be lower-case letters, digits or _ and start with a letter");
        }
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("Enter at least one item");
        }
        List<String> lines = new ArrayList<>(List.of(text.split("\\R", -1)));
        int h = line - 1;
        if (h < 0 || h >= lines.size()) {
            throw new IllegalArgumentException("Scenario not found at line " + line);
        }
        String header = lines.get(h).trim();
        if (header.startsWith("Scenario Outline:")) {
            throw new IllegalArgumentException("This scenario is already a Scenario Outline");
        }
        if (!header.startsWith("Scenario:")) {
            throw new IllegalArgumentException("Line " + line + " is not a Scenario. The working copy changed: reopen the scenario list");
        }
        int end = lines.size();
        for (int i = h + 1; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (t.contains("\"\"\"")) {
                throw new IllegalArgumentException("Scenarios with doc strings are not supported");
            }
            if (startsWithAny(t)) {
                end = i;
                break;
            }
        }
        while (end > h + 1 && lines.get(end - 1).isBlank()) {
            end--; // keep the blank lines after the scenario where they are
        }
        List<Integer> stepAt = new ArrayList<>();
        for (int i = h + 1; i < end; i++) {
            if (isStep(lines.get(i).trim())) {
                stepAt.add(i);
            }
        }
        if (from < 1 || to < from || to > stepAt.size()) {
            throw new IllegalArgumentException("Steps " + from + " to " + to + " are outside the scenario (" + stepAt.size() + " steps)");
        }
        int blockStart = stepAt.get(from - 1);
        int blockEnd = to < stepAt.size() ? stepAt.get(to) : end;
        String quoted = "\"" + value + "\"";
        if (lines.subList(blockStart, blockEnd).stream().noneMatch(l -> l.contains(quoted))) {
            throw new IllegalArgumentException("The value " + quoted + " does not appear in the selected steps");
        }

        List<String> out = new ArrayList<>(lines.subList(0, blockStart));
        String indent = leading(lines.get(h));
        if (mode == Mode.OUTLINE) {
            out.set(h, lines.get(h).replaceFirst("Scenario:", "Scenario Outline:"));
            out.addAll(itemBlock(lines.subList(blockStart, blockEnd), quoted, "\"<" + param + ">\"", checkAfter));
            out.addAll(lines.subList(blockEnd, end));
            out.add("");
            out.add(indent + "  Examples:");
            out.add(indent + "    | " + param + " |");
            for (String item : items) {
                out.add(indent + "    | " + item + " |");
            }
        } else {
            for (int n = 0; n < items.size(); n++) {
                String item = items.get(n);
                out.add(leading(lines.get(blockStart)) + "# item: " + item);
                List<String> body = itemBlock(lines.subList(blockStart, blockEnd), quoted, "\"" + item + "\"", checkAfter);
                // the key between items sits inside the guarded part, so a skipped item does not press it
                int finishAt = body.get(body.size() - 1).contains("the user finishes the item") ? body.size() - 1 : body.size();
                out.addAll(body.subList(0, finishAt));
                if (!key.isEmpty() && n < items.size() - 1) {
                    out.add(leading(lines.get(blockStart)) + "And in Forms the user presses \"" + key + "\"");
                }
                out.addAll(body.subList(finishAt, body.size()));
            }
            out.addAll(lines.subList(blockEnd, end));
        }
        out.addAll(lines.subList(end, lines.size()));
        return String.join("\n", out);
    }

    /**
     * The item's steps with the value replaced. With {@code checkAfter > 0} the item is wrapped as a conditional loop:
     * "begins item", the steps, a status bar checkpoint after the chosen step, then (last line) "finishes the item".
     */
    private static List<String> itemBlock(List<String> block, String quoted, String replacement, int checkAfter) {
        List<String> out = new ArrayList<>();
        String indent = leading(block.get(0));
        String item = replacement;
        // an item that names a captured value ({po[3]}) is always wrapped: a slot with no value must skip, not fail
        boolean wrap = checkAfter > 0 || replacement.contains("{");
        if (wrap) {
            out.add(indent + "When the user begins item " + item);
        }
        int step = 0;
        for (String l : block) {
            out.add(l.replace(quoted, replacement));
            if (checkAfter > 0 && isStep(l.trim()) && ++step == checkAfter) {
                out.add(indent + "And the user skips the rest of the item if the Forms status bar reports no data or an error");
            }
        }
        if (wrap) {
            out.add(indent + "And the user finishes the item");
        }
        return out;
    }

    // ------------------------------------------------- add the check to item blocks that already exist

    private static final Pattern RECORDED_MARK = Pattern.compile("^\\s*#\\s*---\\s*loop body,\\s*item\\s+([^:]+?)\\s*:.*$");
    private static final Pattern SESSION_MARK = Pattern.compile("^\\s*#\\s*item:\\s*(.+?)\\s*$");

    /** One existing per-item block: the comment line that starts it, its item, and the text of its steps. */
    public record ItemBlock(String item, List<String> steps) {
    }

    private record Found(int mark, int first, int lastExclusive, String item, List<Integer> stepAt) {
    }

    private static String markItem(String line) {
        java.util.regex.Matcher a = RECORDED_MARK.matcher(line);
        if (a.matches()) {
            return a.group(1);
        }
        java.util.regex.Matcher b = SESSION_MARK.matcher(line);
        return b.matches() ? b.group(1) : null;
    }

    private static List<Found> findBlocks(List<String> lines, int h) {
        int end = lines.size();
        for (int i = h + 1; i < lines.size(); i++) {
            if (startsWithAny(lines.get(i).trim())) {
                end = i;
                break;
            }
        }
        while (end > h + 1 && lines.get(end - 1).isBlank()) {
            end--;
        }
        List<Integer> marks = new ArrayList<>();
        for (int i = h + 1; i < end; i++) {
            if (markItem(lines.get(i)) != null) {
                marks.add(i);
            }
        }
        List<Found> out = new ArrayList<>();
        for (int n = 0; n < marks.size(); n++) {
            int from = marks.get(n);
            int to = n + 1 < marks.size() ? marks.get(n + 1) : end;
            List<Integer> steps = new ArrayList<>();
            for (int i = from + 1; i < to; i++) {
                if (isStep(lines.get(i).trim())) {
                    steps.add(i);
                }
            }
            if (!steps.isEmpty()) {
                out.add(new Found(from, steps.get(0), steps.get(steps.size() - 1) + 1, markItem(lines.get(from)), steps));
            }
        }
        return out;
    }

    private static int scenarioHeader(List<String> lines, int line) {
        int h = line - 1;
        if (h < 0 || h >= lines.size() || !lines.get(h).trim().startsWith("Scenario:")) {
            throw new IllegalArgumentException("Scenario not found at line " + line + ". Reopen the scenario list");
        }
        return h;
    }

    /** The per-item blocks already in a scenario (recorded "# --- loop body, item X" or "# item: X" comments). */
    public static List<ItemBlock> itemBlocks(String text, int line) {
        List<String> lines = List.of(text.split("\\R", -1));
        List<ItemBlock> out = new ArrayList<>();
        for (Found f : findBlocks(lines, scenarioHeader(lines, line))) {
            out.add(new ItemBlock(f.item(), f.stepAt().stream().map(i -> lines.get(i).trim()).toList()));
        }
        return out;
    }

    /**
     * Wraps every existing item block as a conditional loop without re-entering the items: "begins item", the steps, the
     * status bar checkpoint after step {@code checkAfter} of the block, "finishes the item". Blocks that already have it
     * are left as they are.
     */
    public static String addChecks(String text, int line, int checkAfter) {
        List<String> lines = new ArrayList<>(List.of(text.split("\\R", -1)));
        List<Found> blocks = findBlocks(lines, scenarioHeader(lines, line));
        if (blocks.isEmpty()) {
            throw new IllegalArgumentException("No per-item blocks found in this scenario (looking for \"# --- loop body, item X\" or \"# item: X\" comments)");
        }
        int min = blocks.stream().mapToInt(b -> b.stepAt().size()).min().orElse(0);
        if (checkAfter < 1 || checkAfter > min) {
            throw new IllegalArgumentException("Pick the step after which the status bar is read (1 to " + min + ")");
        }
        for (int n = blocks.size() - 1; n >= 0; n--) {
            Found b = blocks.get(n);
            if (lines.subList(b.mark(), b.lastExclusive()).stream().anyMatch(l -> l.contains("the user begins item"))) {
                continue;
            }
            String indent = leading(lines.get(b.first()));
            lines.add(b.lastExclusive(), indent + "And the user finishes the item");
            lines.add(b.stepAt().get(checkAfter - 1) + 1,
                    indent + "And the user skips the rest of the item if the Forms status bar reports no data or an error");
            lines.add(b.mark() + 1, indent + "When the user begins item \"" + b.item() + "\"");
        }
        return String.join("\n", lines);
    }

    public static void addChecks(Path root, String feature, int line, int checkAfter) throws IOException {
        Path file = root.resolve("recordings/revisions").resolve(feature).normalize();
        if (!file.startsWith(root.resolve("recordings/revisions")) || !Files.isRegularFile(file)) {
            throw new IOException("No revision in progress for " + feature + ". Use Revise on the feature first.");
        }
        Files.writeString(file, addChecks(Files.readString(file, StandardCharsets.UTF_8), line, checkAfter), StandardCharsets.UTF_8);
    }

    public static List<ItemBlock> itemBlocks(Path root, String feature, int line) throws IOException {
        Path file = root.resolve("recordings/revisions").resolve(feature).normalize();
        if (!file.startsWith(root.resolve("recordings/revisions")) || !Files.isRegularFile(file)) {
            throw new IOException("No revision in progress for " + feature);
        }
        return itemBlocks(Files.readString(file, StandardCharsets.UTF_8), line);
    }

    private static boolean startsWithAny(String t) {
        for (String s : STOPS) {
            if (t.startsWith(s)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isStep(String t) {
        return t.startsWith("Given ") || t.startsWith("When ") || t.startsWith("Then ") || t.startsWith("And ")
                || t.startsWith("But ") || t.startsWith("* ");
    }

    private static String leading(String s) {
        int i = 0;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return s.substring(0, i);
    }
}
