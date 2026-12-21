package com.centroid.testautomation.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.record.RecordedEvent;
import com.centroid.testautomation.core.record.Recording;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

public class UiTest {

    @TempDir Path tmp;

    private UiServer server;
    private int port;
    private Path project;

    @BeforeEach
    public void start() throws IOException {
        project = TempFiles.newFolder(tmp, "project").toPath();
        System.setProperty("ta.profile.dir", TempFiles.newFolder(tmp, "profile").toString());
        com.centroid.testautomation.core.learn.Learned.reset();
        Path features = project.resolve("src/test/resources/features");
        Files.createDirectories(features);
        Files.writeString(features.resolve("a.feature"), "@Smoke\nFeature: Alpha\n  Scenario: first\n    Given x\n\n  @slow\n  Scenario: second\n    Given y\n");
        server = new UiServer(project);
        port = server.start(0);
    }

    @AfterEach
    public void stop() {
        server.stop();
        System.clearProperty("ta.profile.dir");
        com.centroid.testautomation.core.learn.Learned.reset();
        ConfigManager.reload();
    }

    private record Response(int status, String body, String cookie) {
    }

    private Response call(String method, String path, String token, String body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + path).toURL().openConnection();
        c.setRequestMethod(method);
        if (token != null) {
            c.setRequestProperty("X-Token", token);
        }
        if (body != null) {
            c.setDoOutput(true);
            c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        }
        int status = c.getResponseCode();
        InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
        String text = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        return new Response(status, text, c.getHeaderField("Set-Cookie"));
    }

    private String raw(String request) throws IOException {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    public void requestsWithoutTheSessionTokenAreRefused() throws IOException {
        assertEquals(401, call("GET", "/api/status", null, null).status());
        assertEquals(401, call("GET", "/api/status", "wrong", null).status());
        assertEquals(401, call("GET", "/?t=wrong", null, null).status());
    }

    @Test
    public void tokenInTheUrlSetsAStrictCookieAndServesThePage() throws IOException {
        Response r = call("GET", "/?t=" + server.token(), null, null);
        assertEquals(200, r.status());
        assertTrue(r.body().contains("Test Automation") && r.body().contains("connSel") && !r.body().contains("appSel"));
        assertTrue(r.body().contains(server.token()));
        assertTrue(r.cookie().contains("HttpOnly") && r.cookie().contains("SameSite=Strict"));
    }

    @Test
    public void foreignHostHeadersAreRefusedAgainstDnsRebinding() throws IOException {
        String reply = raw("GET /api/status HTTP/1.1\r\nHost: evil.example.com\r\nX-Token: " + server.token() + "\r\nConnection: close\r\n\r\n");
        assertTrue(reply.startsWith("HTTP/1.1 403"), reply);
    }

    @Test
    public void postNeedsTheTokenHeaderNotJustACookie() throws IOException {
        String reply = raw("POST /api/stop HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nCookie: ebs_token=" + server.token()
                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
        assertTrue(reply.startsWith("HTTP/1.1 403"), reply);
    }

    @Test
    public void statusStartsIdleAndFeaturesAreListedWithInheritedTags() throws IOException {
        assertTrue(call("GET", "/api/status", server.token(), null).body().contains("\"IDLE\""));
        String features = call("GET", "/api/features", server.token(), null).body();
        assertTrue(features.contains("Alpha"));
        assertTrue(features.contains("second"));
        assertTrue(features.contains("@slow"));
        assertTrue(features.contains("@Smoke"));
    }

    @Test
    public void settingsPasswordIsWriteOnly() throws IOException {
        String t = server.token();
        assertEquals(200, call("POST", "/api/settings", t,
                "{\"url\":\"https://ebs.test:4443\",\"username\":\"ME\",\"password\":\"Pa$$w0rd-XYZ\"}").status());
        String view = call("GET", "/api/settings", t, null).body();
        assertTrue(view.contains("ebs.test:4443"), view);
        assertTrue(view.contains("\"passwordSet\": true") || view.contains("\"passwordSet\":true"));
        assertFalse(view.contains("Pa$$w0rd"), "the password must never be returned");
        assertTrue(Files.readString(project.resolve("config.local.properties")).contains("app.ebs.password=Pa$$w0rd-XYZ"));
        // blank password keeps the old one
        call("POST", "/api/settings", t, "{\"url\":\"\",\"username\":\"YOU\",\"password\":\"\"}");
        String file = Files.readString(project.resolve("config.local.properties"));
        assertTrue(file.contains("app.ebs.username=YOU") && file.contains("Pa$$w0rd-XYZ"));
    }

    @Test
    public void settingsAreKeptPerApplicationAndAppCannotChangeToUnknownId() throws IOException {
        String t = server.token();
        assertEquals(200, call("POST", "/api/settings", t, "{\"url\":\"https://ebs.one\",\"username\":\"A\",\"password\":\"EbsSecret-1\"}").status());
        assertEquals(200, call("POST", "/api/app", t, "{\"app\":\"fusion\"}").status());
        String fusion = call("GET", "/api/settings", t, null).body();
        assertFalse(fusion.contains("ebs.one") || fusion.contains("EbsSecret"), "EBS values must not show for another application");
        assertTrue(fusion.contains("\"fusion\""));
        assertEquals(200, call("POST", "/api/settings", t, "{\"url\":\"https://fusion.one\",\"username\":\"F\",\"password\":\"FusionSecret-2\"}").status());
        String file = Files.readString(project.resolve("config.local.properties"));
        assertTrue(file.contains("app.fusion.base.url=https://fusion.one") && file.contains("app.ebs.base.url=https://ebs.one"));
        assertTrue(call("POST", "/api/app", t, "{\"app\":\"../evil\"}").status() >= 400);
        String apps = call("GET", "/api/apps", t, null).body();
        assertFalse(apps.contains("Secret"));
        assertTrue(apps.contains("Oracle Fusion"));
    }

    @Test
    public void reportFilesOutsideTheReportFolderAreNotServed() throws IOException {
        Files.writeString(project.resolve("pom.xml"), "<secret/>");
        String reply = raw("GET /report/..%2F..%2Fpom.xml HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nX-Token: " + server.token()
                + "\r\nConnection: close\r\n\r\n");
        assertTrue(reply.startsWith("HTTP/1.1 404"), reply);
        assertFalse(reply.contains("<secret/>"));
    }

    @Test
    public void draftCanBeReviewedAndPromotedOnceWithoutOverwriting() throws IOException {
        new Recording("Flow One", List.of(new RecordedEvent(1, "OAF", "CLICK", "LINK", "P", "Home", "", "link:Home")))
                .save(project.resolve("recordings/flow_one/recording.tsv"));
        String t = server.token();
        assertTrue(call("GET", "/api/recordings", t, null).body().contains("flow_one"));
        assertTrue(call("GET", "/api/record/draft?slug=flow_one", t, null).body().contains("recorded_flow_one.feature"));
        assertEquals(200, call("POST", "/api/record/promote", t, "{\"slug\":\"flow_one\"}").status());
        assertTrue(Files.isRegularFile(project.resolve("src/test/resources/features/recorded_flow_one.feature")));
        Response again = call("POST", "/api/record/promote", t, "{\"slug\":\"flow_one\"}");
        assertEquals(400, again.status());
        assertEquals(400, call("GET", "/api/record/draft?slug=missing", t, null).status());
    }

    private void chooseConnection(String t) throws IOException {
        assertEquals(200, call("POST", "/api/connections", t, "{\"id\":\"t1\",\"name\":\"T 1\",\"type\":\"ebs\",\"url\":\"https://x\"}").status());
        assertEquals(200, call("POST", "/api/connections/activate", t, "{\"id\":\"t1\"}").status());
    }

    @Test
    public void aRunNeedsAChosenConnectionAndConnectionsCanBeManaged() throws Exception {
        String t = server.token();
        assertEquals(400, call("POST", "/api/run", t, "{\"tags\":\"@Smoke\"}").status());
        assertEquals(400, call("POST", "/api/record/start", t, "{\"name\":\"x\"}").status());
        chooseConnection(t);
        Response list = call("GET", "/api/connections", t, null);
        assertTrue(list.body().contains("T 1") && list.body().replaceAll("\\s","").contains("\"active\":\"t1\""), list.body());
        assertTrue(!list.body().replaceAll("\\s","").contains("\"password\":\""));
        assertEquals(400, call("POST", "/api/connections/activate", t, "{\"id\":\"nope\"}").status());
        assertEquals(200, call("POST", "/api/connections/delete", t, "{\"id\":\"t1\"}").status());
        assertEquals(400, call("POST", "/api/run", t, "{\"tags\":\"@Smoke\"}").status());
    }

    @Test
    public void aRunThatCannotStartEndsAsFailedInsteadOfHanging() throws Exception {
        String t = server.token();
        chooseConnection(t);
        assertEquals(200, call("POST", "/api/run", t, "{\"tags\":\"@Smoke\"}").status());
        String status = "";
        for (int i = 0; i < 50 && !status.contains("FAILED"); i++) {
            Thread.sleep(100);
            status = call("GET", "/api/status", t, null).body();
        }
        assertTrue(status.contains("FAILED"), status);
        // and a new job can be started afterwards
        assertEquals(200, call("POST", "/api/run", t, "{\"tags\":\"@Smoke\"}").status());
    }

    @Test
    public void unsafeRunInputIsRejectedNotExecuted() throws Exception {
        String t = server.token();
        chooseConnection(t);
        assertEquals(200, call("POST", "/api/run", t, "{\"tags\":\"@x; touch /tmp/pwned\"}").status());
        String status = "";
        for (int i = 0; i < 50 && !status.contains("FAILED"); i++) {
            Thread.sleep(100);
            status = call("GET", "/api/status", t, null).body();
        }
        assertTrue(status.contains("FAILED"));
        assertTrue(status.contains("unsupported characters"));
    }

    @Test
    public void learnedEndpointReportsProfileAndEntries() throws IOException {
        com.centroid.testautomation.core.learn.Learned.learn("component-class", "x.Y", "FIELD",
                com.centroid.testautomation.core.learn.LearnedEntry.State.HEURISTIC);
        String body = call("GET", "/api/learned", server.token(), null).body();
        assertTrue(body.contains("x.Y"));
        assertTrue(body.contains("HEURISTIC"));
        call("POST", "/api/learned/forget", server.token(), "{\"category\":\"component-class\",\"key\":\"x.Y\"}");
        assertFalse(call("GET", "/api/learned", server.token(), null).body().contains("x.Y"));
    }

    @Test
    public void jobLogKeepsNumbersEvenWhenOldLinesAreDropped() {
        JobLog log = new JobLog(3);
        for (int i = 1; i <= 5; i++) {
            log.add("l" + i);
        }
        assertEquals(5, log.nextSeq());
        assertEquals(List.of("l3", "l4", "l5"), log.since(0));
        assertEquals(List.of("l5"), log.since(4));
        assertTrue(log.since(5).isEmpty());
        log.clear();
        assertEquals(0, log.nextSeq());
    }

    @Test
    public void jobLogSurvivesARestartAndClearsForTheNextJob() throws IOException {
        Path f = tmp.toFile().toPath().resolve("p/last-job.log");
        JobLog first = new JobLog(10, f);
        first.add("a");
        first.add("b\nc");
        JobLog second = new JobLog(10, f);
        assertEquals(List.of("a", "b c"), second.since(0));
        assertEquals(2, second.nextSeq());
        second.clear();
        assertTrue(new JobLog(10, f).since(0).isEmpty());
    }

    @Test
    public void removingAFeatureMovesItToTrashAndRejectsOddNames() throws IOException {
        Path features = tmp.toFile().toPath().resolve("src/test/resources/features");
        Files.createDirectories(features);
        Files.writeString(features.resolve("a.feature"), "Feature: a\n");
        UiServer s = new UiServer(tmp.toFile().toPath());
        String moved = s.removeFeature("a.feature");
        assertFalse(Files.exists(features.resolve("a.feature")));
        assertTrue(moved.startsWith(".ta-profile" + java.io.File.separator + "trash"));
        assertTrue(Files.exists(tmp.toFile().toPath().resolve(moved)));
        for (String bad : new String[] {"../pom.xml", "a/b.feature", "x.txt", "missing.feature", ""}) {
            try {
                s.removeFeature(bad);
                org.junit.jupiter.api.Assertions.fail("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // rejected as intended
            }
        }
    }

    @Test
    public void runningOneScenarioTargetsItsFileAndLineAndRejectsOtherFiles() {
        assertEquals("src/test/resources/features/a.feature:7", server.featureTarget("a.feature", 7));
        assertEquals("src/test/resources/features/a.feature", server.featureTarget("a.feature", null));
        for (String bad : new String[] {"../pom.xml", "x.txt", "nope.feature", "a/a.feature"}) {
            try {
                server.featureTarget(bad, 1);
                org.junit.jupiter.api.Assertions.fail("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // rejected as intended
            }
        }
    }

    @Test
    public void localSettingsReplaceExistingKeysAndKeepComments() throws IOException {
        Path f = TempFiles.newFile(tmp, "c.properties").toPath();
        Files.writeString(f, "# my notes\nebs.base.url=old\nother=1\n");
        LocalSettings s = new LocalSettings(f);
        s.update("ebs", "https://new", null, "  ");
        String text = Files.readString(f);
        assertTrue(text.contains("# my notes") && text.contains("app.ebs.base.url=https://new") && !text.contains("\nebs.base.url") && text.contains("other=1"));
        assertFalse(text.contains("password"));
        assertFalse(s.view("ebs").passwordSet());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> s.update("ebs", "a\nb", null, null));
    }

    @Test
    public void recordingCanBeRenamedButNotOntoAnExistingOne() throws IOException {
        for (String n : List.of("Flow One", "Flow Two")) {
            new Recording(n, List.of(new RecordedEvent(1, "OAF", "CLICK", "LINK", "P", "Home", "", "link:Home")))
                    .save(project.resolve("recordings/" + n.toLowerCase().replace(' ', '_') + "/recording.tsv"));
        }
        String t = server.token();
        Response ok = call("POST", "/api/record/rename", t, "{\"slug\":\"flow_one\",\"name\":\"Item Search With Mask\"}");
        assertEquals(200, ok.status());
        assertTrue(ok.body().contains("item_search_with_mask"));
        assertTrue(call("GET", "/api/record/draft?slug=item_search_with_mask", t, null).body().contains("recorded_item_search_with_mask.feature"));
        assertEquals(400, call("GET", "/api/record/draft?slug=flow_one", t, null).status());
        assertEquals(400, call("POST", "/api/record/rename", t, "{\"slug\":\"flow_two\",\"name\":\"Item Search With Mask\"}").status());
        assertEquals(400, call("POST", "/api/record/rename", t, "{\"slug\":\"flow_two\",\"name\":\"\"}").status());
    }

    @Test
    public void recordingCanBeRemovedToTrash() throws IOException {
        new Recording("Flow One", List.of(new RecordedEvent(1, "OAF", "CLICK", "LINK", "P", "Home", "", "link:Home")))
                .save(project.resolve("recordings/flow_one/recording.tsv"));
        String t = server.token();
        assertEquals(400, call("POST", "/api/record/remove", t, "{\"slug\":\"../flow_one\"}").status());
        assertEquals(400, call("POST", "/api/record/remove", t, "{\"slug\":\"missing\"}").status());
        Response removed = call("POST", "/api/record/remove", t, "{\"slug\":\"flow_one\"}");
        assertEquals(200, removed.status());
        assertTrue(removed.body().contains("\"removed\""));
        assertFalse(Files.exists(project.resolve("recordings/flow_one")));
        try (var s = Files.list(project.resolve(".ta-profile/trash"))) {
            assertTrue(s.anyMatch(p -> p.getFileName().toString().endsWith("-recording-flow_one")));
        }
    }

    @Test
    public void projectOverviewListsStepsAndNeverContainsCredentials() throws IOException {
        String t = server.token();
        String body = call("GET", "/api/project", t, null).body();
        assertTrue(body.contains("\"webPages\""), body);
        assertFalse(body.toLowerCase().contains("password"));
        FeatureCatalog.Feature f = FeatureCatalog.parse("x.feature", List.of("Feature: F", "  Scenario: s", "    Given a", "    And b"));
        assertEquals(List.of("Given a", "And b"), f.scenarios().get(0).steps());
    }

    @Test
    public void featureCatalogHandlesOutlinesCommentsAndTagInheritance() {
        FeatureCatalog.Feature f = FeatureCatalog.parse("x.feature", List.of(
                "# comment", "@A @B", "Feature: F", "  desc", "  @C", "  Scenario Outline: o", "  Scenario: s"));
        assertEquals("F", f.name());
        assertEquals(List.of("@A", "@B"), f.tags());
        assertEquals(List.of("@A", "@B", "@C"), f.scenarios().get(0).tags());
        assertEquals(List.of("@A", "@B"), f.scenarios().get(1).tags());
    }

    @Test
    public void featureCatalogShowsBackgroundStepsInEveryScenario() {
        FeatureCatalog.Feature f = FeatureCatalog.parse("x.feature", List.of(
                "Feature: F", "  Background:", "    Given open", "  Scenario: s1", "    When work", "  Scenario: s2", "    When more"));
        assertEquals(List.of("(Background) Given open", "When work"), f.scenarios().get(0).steps());
        assertEquals(List.of("(Background) Given open", "When more"), f.scenarios().get(1).steps());
    }
}
