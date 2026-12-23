package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.forms.ClientProbe;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsSnapshot;
import com.centroid.testautomation.core.learn.ClientProfile;
import com.centroid.testautomation.core.learn.Learned;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.cucumber.java.en.Then;

/** Glue for the {@code @probe} discovery scenario: profile the Forms client and let the framework learn its components. */
public class ProbeSteps {

    private static final Logger LOG = LoggerFactory.getLogger(ProbeSteps.class);

    private final TestContext context;

    public ProbeSteps(TestContext context) {
        this.context = context;
    }

    @Then("the Forms client environment is profiled")
    public void theFormsClientEnvironmentIsProfiled() {
        int rounds = ConfigManager.getInstance().getInt("probe.snapshots", 3);
        int maxWindows = 0;
        int maxComponents = 0;
        int surveys = 0;
        java.util.Set<String> unclassified = new java.util.TreeSet<>();
        for (int i = 0; i < rounds; i++) {
            FormsSnapshot snapshot = FormsAgentClient.getInstance().snapshot().orElse(null);
            if (snapshot != null) {
                surveys++;
                maxWindows = Math.max(maxWindows, snapshot.windows().size());
                maxComponents = Math.max(maxComponents, snapshot.elements().size());
                snapshot.elements().stream().filter(e -> "UNKNOWN".equals(e.kind())).forEach(e -> unclassified.add(e.type()));
                scenarioLog("Survey " + (i + 1) + ": windows=" + snapshot.windows()
                        + ", components=" + snapshot.elements().size());
            } else {
                scenarioLog("Survey " + (i + 1) + ": the Forms agent returned nothing");
            }
            Waits.pause(Duration.ofMillis(500));
        }
        ClientProfile profile = ClientProbe.run(context.lastJnlp());
        Learned.saveDiscovery(maxWindows, maxComponents, surveys);
        scenarioLog(unclassified.isEmpty() ? "All surveyed components were recognised."
                : "Components the framework could not classify (class names only): " + unclassified);
        scenarioLog("Profile: Forms Java " + profile.formsJavaVersion() + " (" + profile.formsJavaVendor()
                + "), launcher " + profile.launcher() + ", fingerprint " + profile.fingerprint());
        assertTrue(profile.isKnown(), "The probe could not read the Forms JVM. Check forms.agent.enabled=true and that the tests run on a JDK "
                + "as the same user as the Forms client.");
    }

    @Then("the Forms keyboard shortcuts are compared with the settings")
    public void theFormsKeyboardShortcutsAreCompared() {
        var result = com.centroid.testautomation.core.record.KeyboardHelp.check();
        scenarioLog(result.read() == 0 ? "The key list could not be read, so no keys were compared (see the log)."
                : result.read() + " keys compared, " + result.differences().size() + " differ. Review them under Oracle Forms in the GUI.");
    }

    private static void scenarioLog(String text) {
        LOG.info("{}", text);
    }
}
