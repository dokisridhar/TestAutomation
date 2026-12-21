package com.centroid.testautomation.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Lists recordings (folders under the recordings directory that contain {@code recording.tsv}). */
public final class RecordingCatalog {

    public record Entry(String slug, boolean hasDraft) {
    }

    private RecordingCatalog() {
    }

    public static List<Entry> list(Path dir) throws IOException {
        List<Entry> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> children = Files.list(dir)) {
            for (Path c : (Iterable<Path>) children.filter(Files::isDirectory).sorted()::iterator) {
                if (Files.isRegularFile(c.resolve("recording.tsv"))) {
                    out.add(new Entry(c.getFileName().toString(), Files.isDirectory(c.resolve("draft"))));
                }
            }
        }
        return out;
    }
}
