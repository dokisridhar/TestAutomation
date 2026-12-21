package com.centroid.testautomation.core.learn;

/** One piece of learned knowledge. {@code state} only moves heuristic -> confirmed, or to suspect on failure. */
public record LearnedEntry(String value, State state, int hits, String firstSeen, String lastUsed) {

    public enum State { HEURISTIC, CONFIRMED, SUSPECT }

    /** Serialises as {@code state;hits;first;last;value} (value last so it may contain ';'). */
    String encode() {
        return state + ";" + hits + ";" + firstSeen + ";" + lastUsed + ";" + value;
    }

    static LearnedEntry decode(String raw) {
        String[] p = raw.split(";", 5);
        if (p.length < 5) {
            throw new IllegalArgumentException("Malformed learned entry: " + raw);
        }
        return new LearnedEntry(p[4], State.valueOf(p[0]), Integer.parseInt(p[1]), p[2], p[3]);
    }
}
