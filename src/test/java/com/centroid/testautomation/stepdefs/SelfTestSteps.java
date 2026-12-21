package com.centroid.testautomation.stepdefs;

import com.centroid.testautomation.core.report.AuditScreenshotManager;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;


import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

/**
 * Glue for {@code @selftest} scenarios: exercises the real page objects, download handling and audit
 * trail against offline OAF replicas in {@code src/test/resources/mock-oaf/}. No EBS instance needed.
 */
public class SelfTestSteps {

    private static final String SELFTEST_USER = "SELFTEST";
    private static final String SELFTEST_PASSWORD = "selftest-not-a-secret";

    private final TestContext context;

    public SelfTestSteps(TestContext context) {
        this.context = context;
    }

    @Given("the offline OAF mock login page is open")
    public void theOfflineOafMockLoginPageIsOpen() {
        URL page = Thread.currentThread().getContextClassLoader().getResource("mock-oaf/login.html");
        if (page == null) {
            throw new IllegalStateException("mock-oaf/login.html is missing from the test classpath");
        }
        context.oaf().openLoginPage(page.toString());
    }

    @When("the user logs in with the self-test account")
    public void theUserLogsInWithTheSelfTestAccount() {
        context.oaf().login(SELFTEST_USER, SELFTEST_PASSWORD);
    }

    @When("requests the {string} form without launching it")
    public void requestsTheFormWithoutLaunchingIt(String functionPath) {
        context.setLastJnlp(context.oaf().requestFunction(functionPath));
    }

    @Then("the Oracle Forms launch file should be downloaded")
    public void theOracleFormsLaunchFileShouldBeDownloaded() throws IOException {
        Path jnlp = context.lastJnlp().orElseThrow(() -> new AssertionError("No JNLP was requested"));
        assertTrue(Files.isRegularFile(jnlp), "JNLP file missing: " + jnlp);
        String content = Files.readString(jnlp, StandardCharsets.UTF_8);
        assertTrue(content.contains("<jnlp"), "Downloaded file is not a JNLP descriptor: " + jnlp);
    }

    @Then("every click should be captured in the audit trail")
    public void everyClickShouldBeCapturedInTheAuditTrail() {
        Path dir = AuditScreenshotManager.scenarioDirectory();
        // Login button + responsibility + two menu segments.
        long expected = 4;
        long clicks;
        try (Stream<Path> files = Files.list(dir)) {
            clicks = files.filter(p -> p.getFileName().toString().matches("\\d{3}_before_click.*\\.png")).count();
        } catch (IOException e) {
            throw new UncheckedIOException("Audit folder not readable: " + dir, e);
        }
        assertTrue(clicks >= expected, "Expected at least " + expected + " pre-click screenshots in " + dir + " but found " + clicks);
    }
}
