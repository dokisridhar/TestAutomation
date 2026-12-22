package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.learn.AgentErrorAdvisor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/**
 * Talks to the real Forms agent class (the Java 8 bytecode the framework injects) inside this JVM, over its socket
 * protocol. There is no Forms UI here, so it checks the handshake, security and recording commands, and that the
 * error it gives on a modern JVM is one the framework knows how to fix.
 */
public class FormsAgentProtocolTest {

    @TempDir Path tmp;

    private int port;
    private static final String TOKEN = "test-token";

    @BeforeEach
    public void startAgent() throws Exception {
        URL classes = FormsAgentProtocolTest.class.getClassLoader().getResource("forms-agent-bytecode/");
        Assumptions.assumeTrue(classes != null);
        // Load the agent class in its own loader so its static state is private to this test.
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes}, ClassLoader.getPlatformClassLoader())) {
            Class<?> agent = loader.loadClass("com.centroid.testautomation.agent.FormsAgent");
            Path portFile = tmp.toFile().toPath().resolve("agent.port");
            Method agentmain = agent.getMethod("agentmain", String.class, java.lang.instrument.Instrumentation.class);
            agentmain.invoke(null, portFile + "|" + TOKEN, null);
            for (int i = 0; i < 50 && !Files.exists(portFile); i++) {
                Thread.sleep(100);
            }
            port = Integer.parseInt(Files.readString(portFile).trim());
        }
    }

    private List<String> ask(String token, String command) throws IOException {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
            s.setSoTimeout(20_000);
            OutputStreamWriter out = new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8);
            out.write(token + " " + command + "\n");
            out.flush();
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            List<String> lines = new ArrayList<>();
            String line;
            while ((line = in.readLine()) != null && !"END".equals(line)) {
                lines.add(line);
            }
            return lines;
        }
    }

    @Test
    public void pingAndInfoAnswerAndInfoCarriesNoPaths() throws IOException {
        assertEquals(List.of("PONG"), ask(TOKEN, "PING"));
        AgentInfo info = AgentInfo.parse(ask(TOKEN, "INFO")).orElseThrow();
        assertEquals(11, info.agentVersion());
        assertEquals(System.getProperty("java.version"), info.javaVersion());
        assertTrue(ask(TOKEN, "INFO").get(0).split("\t").length == 8);
        assertTrue(!ask(TOKEN, "INFO").get(0).contains(System.getProperty("java.home")), "no file system paths in INFO");
    }

    @Test
    public void requestsWithoutTheTokenAreRefused() throws IOException {
        assertEquals("ERROR unauthorized", ask("wrong", "INFO").get(0));
        assertEquals("ERROR unauthorized", ask("wrong", "FOCUS a\tb\t0").get(0));
        assertEquals("ERROR unauthorized", ask("wrong", "RECORD_START").get(0));
    }

    @Test
    public void unknownAndMalformedCommandsAreErrorsNotCrashes() throws IOException {
        assertEquals("ERROR unknown command", ask(TOKEN, "DELETE_EVERYTHING").get(0));
        assertEquals("ERROR bad focus request", ask(TOKEN, "FOCUS onlyone").get(0));
        assertEquals(List.of("PONG"), ask(TOKEN, "PING"));
    }

    @Test
    public void infoSaysWhetherTheAwtContextIsReachable() throws IOException {
        String info = ask(TOKEN, "INFO").get(0);
        assertTrue(info.contains("\tappcontext="), info);
        assertTrue(info.contains("\tforms="), info);
    }

    @Test
    public void actRequestsKeepTheirTextAndAreNeverCalledBadWhenWellFormed() throws IOException {
        // trailing spaces and an empty text are valid; they must reach the event-queue stage, not "bad act request"
        assertTrue(!ask(TOKEN, "TYPE w\tl\t0\tabc  ").get(0).startsWith("ERROR bad"));
        assertTrue(!ask(TOKEN, "TYPE w\tl\t0\t").get(0).startsWith("ERROR bad"));
        assertTrue(!ask(TOKEN, "CLICK w\tl\t0").get(0).startsWith("ERROR bad"));
        assertEquals("ERROR bad act request", ask(TOKEN, "TYPE w\tl\t0").get(0));
        assertEquals("ERROR bad act request", ask(TOKEN, "CLICK w\tl").get(0));
    }

    @Test
    public void aSilentClientDoesNotBlockOthers() throws Exception {
        try (Socket silent = new Socket(InetAddress.getLoopbackAddress(), port)) {
            long start = System.currentTimeMillis();
            assertEquals(List.of("PONG"), ask(TOKEN, "PING"));
            assertTrue(System.currentTimeMillis() - start < 2_000, "PING waited behind a silent connection");
        }
    }

    @Test
    public void oversizedAndBlankRequestsAreRefused() throws IOException {
        assertEquals("ERROR request too long", ask("x".repeat(9000), "PING").get(0));
        assertEquals("ERROR unauthorized", ask("", "PING").get(0));
        assertEquals(List.of("PONG"), ask(TOKEN, "PING"));
    }

    @Test
    public void recordingCanBeStartedDrainedAndStopped() throws IOException {
        assertEquals(List.of("OK"), ask(TOKEN, "RECORD_START"));
        assertTrue(ask(TOKEN, "RECORD_DRAIN").isEmpty());
        assertEquals(List.of("OK"), ask(TOKEN, "RECORD_STOP"));
        assertEquals(List.of("OK"), ask(TOKEN, "RECORD_START"));
        assertEquals(List.of("OK"), ask(TOKEN, "RECORD_STOP"));
    }

    @Test
    public void modernJvmErrorIsOneTheFrameworkKnowsHowToFix() throws IOException {
        Assumptions.assumeTrue(Runtime.version().feature() >= 9, "only meaningful on Java 9+");
        List<String> reply = ask(TOKEN, "SNAPSHOT");
        assertTrue(reply.stream().anyMatch(l -> l.startsWith("ERROR")), reply.toString());
        assertEquals(java.util.Optional.of(AgentErrorAdvisor.OPEN_AWT), AgentErrorAdvisor.flagsFor(reply));
    }
}
