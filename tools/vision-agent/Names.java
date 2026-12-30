import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Responsibility, function and menu names: which real one a typed name means, and the ones read from EBS
 * (navigation.json), which the page suggests. A name is corrected only when exactly one real name is a small typo
 * away. Anything else is for the person to choose, because a near name can be another organization.
 */
final class Names {
    static final Path FILE = Store.HOME.resolve("navigation.json");

    /** What separates the levels of a menu path, as NavigatorMenu reads it. */
    static final String LEVELS = "->|→|>|›";

    /** Case, punctuation and spacing are not differences. */
    static String plain(String name) {
        return name.toLowerCase().replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    /** The real name that is meant: the same one, else the only one a typo away; empty when that is not certain. */
    static Optional<String> match(String wanted, Collection<String> offered) {
        List<String> real = offered.stream().map(String::trim).distinct().toList();
        for (String name : real) if (name.equalsIgnoreCase(wanted.trim())) return Optional.of(name);
        List<String> near = real.stream().filter(n -> plain(n).equals(plain(wanted))).toList();
        if (near.isEmpty()) near = real.stream().filter(n -> typo(plain(wanted), plain(n))).toList();
        return near.size() == 1 ? Optional.of(near.get(0)) : Optional.empty();
    }

    /**
     * The same words with small slips: none in a word of up to 3 letters or with a digit, one in a word of up to 7,
     * two in a longer one, three in all. A missing or extra word is not a typo.
     */
    static boolean typo(String wanted, String real) {
        String[] a = wanted.split(" "), b = real.split(" ");
        if (a.length != b.length) return false;
        int all = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i].equals(b[i])) continue;
            int length = Math.max(a[i].length(), b[i].length()), slips = distance(a[i], b[i]);
            if ((a[i] + b[i]).matches(".*\\d.*") || length <= 3 || slips > (length <= 7 ? 1 : 2)) return false;
            all += slips;
        }
        return all <= 3;
    }

    /** Letters to add, drop or change, with two swapped neighbours counting as one. */
    static int distance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++) for (int j = 1; j <= b.length(); j++) {
            int same = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
            d[i][j] = Math.min(Math.min(d[i - 1][j], d[i][j - 1]) + 1, d[i - 1][j - 1] + same);
            if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1))
                d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
        }
        return d[a.length()][b.length()];
    }

    /** The names most like the wanted one, to choose from: shared words first, then fewest different letters. */
    static List<String> closest(String wanted, Collection<String> offered, int most) {
        List<String> words = Arrays.stream(plain(wanted).split(" ")).filter(w -> w.length() > 2).toList();
        return offered.stream().map(String::trim).distinct().sorted(Comparator
                .<String>comparingLong(n -> -words.stream().filter(w -> plain(n).contains(w)).count())
                .thenComparingInt(n -> distance(plain(wanted), plain(n)))).limit(most).toList();
    }

    /**
     * The heading of the second column in list rows that read "first value Heading:value": the capitalized words
     * before the last colon that every row ends with. Empty when the rows have one column.
     */
    static String column(List<String> rows) {
        List<String> shared = null;
        for (String row : rows) {
            int colon = row.lastIndexOf(':');
            if (colon < 0) return "";
            String[] words = row.substring(0, colon).trim().split(" +");
            List<String> tail = new ArrayList<>();
            // The first word is never the heading: a row starts with its first column.
            for (int i = words.length - 1; i > 0 && words[i].matches("\\p{Lu}[\\p{L}-]*"); i--) tail.add(0, words[i]);
            if (shared == null) shared = tail;
            while (!shared.isEmpty() && (tail.size() < shared.size()
                    || !tail.subList(tail.size() - shared.size(), tail.size()).equals(shared))) shared.remove(0);
        }
        return shared == null ? "" : String.join(" ", shared);
    }

    /** The rows without the column of that heading and what follows it. */
    static List<String> firstColumn(List<String> rows, String header) {
        if (header.isEmpty()) return rows;
        Pattern rest = Pattern.compile("\\s+" + Pattern.quote(header) + ":.*$");
        return rows.stream().map(row -> rest.matcher(row).replaceFirst("").trim()).toList();
    }

    /** A name a run used in place of the one it was given: what it names, the given one, the real one. */
    record Correction(String what, String from, String to) {}

    /**
     * Puts the real name where the skill has the given one: its Responsibility, or a level of its Function or Menu
     * ("A > B"), and a Window named after that function. Returns what changed, as "Field: old -> new".
     */
    static List<String> update(JsonObject skill, Correction c) {
        List<String> changed = new ArrayList<>();
        for (String key : c.what().equals("responsibility") ? List.of("responsibility") : List.of("function", "menu", "window")) {
            if (!skill.has(key)) continue;
            String old = skill.get(key).getAsString();
            List<String> levels = new ArrayList<>();
            boolean found = false;
            for (String level : key.equals("responsibility") || key.equals("window") ? new String[] {old} : old.split(LEVELS)) {
                boolean same = level.trim().equalsIgnoreCase(c.from().trim());
                found |= same;
                levels.add(same ? c.to() : level.trim());
            }
            if (!found) continue;
            skill.addProperty(key, String.join(" > ", levels));
            changed.add(capital(key) + ": " + old + " -> " + skill.get(key).getAsString());
        }
        return changed;
    }

    private static String capital(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** The notes with the given name replaced where it stands whole, not as a part of a longer word. */
    static String renamed(String notes, Correction c) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(c.from()) + "(?![\\p{L}\\p{N}])", Pattern.CASE_INSENSITIVE)
                .matcher(notes).replaceAll(Matcher.quoteReplacement(c.to()));
    }

    /** {"responsibilities": [...], "functions": {"responsibility": [...]}}; empty until the names have been read. */
    static JsonObject saved() {
        try {
            return JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
        } catch (IOException | RuntimeException e) {
            return new JsonObject();
        }
    }

    static void saveResponsibilities(Collection<String> names) throws IOException {
        JsonObject all = saved();
        all.add("responsibilities", array(names));
        write(all);
    }

    static void saveFunctions(String responsibility, Collection<String> names) throws IOException {
        if (responsibility.isEmpty()) return;
        JsonObject all = saved();
        if (!all.has("functions")) all.add("functions", new JsonObject());
        all.getAsJsonObject("functions").add(responsibility, array(names));
        write(all);
    }

    private static JsonArray array(Collection<String> names) {
        JsonArray out = new JsonArray();
        names.forEach(out::add);
        return out;
    }

    private static void write(JsonObject all) throws IOException {
        Files.writeString(FILE, new GsonBuilder().setPrettyPrinting().create().toJson(all));
    }
}
