package com.centroid.testautomation;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Helpers for JUnit 5 {@code @TempDir} folders (replaces the JUnit 4 {@code TemporaryFolder} rule). */
public final class TempFiles {

    private TempFiles() {
    }

    public static File newFile(Path root, String name) throws IOException {
        Path file = root.resolve(name);
        Files.createFile(file);
        return file.toFile();
    }

    public static File newFile(Path root) throws IOException {
        return newFile(root, "tmp-" + UUID.randomUUID() + ".tmp");
    }

    public static File newFolder(Path root, String... names) throws IOException {
        Path dir = root;
        for (String name : names) {
            dir = dir.resolve(name);
        }
        if (names.length == 0) {
            dir = root.resolve("dir-" + UUID.randomUUID());
        }
        return Files.createDirectories(dir).toFile();
    }
}
