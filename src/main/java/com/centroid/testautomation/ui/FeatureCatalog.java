package com.centroid.testautomation.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Lists the features, scenarios and tags in the feature folder so the GUI can offer them. Pure text parsing. */
public final class FeatureCatalog {

    public record Scenario(String name, int line, List<String> tags, List<String> steps, boolean outline, List<String> examples) {
    }

    public record Feature(String file, String name, List<String> tags, List<Scenario> scenarios) {
    }

    private FeatureCatalog() {
    }

    public static List<Feature> scan(Path dir) throws IOException {
        List<Feature> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".feature")).sorted()::iterator) {
                out.add(parse(f.getFileName().toString(), Files.readAllLines(f, StandardCharsets.UTF_8)));
            }
        }
        return out;
    }

    private static boolean isStep(String t) {
        return t.startsWith("Given ") || t.startsWith("When ") || t.startsWith("Then ") || t.startsWith("And ")
                || t.startsWith("But ") || t.startsWith("* ");
    }

    static Feature parse(String file, List<String> lines) {
        String name = file;
        List<String> featureTags = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        List<Scenario> scenarios = new ArrayList<>();
        List<String> background = new ArrayList<>();
        boolean inBackground = false;
        boolean sawFeature = false;
        for (int i = 0; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (t.startsWith("@")) {
                for (String tag : t.split("\\s+")) {
                    if (tag.startsWith("@")) {
                        pending.add(tag);
                    }
                }
            } else if (t.startsWith("Feature:")) {
                name = t.substring("Feature:".length()).trim();
                featureTags.addAll(pending);
                pending.clear();
                sawFeature = true;
            } else if (t.startsWith("Background:")) {
                inBackground = true;
                pending.clear();
            } else if (t.startsWith("Scenario:") || t.startsWith("Scenario Outline:")) {
                inBackground = false;
                List<String> tags = new ArrayList<>(featureTags);
                tags.addAll(pending);
                scenarios.add(new Scenario(t.substring(t.indexOf(':') + 1).trim(), i + 1, tags,
                        background.stream().map(b -> "(Background) " + b).collect(java.util.stream.Collectors.toCollection(ArrayList::new)), t.startsWith("Scenario Outline:"), new ArrayList<>()));
                pending.clear();
            } else if (t.startsWith("|") && !scenarios.isEmpty() && !inBackground) {
                scenarios.get(scenarios.size() - 1).examples().add(t); // Examples table row (header first)
            } else if (isStep(t) && inBackground) {
                background.add(t);
            } else if (isStep(t) && !scenarios.isEmpty()) {
                scenarios.get(scenarios.size() - 1).steps().add(t);
            } else if (!t.isEmpty() && !t.startsWith("#")) {
                if (sawFeature) {
                    pending.clear();
                }
            }
        }
        return new Feature(file, name, featureTags, scenarios);
    }
}
