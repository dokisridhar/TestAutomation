package com.centroid.testautomation.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Tests the JDK selection that scripts/test-ui.sh uses on Apple Silicon (scripts/lib/select-java.sh). */
public class SelectJavaScriptTest {

    @TempDir Path tmp;

    private String run(String uname, String machine, String javaHomeCmd, String startJavaHome) throws Exception {
        assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
        Path script = Path.of("scripts/lib/select-java.sh").toAbsolutePath();
        ProcessBuilder pb = new ProcessBuilder("sh", "-c",
                ". \"$0\"; ta_select_java; echo \"JAVA_HOME=$JAVA_HOME\"", script.toString());
        pb.environment().put("TA_UNAME_S", uname);
        pb.environment().put("TA_UNAME_M", machine);
        pb.environment().put("TA_JAVA_HOME_CMD", javaHomeCmd);
        pb.environment().put("JAVA_HOME", startJavaHome);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), out);
        return out;
    }

    private String fakeJavaHome(String reply) throws IOException {
        Path f = Files.createTempFile(tmp.toFile().toPath(), "fake_java_home", "");
        Files.write(f, List.of("#!/bin/sh", reply.isEmpty() ? "exit 1" : "echo '" + reply + "'"));
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rwxr-xr-x"));
        return f.toString();
    }

    @Test
    public void appleSiliconSelectsTheX86Jdk() throws Exception {
        String out = run("Darwin", "arm64", fakeJavaHome("/jdk/x86_64-17"), "/jdk/arm64-26");
        assertTrue(out.contains("JAVA_HOME=/jdk/x86_64-17"), out);
    }

    @Test
    public void appleSiliconWithoutX86JdkWarnsAndKeepsJavaHome() throws Exception {
        String out = run("Darwin", "arm64", fakeJavaHome(""), "/jdk/arm64-26");
        assertTrue(out.contains("WARNING: no x86_64 JDK 17 found"), out);
        assertTrue(out.contains("JAVA_HOME=/jdk/arm64-26"), out);
    }

    @Test
    public void otherPlatformsAreUntouched() throws Exception {
        for (String[] platform : new String[][] {{"Darwin", "x86_64"}, {"Linux", "arm64"}, {"Linux", "x86_64"}}) {
            String out = run(platform[0], platform[1], fakeJavaHome("/jdk/x86_64-17"), "/jdk/keep");
            assertTrue(out.contains("JAVA_HOME=/jdk/keep"), out);
        }
    }
}
