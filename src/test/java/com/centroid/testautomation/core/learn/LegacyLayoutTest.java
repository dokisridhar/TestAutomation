package com.centroid.testautomation.core.learn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

import com.centroid.testautomation.core.config.ConfigManager;

public class LegacyLayoutTest {

    @TempDir Path tmp;

    @AfterEach
    public void reset() {
        System.clearProperty("app.id");
        System.clearProperty("ta.profile.dir");
        ConfigManager.reload();
    }

    @Test
    public void oldProfileFolderIsMovedOnceAndNothingIsLost() throws IOException {
        Path root = TempFiles.newFolder(tmp, "project").toPath();
        Files.createDirectories(root.resolve(".ebs-profile"));
        Files.writeString(root.resolve(".ebs-profile/learned.properties"), "k=v");
        assertTrue(LegacyLayout.migrate(root.resolve(".ta-profile")));
        assertEquals("k=v", Files.readString(root.resolve(".ta-profile/learned.properties")));
        assertFalse(Files.exists(root.resolve(".ebs-profile")));
        assertFalse(LegacyLayout.migrate(root.resolve(".ta-profile")));
    }

    @Test
    public void existingNewFolderIsMergedWithoutOverwritingAndCustomFoldersAreIgnored() throws IOException {
        Path root = TempFiles.newFolder(tmp, "p2").toPath();
        Files.createDirectories(root.resolve(".ebs-profile/report-history/a"));
        Files.writeString(root.resolve(".ebs-profile/profile.properties"), "old");
        Files.writeString(root.resolve(".ebs-profile/last-job.log"), "log");
        Files.createDirectories(root.resolve(".ta-profile/report-history/b"));
        Files.writeString(root.resolve(".ta-profile/profile.properties"), "new");
        assertTrue(LegacyLayout.migrate(root.resolve(".ta-profile")));
        assertEquals("new", Files.readString(root.resolve(".ta-profile/profile.properties")));
        assertEquals("log", Files.readString(root.resolve(".ta-profile/last-job.log")));
        assertTrue(Files.isDirectory(root.resolve(".ta-profile/report-history/a")));
        assertTrue(Files.isDirectory(root.resolve(".ta-profile/report-history/b")));
        assertTrue(Files.exists(root.resolve(".ebs-profile/profile.properties")), "the conflicting old file is kept, not lost");
        assertFalse(LegacyLayout.migrate(root.resolve("custom")));
    }

    @Test
    public void learnedKnowledgeIsKeptPerApplication() throws IOException {
        Path base = TempFiles.newFolder(tmp, "profile").toPath();
        System.setProperty("ta.profile.dir", base.toString());
        assertEquals(base, Learned.profileDir()); // ebs keeps the base folder, so earlier learning still applies
        System.setProperty("app.id", "fusion");
        ConfigManager.reload();
        assertEquals(base.resolve("apps").resolve("fusion"), Learned.profileDir());
    }
}
