package com.centroid.testautomation.core.learn;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Turns an {@code ERROR ...} reply from the Forms agent into a concrete fix. Java 9+ clients block the reflective
 * access the agent needs unless the package is opened to it; the fix is learned once and applied to the next launch.
 */
public final class AgentErrorAdvisor {

    public static final String OPEN_AWT = "--add-opens=java.desktop/sun.awt=ALL-UNNAMED";

    private AgentErrorAdvisor() {
    }

    /** JVM flags to learn for the Forms client, or empty when the error is not one we know how to fix. */
    public static Optional<String> flagsFor(List<String> replyLines) {
        for (String line : replyLines) {
            if (!line.startsWith("ERROR")) {
                continue;
            }
            String l = line.toLowerCase(Locale.ROOT);
            if (l.contains("inaccessibleobject") || l.contains("--add-opens") || l.contains("does not \"opens\"")
                    || l.contains("module java.desktop")) {
                return Optional.of(OPEN_AWT);
            }
        }
        return Optional.empty();
    }
}
