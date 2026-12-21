package com.centroid.testautomation.core.forms;

import java.util.List;
import java.util.Optional;

/**
 * Facts the in-JVM agent reports about the Forms client (reply to {@code INFO}).
 * Agents older than version 2 do not answer INFO; that is represented as {@link #legacy()}.
 */
public record AgentInfo(int agentVersion, String javaVersion, String javaVendor, String osName, String mainClass) {

    public static AgentInfo legacy() {
        return new AgentInfo(1, "", "", "", "");
    }

    public boolean isLegacy() {
        return agentVersion < 2;
    }

    /** Parses the {@code INFO key=value ...} line; empty when the reply contains none (old agent, or an error). */
    public static Optional<AgentInfo> parse(List<String> lines) {
        for (String line : lines) {
            if (!line.startsWith("INFO\t")) {
                continue;
            }
            String version = "";
            String vendor = "";
            String os = "";
            String main = "";
            int agent = 1;
            for (String part : line.substring(5).split("\t")) {
                int eq = part.indexOf('=');
                if (eq < 0) {
                    continue;
                }
                String value = part.substring(eq + 1).trim();
                switch (part.substring(0, eq)) {
                    case "agent" -> agent = parseInt(value);
                    case "java.version" -> version = value;
                    case "java.vendor" -> vendor = value;
                    case "os.name" -> os = value;
                    case "main" -> main = value;
                    default -> { }
                }
            }
            return Optional.of(new AgentInfo(agent, version, vendor, os, main));
        }
        return Optional.empty();
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 1;
        }
    }
}
