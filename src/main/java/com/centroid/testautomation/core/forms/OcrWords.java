package com.centroid.testautomation.core.forms;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Finds a text (one or more words) in Tesseract's TSV output and returns its bounding boxes in image pixels. */
public final class OcrWords {

    private OcrWords() {
    }

    private record Word(String line, String text, int left, int top, int width, int height) {
    }

    /** @return boxes {@code {left, top, width, height}} of every place where {@code label} appears as consecutive words */
    public static List<int[]> find(String tsv, String label) {
        List<String> wanted = tokens(label);
        List<int[]> hits = new ArrayList<>();
        if (wanted.isEmpty() || tsv == null) {
            return hits;
        }
        List<Word> words = new ArrayList<>();
        for (String row : tsv.split("\n")) {
            String[] c = row.split("\t", -1);
            if (c.length < 12 || !"5".equals(c[0])) {
                continue;
            }
            try {
                String norm = normalise(c[11]);
                if (!norm.isEmpty()) {
                    words.add(new Word(c[2] + "." + c[3] + "." + c[4], norm, Integer.parseInt(c[6]), Integer.parseInt(c[7]),
                            Integer.parseInt(c[8]), Integer.parseInt(c[9])));
                }
            } catch (NumberFormatException ignored) {
                // damaged row
            }
        }
        for (int i = 0; i + wanted.size() <= words.size(); i++) {
            boolean ok = true;
            int l = Integer.MAX_VALUE;
            int t = Integer.MAX_VALUE;
            int r = 0;
            int b = 0;
            for (int k = 0; k < wanted.size() && ok; k++) {
                Word w = words.get(i + k);
                ok = w.text().equals(wanted.get(k)) && w.line().equals(words.get(i).line());
                l = Math.min(l, w.left());
                t = Math.min(t, w.top());
                r = Math.max(r, w.left() + w.width());
                b = Math.max(b, w.top() + w.height());
            }
            if (ok) {
                hits.add(new int[] {l, t, r - l, b - t});
            }
        }
        return hits;
    }

    private record Raw(String line, String text, int left, int top, int width, int height) {
        int right() {
            return left + width;
        }

        double dist(int x, int y) {
            double dx = x < left ? left - x : Math.max(0, x - right());
            double dy = y < top ? top - y : Math.max(0, y - (top + height));
            return Math.hypot(dx, dy);
        }
    }

    /**
     * The text the user clicked: the word nearest to {@code (x, y)} (image pixels, must be within about one text height)
     * plus the words next to it on the same line, so "Query By Example" is returned whole. Menu bars are not merged:
     * words are joined only while the gap between them is no wider than a normal word space.
     *
     * @return the phrase, or an empty string when nothing readable is at that point
     */
    public static String phraseAt(String tsv, int x, int y) {
        List<Raw> words = new ArrayList<>();
        if (tsv == null) {
            return "";
        }
        for (String row : tsv.split("\n")) {
            String[] c = row.split("\t", -1);
            if (c.length < 12 || !"5".equals(c[0])) {
                continue;
            }
            try {
                String text = c[11].replaceAll("[^\\p{L}\\p{N}%&'._-]", "").trim();
                if (text.isEmpty() || Double.parseDouble(c[10]) < 30) {
                    continue;
                }
                words.add(new Raw(c[1] + "." + c[2] + "." + c[3] + "." + c[4], text, Integer.parseInt(c[6]),
                        Integer.parseInt(c[7]), Integer.parseInt(c[8]), Integer.parseInt(c[9])));
            } catch (NumberFormatException ignored) {
                // damaged row
            }
        }
        int best = -1;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < words.size(); i++) {
            Raw w = words.get(i);
            double d = w.dist(x, y);
            if (d <= Math.max(6, w.height()) && d < bestDist) {
                best = i;
                bestDist = d;
            }
        }
        if (best < 0) {
            return "";
        }
        int from = best;
        int to = best;
        while (from > 0 && joins(words.get(from - 1), words.get(from))) {
            from--;
        }
        while (to + 1 < words.size() && joins(words.get(to), words.get(to + 1))) {
            to++;
        }
        StringBuilder s = new StringBuilder();
        for (int i = from; i <= to; i++) {
            s.append(s.length() == 0 ? "" : " ").append(words.get(i).text());
        }
        return s.toString();
    }

    private static boolean joins(Raw left, Raw right) {
        int gap = right.left() - left.right();
        // only tightly set words join ("Query By Example"); neighbouring tabs and buttons are spaced like words, so they stay apart
        double charWidth = left.width() / (double) Math.max(1, left.text().length());
        return left.line().equals(right.line()) && gap >= -2 && gap <= Math.max(3, charWidth * 0.6);
    }

    private static List<String> tokens(String label) {
        List<String> out = new ArrayList<>();
        for (String p : label.trim().split("\\s+")) {
            String n = normalise(p);
            if (!n.isEmpty()) {
                out.add(n);
            }
        }
        return out;
    }

    static String normalise(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }
}
