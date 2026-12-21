package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

public class LabelCorrectorTest {

    private static final Set<String> VOCAB = Set.of("intransit", "reason", "reference", "transaction", "type", "distributions");

    private static String fix(String label) {
        return LabelCorrector.correct(label, Map.of("lot / serial", "Lot / Serial", "oracel", "Oracle"), VOCAB);
    }

    @Test
    public void snapsAMisreadWordToTheOnlyKnownWordNearIt() {
        assertEquals("Intransit", fix("Intransft"));
        assertEquals("Transaction Type", fix("Transacton Type"));
        assertEquals("Distributions", fix("Dlstributions"));
    }

    @Test
    public void leavesGoodAmbiguousShortAndNumericWordsAlone() {
        assertEquals("Reason", fix("Reason"));
        assertEquals("Find", fix("Find"));
        assertEquals("AS18947", fix("AS18947"));
        assertEquals("Zebra", fix("Zebra"));
    }

    @Test
    public void yourCorrectionsWinOverSpellSnapping() {
        assertEquals("Lot / Serial", fix("lot / serial"));
        assertEquals("Oracle Applications", fix("Oracel Applications"));
    }

    @Test
    public void editDistanceCountsSwapsAsOneEdit() {
        assertEquals(1, LabelCorrector.distance("recieve", "receive", 2));
        assertEquals(3, LabelCorrector.distance("abc", "xyz", 2));
    }
}
