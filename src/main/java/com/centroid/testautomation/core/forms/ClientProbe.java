package com.centroid.testautomation.core.forms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.centroid.testautomation.core.learn.ClientProfile;
import com.centroid.testautomation.core.learn.JnlpInspector;
import com.centroid.testautomation.core.learn.JnlpInspector.JnlpInfo;
import com.centroid.testautomation.core.learn.Learned;

/**
 * Finds out which Java and which launcher the Forms client really uses, so nobody has to configure it by hand
 * (AGENTS.md rule 12). Facts come from three places: the Forms JVM itself (through the agent), the JNLP the
 * server sent, and the JVM running the tests. {@link #build} is pure so it can be tested.
 */
public final class ClientProbe {

    private static final Logger LOG = LoggerFactory.getLogger(ClientProbe.class);

    private ClientProbe() {
    }

    /** Detects the launcher family from the Forms JVM's display name (its main class). */
    public static String launcherOf(String displayName) {
        String n = displayName == null ? "" : displayName.toLowerCase(Locale.ROOT);
        if (n.contains("openwebstart") || n.contains("com.openwebstart")) {
            return "openwebstart";
        }
        if (n.contains("com.sun.javaws") || n.contains("jp2launcher")) {
            return "oracle-javaws";
        }
        if (n.contains("net.sourceforge.jnlp")) {
            return "icedtea-web";
        }
        return n.isBlank() ? "" : "unknown";
    }

    public static ClientProfile build(Optional<AgentInfo> agent, Optional<String> jvmDisplayName, JnlpInfo jnlp,
                                      String testJdkVersion, String os) {
        String launcher = jvmDisplayName.map(ClientProbe::launcherOf).orElse("");
        return new ClientProfile(
                agent.map(AgentInfo::javaVersion).orElse(""),
                agent.map(AgentInfo::javaVendor).orElse(""),
                launcher,
                os,
                testJdkVersion,
                jnlp.j2seVersion(),
                jnlp.mainClass(),
                agent.map(a -> Integer.toString(a.agentVersion())).orElse(""));
    }

    /**
     * Probes the live client and adopts the result: it is saved under {@code .ta-profile/} and becomes the
     * environment fingerprint for everything learned from now on.
     */
    public static ClientProfile run(Optional<Path> jnlpFile) {
        JnlpInfo jnlp = jnlpFile.map(ClientProbe::readJnlp).orElse(JnlpInfo.empty());
        FormsAgentClient client = FormsAgentClient.getInstance();
        Optional<AgentInfo> agent = client.info();
        ClientProfile found = build(agent, client.formsJvmDisplayName(), jnlp,
                System.getProperty("java.version", ""), System.getProperty("os.name", ""));
        if (agent.isPresent() && agent.get().isLegacy()) {
            LOG.warn("The Forms JVM still runs an older agent. Close Forms once so the new agent is loaded.");
        }
        Learned.adopt(found);
        ClientProfile adopted = Learned.profile();
        LOG.info("Client profile: Forms Java {} ({}), launcher {}, OS {}, fingerprint {}", adopted.formsJavaVersion(),
                adopted.formsJavaVendor(), adopted.launcher(), adopted.os(), adopted.fingerprint());
        return adopted;
    }

    private static JnlpInfo readJnlp(Path file) {
        try {
            return JnlpInspector.inspect(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            LOG.warn("Cannot read JNLP {}: {}", file, e.getMessage());
            return JnlpInfo.empty();
        }
    }
}
