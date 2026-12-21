package com.centroid.testautomation.core.learn;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One-time move of the old {@code .ebs-profile/} folder to {@code .ta-profile/}, so nothing learned is lost. */
public final class LegacyLayout {

    private static final Logger LOG = LoggerFactory.getLogger(LegacyLayout.class);
    private static final String OLD = ".ebs-profile";

    private LegacyLayout() {
    }

    /**
     * Moves what is in {@code <parent>/.ebs-profile} into {@code target} ({@code .ta-profile}). Entries that already
     * exist in the target are kept and the old copy is left in place; the old folder is removed once it is empty.
     * Returns true if anything was moved.
     */
    public static boolean migrate(Path target) {
        Path parent = target.toAbsolutePath().getParent();
        if (parent == null || !".ta-profile".equals(target.getFileName().toString())) {
            return false; // a custom folder (ta.profile.dir) is never touched
        }
        Path old = parent.resolve(OLD);
        if (!Files.isDirectory(old)) {
            return false;
        }
        try {
            boolean moved = merge(old, target);
            try {
                Files.deleteIfExists(old); // only succeeds when empty
            } catch (IOException notEmpty) {
                LOG.warn("{} still holds files that also exist in {}; left in place", old, target);
            }
            if (moved) {
                LOG.info("Moved {} into {}", old, target);
            }
            return moved;
        } catch (IOException e) {
            LOG.warn("Could not move {} into {} ({}); the old folder is left in place", old, target, e.getMessage());
            return false;
        }
    }

    private static boolean merge(Path from, Path to) throws IOException {
        Files.createDirectories(to);
        boolean moved = false;
        try (var children = Files.list(from)) {
            for (Path child : (Iterable<Path>) children::iterator) {
                Path dest = to.resolve(child.getFileName().toString());
                if (!Files.exists(dest)) {
                    Files.move(child, dest, StandardCopyOption.ATOMIC_MOVE);
                    moved = true;
                } else if (Files.isDirectory(child) && Files.isDirectory(dest)) {
                    moved |= merge(child, dest);
                    try {
                        Files.deleteIfExists(child);
                    } catch (IOException notEmpty) {
                        // something in it already exists in the target; keep the old copy
                    }
                }
            }
        }
        return moved;
    }
}
