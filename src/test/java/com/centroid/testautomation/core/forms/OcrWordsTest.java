package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

public class OcrWordsTest {

    private static String row(int block, int line, int word, int left, int top, String text) {
        return String.join("\t", "5", "1", Integer.toString(block), "1", Integer.toString(line), Integer.toString(word),
                Integer.toString(left), Integer.toString(top), "40", "12", "90", text);
    }

    @Test
    public void findsSingleAndMultiWordLabelsAndIgnoresPunctuationAndCase() {
        String tsv = "header\n" + row(1, 1, 1, 10, 5, "Query") + "\n" + row(1, 1, 2, 60, 5, "By") + "\n"
                + row(1, 1, 3, 90, 5, "Example") + "\n" + row(2, 1, 1, 200, 80, "Run...");
        List<int[]> multi = OcrWords.find(tsv, "query by example");
        assertEquals(1, multi.size());
        assertArrayEquals(new int[] {10, 5, 120, 12}, multi.get(0));
        assertEquals(1, OcrWords.find(tsv, "Run").size());
        assertEquals(0, OcrWords.find(tsv, "Example Run").size());
    }

    private static String word(int line, int left, int width, String text) {
        return String.join("\t", "5", "1", "1", "1", Integer.toString(line), "1", Integer.toString(left), "5",
                Integer.toString(width), "12", "90", text);
    }

    @Test
    public void namesTheMenuItemUnderThePointerAndKeepsMenuBarWordsApart() {
        String tsv = "header\n" + word(1, 10, 30, "File") + "\n" + word(1, 70, 30, "Edit") + "\n" + word(1, 130, 40, "View") + "\n"
                + word(2, 20, 50, "Query") + "\n" + word(2, 76, 20, "By") + "\n" + word(2, 102, 60, "Example") + "\n"
                + word(3, 20, 40, "Run");
        assertEquals("Edit", OcrWords.phraseAt(tsv, 80, 10));
        assertEquals("Query By Example", OcrWords.phraseAt(tsv, 110, 11));
        assertEquals("", OcrWords.phraseAt(tsv, 400, 300));
    }
}
