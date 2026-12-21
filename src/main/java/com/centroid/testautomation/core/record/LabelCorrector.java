package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.forms.FormsSnapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Repairs the spelling of a control name that OCR or a vision model read. Two steps, both explicit and local:
 * <ol>
 *   <li><b>Your corrections</b> - {@code src/test/resources/forms-label-corrections.txt}, lines {@code wrong => right}
 *       (whole label, or a single word). This is the manual override: add a line and every later recording uses it.</li>
 *   <li><b>Spell-snapping to known words</b> - each word is compared with a vocabulary of words really seen in this
 *       application (the Forms agent's labels while recording, {@code forms-vocabulary.txt}, labels of earlier
 *       recordings). A word one or two edits away from exactly one known word is replaced by it ("Intransft" ->
 *       "Intransit"). Short words, known words and ambiguous matches are left alone, so a good reading is never changed.</li>
 * </ol>
 * It is the same idea as a Python spell-checker (edit distance to a dictionary), but the dictionary is the application's
 * own vocabulary, which is far more accurate for screen text than an English word list.
 */
public final class LabelCorrector {

    private static final Logger LOG = LoggerFactory.getLogger(LabelCorrector.class);
    static final Path CORRECTIONS = Path.of("src/test/resources/forms-label-corrections.txt");
    static final Path VOCABULARY = Path.of("src/test/resources/forms-vocabulary.txt");
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();

    private LabelCorrector() {
    }

    /** Adds the words of the labels the agent reports to the vocabulary used for the rest of this run. */
    public static void learn(FormsSnapshot snapshot) {
        for (FormsSnapshot.Element e : snapshot.elements()) {
            if (e.label() != null && !"WINDOW".equals(e.kind())) {
                learnText(e.label());
            }
        }
    }

    static void learnText(String text) {
        for (String w : words(text)) {
            if (w.length() >= 4) {
                SEEN.add(w);
            }
        }
    }

    /** @return the corrected label (the same text when nothing needed fixing) */
    public static String correct(String label) {
        return correct(label, load(CORRECTIONS, true), vocabulary());
    }

    static String correct(String label, Map<String, String> corrections, Set<String> vocabulary) {
        if (label == null || label.isBlank()) {
            return label;
        }
        String whole = corrections.get(label.trim().toLowerCase(Locale.ROOT));
        if (whole != null) {
            return whole;
        }
        List<String> out = new ArrayList<>();
        for (String token : label.trim().split("\\s+")) {
            String fixed = corrections.get(token.toLowerCase(Locale.ROOT));
            out.add(fixed != null ? fixed : snap(token, vocabulary));
        }
        String result = String.join(" ", out);
        if (!result.equals(label.trim())) {
            LOG.info("Label '{}' corrected to '{}'", label, result);
        }
        return result;
    }

    private static String snap(String token, Set<String> vocabulary) {
        String word = token.replaceAll("[^\\p{L}\\p{N}]", "");
        if (word.length() < 4 || vocabulary.contains(word.toLowerCase(Locale.ROOT)) || word.chars().anyMatch(Character::isDigit)) {
            return token;
        }
        int allowed = word.length() >= 8 ? 2 : 1;
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        boolean tie = false;
        for (String known : vocabulary) {
            if (Math.abs(known.length() - word.length()) > allowed) {
                continue;
            }
            int d = distance(word.toLowerCase(Locale.ROOT), known, allowed);
            if (d <= allowed && d < bestDistance) {
                best = known;
                bestDistance = d;
                tie = false;
            } else if (d == bestDistance && best != null && !known.equals(best)) {
                tie = true;
            }
        }
        if (best == null || tie) {
            return token;
        }
        String cased = Character.isUpperCase(word.charAt(0)) ? Character.toUpperCase(best.charAt(0)) + best.substring(1) : best;
        return token.replace(word, cased);
    }

    /** Damerau-Levenshtein distance (insert, delete, replace, swap of neighbours); stops early past {@code limit}. */
    static int distance(String a, String b, int limit) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int rowMin = Integer.MAX_VALUE;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
                rowMin = Math.min(rowMin, d[i][j]);
            }
            if (rowMin > limit) {
                return limit + 1;
            }
        }
        return d[a.length()][b.length()];
    }

    private static Set<String> vocabulary() {
        Set<String> v = new TreeSet<>(SEEN);
        try {
            if (Files.isRegularFile(VOCABULARY)) {
                for (String line : Files.readAllLines(VOCABULARY, StandardCharsets.UTF_8)) {
                    if (!line.isBlank() && !line.startsWith("#")) {
                        words(line).stream().filter(w -> w.length() >= 4).forEach(v::add);
                    }
                }
            }
            Path recordings = Path.of("recordings");
            if (Files.isDirectory(recordings)) {
                try (var dirs = Files.list(recordings)) {
                    for (Path dir : (Iterable<Path>) dirs::iterator) {
                        Path tsv = dir.resolve("recording.tsv");
                        if (Files.isRegularFile(tsv)) {
                            for (String line : Files.readAllLines(tsv, StandardCharsets.UTF_8)) {
                                String[] c = line.split("\t", -1);
                                if (c.length > 5 && "FORMS".equals(c[1]) && !c[5].isBlank()) {
                                    words(c[5]).stream().filter(w -> w.length() >= 4).forEach(v::add);
                                }
                            }
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("Could not read the label vocabulary: {}", e.getMessage());
        }
        return v;
    }

    private static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        for (String w : text.split("[^\\p{L}\\p{N}]+")) {
            if (!w.isBlank()) {
                out.add(w.toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    /** Lines {@code wrong => right}, keys lower-cased; blank lines and {@code #} comments are skipped. */
    static Map<String, String> load(Path file, boolean lowerKeys) {
        Map<String, String> map = new LinkedHashMap<>();
        try {
            if (Files.isRegularFile(file)) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    int arrow = line.indexOf("=>");
                    if (line.isBlank() || line.startsWith("#") || arrow < 1) {
                        continue;
                    }
                    String key = line.substring(0, arrow).trim();
                    map.put(lowerKeys ? key.toLowerCase(Locale.ROOT) : key, line.substring(arrow + 2).trim());
                }
            }
        } catch (IOException e) {
            LOG.warn("Could not read {}: {}", file, e.getMessage());
        }
        return map;
    }
}
