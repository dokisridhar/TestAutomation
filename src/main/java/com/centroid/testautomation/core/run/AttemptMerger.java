package com.centroid.testautomation.core.run;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.centroid.testautomation.core.Json;

/**
 * Combines the Cucumber JSON of every attempt into one report so nothing is hidden: when there was more than one
 * attempt each feature is labelled {@code [attempt N]}, and attempts after the first say what was learned first.
 */
public final class AttemptMerger {

    private AttemptMerger() {
    }

    /** @param learnedBefore for each attempt (same order as {@code jsonFiles}), what was learned just before it */
    public static String merge(List<Path> jsonFiles, List<String> learnedBefore) throws IOException {
        List<Object> all = new ArrayList<>();
        boolean multi = jsonFiles.size() > 1;
        for (int i = 0; i < jsonFiles.size(); i++) {
            Path file = jsonFiles.get(i);
            if (file == null || !Files.isRegularFile(file)) {
                continue;
            }
            String raw = Files.readString(file, StandardCharsets.UTF_8).trim();
            if (raw.isEmpty()) {
                continue;
            }
            Object parsed = new Json().toType(raw, Object.class);
            if (!(parsed instanceof List<?> features)) {
                continue;
            }
            for (Object f : features) {
                if (multi && f instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> feature = new java.util.LinkedHashMap<>((Map<String, Object>) map);
                    String note = i == 0 || learnedBefore.get(i).isBlank() ? "" : " - rerun after learning: " + learnedBefore.get(i);
                    feature.put("name", feature.getOrDefault("name", "") + " [attempt " + (i + 1) + "]" + note);
                    all.add(feature);
                } else {
                    all.add(f);
                }
            }
        }
        return new Json().toJson(all);
    }
}
