package com.centroid.testautomation.core.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;

import com.centroid.testautomation.core.learn.AgentErrorAdvisor;
import com.centroid.testautomation.core.learn.ClientProfile;
import com.centroid.testautomation.core.learn.JnlpInspector;
import com.centroid.testautomation.core.learn.JnlpInspector.JnlpInfo;
import com.centroid.testautomation.core.learn.Learned;

public class ClientDiscoveryTest {

    @TempDir Path tmp;

    @BeforeEach
    public void isolate() throws IOException {
        System.setProperty("ta.profile.dir", TempFiles.newFolder(tmp, "profile").toString());
        System.setProperty("ta.run.dir", TempFiles.newFolder(tmp, "run").toString());
        Learned.reset();
    }

    @AfterEach
    public void restore() {
        System.clearProperty("ta.profile.dir");
        System.clearProperty("ta.run.dir");
        Learned.reset();
    }

    private static final String JNLP = """
            <?xml version="1.0" encoding="UTF-8"?>
            <jnlp spec="1.0+" codebase="https://ebs.example.com:4443/OA_JAVA/">
              <information><title>Forms</title><offline-allowed/></information>
              <resources>
                <j2se version="1.8+" java-vm-args="-Xmx512m"/>
                <jar href="a.jar"/><jar href="b.jar"/>
              </resources>
              <application-desc main-class="oracle.forms.engine.Main"><argument>secret=abc</argument></application-desc>
            </jnlp>""";

    @Test
    public void jnlpInspectorReadsClientRequirementsButNotArguments() {
        JnlpInfo info = JnlpInspector.inspect(JNLP);
        assertEquals("ebs.example.com", info.host());
        assertEquals("1.8+", info.j2seVersion());
        assertEquals("-Xmx512m", info.javaVmArgs());
        assertEquals("oracle.forms.engine.Main", info.mainClass());
        assertEquals(2, info.jarCount());
        assertTrue(info.offlineAllowed());
        assertFalse(info.toString().contains("secret"));
    }

    @Test
    public void jnlpInspectorRejectsDoctypeAndGarbage() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE jnlp [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><jnlp>&x;</jnlp>";
        assertEquals(JnlpInfo.empty(), JnlpInspector.inspect(xxe));
        assertEquals(JnlpInfo.empty(), JnlpInspector.inspect("not xml"));
        assertEquals(JnlpInfo.empty(), JnlpInspector.inspect(""));
        assertEquals(JnlpInfo.empty(), JnlpInspector.inspect("<html/>"));
    }

    @Test
    public void agentInfoParsesAndOldAgentsAreLegacy() {
        List<String> reply = List.of("INFO\tagent=2\tjava.version=1.8.0_351\tjava.vendor=Oracle Corporation\tos.name=Windows 11\tmain=com.sun.javaws.Main");
        AgentInfo info = AgentInfo.parse(reply).orElseThrow();
        assertEquals(2, info.agentVersion());
        assertEquals("1.8.0_351", info.javaVersion());
        assertEquals("com.sun.javaws.Main", info.mainClass());
        assertFalse(info.isLegacy());
        assertTrue(AgentInfo.parse(List.of("ERROR unknown command")).isEmpty());
        assertTrue(AgentInfo.legacy().isLegacy());
    }

    @Test
    public void launcherIsDetectedFromTheFormsJvm() {
        assertEquals("openwebstart", ClientProbe.launcherOf("com.openwebstart.launcher.OpenWebStartLauncher"));
        assertEquals("oracle-javaws", ClientProbe.launcherOf("com.sun.javaws.Main https://x/y.jnlp"));
        assertEquals("icedtea-web", ClientProbe.launcherOf("net.sourceforge.jnlp.runtime.Boot"));
        assertEquals("unknown", ClientProbe.launcherOf("some.Other"));
        assertEquals("", ClientProbe.launcherOf(null));
    }

    @Test
    public void profileFingerprintDependsOnClientNotOnTestJdk() {
        AgentInfo agent = new AgentInfo(2, "1.8.0_351", "Oracle Corporation", "Windows 11", "x");
        ClientProfile a = ClientProbe.build(Optional.of(agent), Optional.of("com.sun.javaws.Main"), JnlpInfo.empty(), "17.0.9", "Windows 11");
        ClientProfile sameClientOtherTestJdk = ClientProbe.build(Optional.of(agent), Optional.of("com.sun.javaws.Main"), JnlpInfo.empty(), "21.0.1", "Windows 11");
        ClientProfile newer = ClientProbe.build(Optional.of(new AgentInfo(2, "11.0.2", "Azul", "Windows 11", "x")),
                Optional.of("com.openwebstart.Main"), JnlpInfo.empty(), "17.0.9", "Windows 11");
        assertEquals(a.fingerprint(), sameClientOtherTestJdk.fingerprint());
        assertNotEquals(a.fingerprint(), newer.fingerprint());
        assertEquals(8, a.formsJavaMajor());
        assertEquals(11, newer.formsJavaMajor());
        assertEquals(ClientProfile.UNPROFILED, ClientProfile.unknown().fingerprint());
    }

    @Test
    public void profileRoundTripsAndMergeKeepsKnownFacts() throws IOException {
        ClientProfile p = new ClientProfile("1.8.0_351", "Oracle", "oracle-javaws", "Windows 11", "17", "1.8+", "m", "2");
        java.nio.file.Path file = tmp.toFile().toPath().resolve("p.properties");
        p.save(file);
        assertEquals(p, ClientProfile.load(file).orElseThrow());
        ClientProfile merged = p.merge(new ClientProfile("", "", "openwebstart", "", "", "", "", ""));
        assertEquals("openwebstart", merged.launcher());
        assertEquals("1.8.0_351", merged.formsJavaVersion());
    }

    @Test
    public void unknownComponentsAreMappedLearnedAndReused() {
        FormsSnapshot raw = FormsSnapshot.parse(List.of(
                "UNKNOWN\tWin\tSupplier\tACME\t1\t2\t3\t4\ttrue\tfalse\tvendor.ui.NewEdit\ttext",
                "FIELD\tWin\tKnown\tx\t1\t2\t3\t4\ttrue\tfalse\toracle.TextField"));
        FormsSnapshot resolved = ComponentMapper.resolve(raw);
        assertEquals("FIELD", resolved.elements().get(0).kind());
        assertEquals("ACME", resolved.elements().get(0).text());
        assertEquals("FIELD", Learned.known(Learned.CAT_COMPONENT, "vendor.ui.NewEdit").orElseThrow());
        assertTrue(Learned.journal().read().stream().anyMatch(c -> c.contains("vendor.ui.NewEdit")), "a change must be journaled so a failed run can be retried");
        // second time it is read from the store: not a new change
        Learned.journal().clear();
        ComponentMapper.resolve(raw);
        assertTrue(Learned.journal().read().isEmpty());
    }

    @Test
    public void unmappableUnknownStaysUnknownAndIsNotLearned() {
        FormsSnapshot raw = FormsSnapshot.parse(List.of(
                "UNKNOWN\tWin\t\t\t1\t2\t3\t4\ttrue\tfalse\tcom.acme.Blob\tglass pane"));
        assertEquals("UNKNOWN", ComponentMapper.resolve(raw).elements().get(0).kind());
        assertEquals(0, Learned.store().size());
    }

    @Test
    public void addOpensIsAdvisedOnlyForModuleAccessErrors() {
        assertEquals(Optional.of(AgentErrorAdvisor.OPEN_AWT), AgentErrorAdvisor.flagsFor(List.of(
                "ERROR java.lang.reflect.InaccessibleObjectException: Unable to make ... module java.desktop does not \"opens sun.awt\"")));
        assertTrue(AgentErrorAdvisor.flagsFor(List.of("ERROR something else")).isEmpty());
        assertTrue(AgentErrorAdvisor.flagsFor(List.of("FIELD\tx")).isEmpty());
    }

    @Test
    public void learnedJvmFlagsAreReadBackAsSeparateArguments() {
        assertTrue(Learned.formsJvmFlags().isEmpty());
        Learned.learn(Learned.CAT_JVM, "forms.jvm.flags", AgentErrorAdvisor.OPEN_AWT + " -Dx=1",
                com.centroid.testautomation.core.learn.LearnedEntry.State.HEURISTIC);
        assertEquals(List.of(AgentErrorAdvisor.OPEN_AWT, "-Dx=1"), Learned.formsJvmFlags());
    }

    @Test
    public void adoptingANewProfileSwitchesTheStore() {
        Learned.learn("c", "k", "v", com.centroid.testautomation.core.learn.LearnedEntry.State.HEURISTIC);
        Learned.adopt(new ClientProfile("11.0.2", "Azul", "openwebstart", "Linux", "17", "", "", "2"));
        assertTrue(Learned.known("c", "k").isEmpty(), "entries of the old fingerprint must not apply");
    }
}
