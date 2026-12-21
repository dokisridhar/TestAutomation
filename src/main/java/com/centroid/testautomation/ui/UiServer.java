package com.centroid.testautomation.ui;

import com.centroid.testautomation.core.report.ReportHistory;
import com.centroid.testautomation.core.config.AppProfile;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.learn.ClientProfile;
import com.centroid.testautomation.core.learn.Learned;
import com.centroid.testautomation.core.learn.LearningStore;
import com.centroid.testautomation.core.record.GeneratedFiles;
import com.centroid.testautomation.core.record.NameUtil;
import com.centroid.testautomation.core.record.Promoter;
import com.centroid.testautomation.core.record.Parameterizer;
import com.centroid.testautomation.core.record.Revisions;
import com.centroid.testautomation.core.record.RecordedEvent;
import com.centroid.testautomation.core.record.Recording;
import com.centroid.testautomation.core.record.RecordingCleanup;
import com.centroid.testautomation.core.record.RecordingAnalyzer;
import com.centroid.testautomation.core.record.Rerecord;
import com.centroid.testautomation.core.record.StepEdit;
import com.centroid.testautomation.core.record.RecordingGenerator;
import com.centroid.testautomation.core.report.SecretMasker;
import com.centroid.testautomation.core.run.RunRequest;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import com.centroid.testautomation.core.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Local web GUI for the framework. It listens on the loopback address only, every request must carry a random
 * session token (header or cookie) and a loopback {@code Host} header, so other web pages cannot drive it.
 * It never shows or returns credentials. All work is delegated to {@link JobManager} and the core packages.
 */
public final class UiServer {

    private static final Logger LOG = LoggerFactory.getLogger(UiServer.class);
    private static final int MAX_BODY = 64 * 1024;
    private static final long MAX_UPLOAD = 500L * 1024 * 1024;
    private static final java.util.regex.Pattern SHOT_NAME = java.util.regex.Pattern.compile("[0-9]+-[0-9]+\\.png|[0-9]+-before\\.png");

    private final Path projectDir;
    private final JobManager jobs;
    private final LocalSettings settings;
    private final ProjectMeta meta;
    private final ProjectArchive archive;
    private final String token;
    private HttpServer server;

    public UiServer(Path projectDir) {
        this.projectDir = projectDir.toAbsolutePath().normalize();
        this.jobs = new JobManager(this.projectDir);
        this.meta = new ProjectMeta(this.projectDir);
        this.archive = new ProjectArchive(this.projectDir, meta);
        this.settings = new LocalSettings(this.projectDir.resolve("config.local.properties"));
        this.token = loadOrCreateToken(this.projectDir.resolve("target").resolve("ui-session.token"));
    }

    /**
     * Keeps the session token across restarts (same project, same machine, loopback only) so an open browser tab can
     * reconnect to a restarted GUI without a new URL. Falls back to a fresh random token if the file is unusable.
     */
    private static String loadOrCreateToken(java.nio.file.Path file) {
        try {
            if (java.nio.file.Files.isRegularFile(file)) {
                String t = java.nio.file.Files.readString(file).trim();
                if (t.matches("[0-9a-f]{48}")) {
                    return t;
                }
            }
        } catch (IOException ignored) {
            // fall through to a new token
        }
        byte[] raw = new byte[24];
        new SecureRandom().nextBytes(raw);
        String t = HexFormat.of().formatHex(raw);
        try {
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.writeString(file, t);
            file.toFile().setReadable(false, false);
            file.toFile().setReadable(true, true);
        } catch (IOException ignored) {
            // token still works for this run
        }
        return t;
    }

    public String token() {
        return token;
    }

    public int start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        server.createContext("/", this::route);
        server.setExecutor(Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "test-ui-http");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        return server.getAddress().getPort();
    }

    public void stop() {
        jobs.shutdown();
        if (server != null) {
            server.stop(0);
        }
    }

    // ------------------------------------------------------------------ routing

    private void route(HttpExchange ex) throws IOException {
        try {
            if (!hostAllowed(ex)) {
                send(ex, 403, "text/plain", "Forbidden host");
                return;
            }
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            if (!authorised(ex)) {
                send(ex, 401, "text/plain", "Open the address printed by the launcher (it contains the session token).");
                return;
            }
            if (path.equals("/") || path.equals("/index.html")) {
                servePage(ex);
            } else if (path.startsWith("/report/") && method.equals("GET")) {
                serveReport(ex, path.substring("/report/".length()));
            } else if (path.startsWith("/history/") && method.equals("GET")) {
                serveHistory(ex, path.substring("/history/".length()));
            } else if (path.startsWith("/api/")) {
                if (method.equals("POST") && !tokenHeaderOk(ex)) {
                    send(ex, 403, "text/plain", "Missing token header");
                    return;
                }
                api(ex, method, path.substring("/api/".length()));
            } else {
                send(ex, 404, "text/plain", "Not found");
            }
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, Map.of("error", String.valueOf(e.getMessage())));
        } catch (RuntimeException | IOException e) {
            LOG.warn("Request failed: {}", e.toString());
            sendJson(ex, 500, Map.of("error", "Internal error: " + e.getMessage()));
        } finally {
            ex.close();
        }
    }

    private void api(HttpExchange ex, String method, String name) throws IOException {
        switch (method + " " + name) {
            case "GET status" -> sendJson(ex, 200, statusJson());
            case "GET log" -> {
                long since = parseLong(query(ex, "since"), 0);
                List<String> lines = jobs.log(since);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("lines", lines);
                out.put("next", jobs.logSeq());
                sendJson(ex, 200, out);
            }
            case "GET runlog" -> {
                String id = query(ex, "id");
                List<String> lines;
                if (id == null || id.isEmpty()) {
                    lines = jobs.log(0);
                } else if (ReportHistory.ID.matcher(id).matches()
                        && Files.isRegularFile(jobs.historyDir().resolve(id).resolve("run.log"))) {
                    lines = Files.readAllLines(jobs.historyDir().resolve(id).resolve("run.log"), StandardCharsets.UTF_8);
                } else {
                    lines = List.of();
                }
                sendJson(ex, 200, Map.of("lines", lines));
            }
            case "GET history" -> {
                List<Map<String, Object>> runs = new ArrayList<>();
                for (ReportHistory.Entry e : ReportHistory.list(jobs.historyDir())) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", e.id());
                    m.put("passed", e.passed());
                    m.put("label", e.label());
                    m.put("tests", e.tests());
                    runs.add(m);
                }
                sendJson(ex, 200, Map.of("runs", runs));
            }
            case "GET features" -> sendJson(ex, 200, featuresJson());
            case "GET project" -> sendJson(ex, 200, projectJson());
            case "POST run" -> {
                requireConnection();
                Map<String, Object> b = body(ex);
                List<String> extra = new ArrayList<>();
                String tags = str(b, "tags");
                String feature = str(b, "feature");
                if (!feature.isBlank()) {
                    // one feature or one scenario: the tag filter must not hide it, so use an always-true expression
                    extra.add("-Dcucumber.features=" + featureTarget(feature, b.get("line")));
                    tags = "not @none";
                } else {
                    tags = "(" + tags + ") and " + AppProfile.current().tag(); // only the selected application's tests
                }
                boolean started = jobs.startRun(JobManager.Kind.RUN, new RunRequest(tags, str(b, "env"),
                        Boolean.TRUE.equals(b.get("headless")), extra));
                sendJson(ex, started ? 200 : 409, Map.of("started", started, "message", started ? "Started" : "Another job is running"));
            }
            case "GET run/captured" -> sendJson(ex, 200, capturedJson());
            case "GET run/failures" -> {
                List<Map<String, Object>> rows = new ArrayList<>();
                for (var f : jobs.lastFailures()) {
                    rows.add(Map.of("scenario", f.scenario(), "kind", f.kind().name(), "reason", f.reason(),
                            "retryable", f.retryable(), "location", f.location()));
                }
                sendJson(ex, 200, Map.of("failures", rows));
            }
            case "POST run/rerun" -> {
                requireConnection();
                String mode = str(body(ex), "mode");
                boolean started = jobs.startRerun("all".equalsIgnoreCase(mode) ? JobManager.RerunMode.ALL : JobManager.RerunMode.INTERMITTENT);
                sendJson(ex, started ? 200 : 409, Map.of("started", started,
                        "message", started ? "Started" : "Another job is running, or there is nothing to rerun"));
            }
            case "POST probe" -> {
                requireConnection();
                if (!AppProfile.current().hasTier("forms")) {
                    throw new IllegalArgumentException(AppProfile.current().displayName() + " does not use Oracle Forms, so there is no client to discover");
                }
                boolean started = jobs.startRun(JobManager.Kind.PROBE, new RunRequest("@probe", str(body(ex), "env"), false, List.of()));
                sendJson(ex, started ? 200 : 409, Map.of("started", started, "message", started ? "Started" : "Another job is running"));
            }
            case "POST reports/archive" -> {
                if (jobs.busy()) {
                    throw new IllegalStateException("A job is running; archive the old reports when it has finished");
                }
                Path archiveDir = jobs.historyDir().resolveSibling("report-archive");
                int n = ReportHistory.archiveOld(jobs.historyDir(), archiveDir, 5);
                sendJson(ex, 200, Map.of("archived", n, "keptNewest", 5, "folder", archiveDir.toString()));
            }
            case "POST stop" -> {
                jobs.stop();
                sendJson(ex, 200, Map.of("stopping", true));
            }
            case "POST shutdown" -> {
                sendJson(ex, 200, Map.of("stopping", true));
                Thread t = new Thread(() -> {
                    try {
                        Thread.sleep(300); // let the response reach the browser
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    LOG.info("GUI shutdown requested from the browser.");
                    System.exit(0); // runs the shutdown hook: stops the running job, then the server
                }, "test-ui-exit");
                t.setDaemon(true);
                t.start();
            }
            case "GET reachable" -> sendJson(ex, 200, reachableJson());
            case "GET learned" -> sendJson(ex, 200, learnedJson());
            case "POST learned/forget" -> {
                Map<String, Object> b = body(ex);
                boolean removed = Learned.store().forget(str(b, "category"), str(b, "key"));
                sendJson(ex, 200, Map.of("removed", removed));
            }
            case "GET apps" -> sendJson(ex, 200, appsJson());
            case "POST app" -> {
                idleOrFail(); // the application cannot change while a run or recording is active
                settings.selectApp(str(body(ex), "app"));
                ConfigManager.reload();
                Learned.reset(); // learned knowledge is kept per application
                sendJson(ex, 200, appsJson());
            }
            case "GET connections" -> sendJson(ex, 200, connectionsJson());
            case "POST connections" -> {
                Map<String, Object> b = body(ex);
                String password = str(b, "password");
                if (!password.isBlank()) {
                    SecretMasker.register(password);
                }
                String id = settings.saveConnection(str(b, "id"), str(b, "name"), str(b, "type"), str(b, "url"), str(b, "username"), password);
                if (id.equals(settings.activeConnection()) && !jobs.busy()) { // keep the active connection in step with its edits
                    settings.activate(id);
                    ConfigManager.reload();
                }
                sendJson(ex, 200, connectionsJson());
            }
            case "POST connections/delete" -> {
                idleOrFail();
                settings.deleteConnection(str(body(ex), "id"));
                sendJson(ex, 200, connectionsJson());
            }
            case "POST connections/activate" -> {
                idleOrFail(); // the connection cannot change while a run or recording is active
                settings.activate(str(body(ex), "id"));
                ConfigManager.reload();
                Learned.reset(); // learned knowledge is kept per application
                sendJson(ex, 200, connectionsJson());
            }
            case "GET settings" -> {
                LocalSettings.View v = settings.view(settings.selectedApp());
                sendJson(ex, 200, Map.of("app", settings.selectedApp(), "url", v.url(), "username", v.username(),
                        "passwordSet", v.passwordSet()));
            }
            case "POST settings" -> {
                Map<String, Object> b = body(ex);
                String password = str(b, "password");
                if (!password.isBlank()) {
                    SecretMasker.register(password);
                }
                settings.update(settings.selectedApp(), str(b, "url"), str(b, "username"), password);
                ConfigManager.reload();
                sendJson(ex, 200, Map.of("saved", true));
            }
            case "GET ai/models" -> sendJson(ex, 200, aiModelsJson());
            case "GET config" -> {
                Map<String, String> over = settings.overrides();
                List<Map<String, Object>> items = new java.util.ArrayList<>();
                for (ConfigCatalog.Entry e : new ConfigCatalog(projectDir.resolve("src/test/resources/config.properties")).entries()) {
                    boolean perApp = ConfigCatalog.isPerApp(e.key());
                    String o = over.get(perApp ? "app." + settings.selectedApp() + "." + e.key() : e.key());
                    items.add(Map.of("key", e.key(), "group", e.group(), "description", e.description(),
                            "default", e.defaultValue(), "override", o == null ? "" : o, "overridden", o != null,
                            "perApp", perApp, "app", settings.selectedApp()));
                }
                sendJson(ex, 200, Map.of("items", items));
            }
            case "POST config" -> {
                idleOrFail(); // settings must not change under a running job
                Map<String, Object> b = body(ex);
                Object raw = b.get("values");
                if (!(raw instanceof Map<?, ?> in)) {
                    throw new IllegalArgumentException("values is required");
                }
                Map<String, ConfigCatalog.Entry> known = new ConfigCatalog(projectDir.resolve("src/test/resources/config.properties")).byKey();
                Map<String, String> changes = new java.util.LinkedHashMap<>();
                for (var e : in.entrySet()) {
                    String k = String.valueOf(e.getKey());
                    if (!known.containsKey(k)) {
                        throw new IllegalArgumentException("Unknown setting: " + k);
                    }
                    String stored = ConfigCatalog.isPerApp(k) ? "app." + settings.selectedApp() + "." + k : k;
                    changes.put(stored, e.getValue() == null ? null : String.valueOf(e.getValue()));
                }
                settings.setOverrides(changes);
                ConfigManager.reload();
                sendJson(ex, 200, Map.of("saved", changes.size()));
            }
            case "GET recordings" -> {
                List<Map<String, Object>> list = new ArrayList<>();
                for (RecordingCatalog.Entry r : RecordingCatalog.list(projectDir.resolve("recordings"))) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("slug", r.slug());
                    m.put("hasDraft", r.hasDraft());
                    m.putAll(stampJson(meta.of(ProjectMeta.recordingKey(r.slug()),
                            projectDir.resolve("recordings").resolve(r.slug()).resolve("recording.tsv"))));
                    list.add(m);
                }
                sendJson(ex, 200, Map.of("recordings", list));
            }
            case "GET export" -> export(ex);
            case "POST import" -> {
                idleOrFail();
                Path tmp = Files.createTempFile("ta-upload-", ".zip");
                try {
                    try (InputStream in = ex.getRequestBody(); OutputStream out = Files.newOutputStream(tmp)) {
                        long copied = in.transferTo(out);
                        if (copied > MAX_UPLOAD) {
                            throw new IllegalArgumentException("The file is larger than 500 MB");
                        }
                    }
                    ProjectArchive.Result r;
                    try (InputStream zin = Files.newInputStream(tmp)) {
                        r = archive.importZip(zin, "1".equals(query(ex, "overwrite")));
                    }
                    sendJson(ex, 200, Map.of("imported", r.imported(), "skipped", r.skipped()));
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
            case "POST record/start" -> {
                requireConnection();
                Map<String, Object> startBody = body(ex);
                String recordingName = str(startBody, "name");
                if (recordingName.isBlank()) {
                    throw new IllegalArgumentException("Give the recording a name");
                }
                String steps = str(startBody, "steps");
                if (!steps.isBlank()) { // fail here, with a clear message, rather than in the recorder process
                    Rerecord.eventSpan(loadRecordingEvents(recordingName), Rerecord.parse(steps));
                }
                boolean started = jobs.startRecording(recordingName, Boolean.parseBoolean(str(startBody, "resume")),
                        str(startBody, "steps"), Boolean.parseBoolean(str(startBody, "replayBefore")));
                if (started) {
                    meta.touch(ProjectMeta.recordingKey(NameUtil.slug(recordingName)));
                }
                sendJson(ex, started ? 200 : 409, Map.of("started", started, "message", started ? "Started" : "Another job is running"));
            }
            case "POST record/rename" -> {
                if (jobs.busy()) {
                    throw new IllegalArgumentException("Wait until the running job has finished");
                }
                Map<String, Object> b = body(ex);
                String renamed = rename(str(b, "slug"), str(b, "name"));
                meta.rename(ProjectMeta.recordingKey(NameUtil.slug(str(b, "slug"))), ProjectMeta.recordingKey(renamed));
                sendJson(ex, 200, Map.of("slug", renamed));
            }
            case "POST record/remove" -> {
                if (jobs.busy()) {
                    throw new IllegalArgumentException("Wait until the running job has finished");
                }
                String gone = str(body(ex), "slug");
                Map<String, Object> removed = removeRecording(gone);
                meta.remove(ProjectMeta.recordingKey(gone));
                sendJson(ex, 200, removed);
            }
            case "GET record/steps" -> sendJson(ex, 200, stepsJson(query(ex, "slug")));
            case "GET record/issues" -> sendJson(ex, 200, Map.of("issues", issuesJson(query(ex, "slug"))));
            case "GET record/backups" -> sendJson(ex, 200, Map.of("backups",
                    Rerecord.listBackups(projectDir.resolve("recordings").resolve(NameUtil.slug(query(ex, "slug"))))));
            case "POST record/restore" -> {
                idleOrFail();
                Map<String, Object> b = body(ex);
                String slug = NameUtil.slug(str(b, "slug"));
                Path folder = projectDir.resolve("recordings").resolve(slug);
                Rerecord.restore(folder, str(b, "backup"));
                GeneratedFiles generated = generate(slug); // the draft on disk must match the restored recording
                for (Map.Entry<String, String> draft : generated.files().entrySet()) {
                    Path out = folder.resolve("draft").resolve(draft.getKey());
                    Files.createDirectories(out.getParent());
                    Files.writeString(out, draft.getValue());
                }
                meta.touch(ProjectMeta.recordingKey(slug));
                sendJson(ex, 200, Map.of("restored", true));
            }
            case "POST record/edit" -> {
                idleOrFail();
                Map<String, Object> b = body(ex);
                String slug = NameUtil.slug(str(b, "slug"));
                Path folder = projectDir.resolve("recordings").resolve(slug);
                Path file = folder.resolve("recording.tsv");
                if (!Files.isRegularFile(file)) {
                    throw new IllegalArgumentException("No such recording: " + slug);
                }
                Object key = b.get("key");
                List<RecordedEvent> edited = StepEdit.apply(Recording.load(slug, file).events(),
                        StepEdit.op(str(b, "op")), Rerecord.parse(str(b, "steps")), key == null ? "" : key.toString());
                Rerecord.save(slug, file, edited); // the previous version is kept as a backup
                GeneratedFiles generated = generate(slug);
                for (Map.Entry<String, String> draft : generated.files().entrySet()) {
                    Path out = folder.resolve("draft").resolve(draft.getKey());
                    Files.createDirectories(out.getParent());
                    Files.writeString(out, draft.getValue());
                }
                meta.touch(ProjectMeta.recordingKey(slug));
                sendJson(ex, 200, Map.of("edited", true));
            }
            case "GET run/result" -> {
                Path merged = projectDir.resolve("target/run/merged.json");
                Path json = Files.isRegularFile(merged) ? merged : projectDir.resolve("target/cucumber-reports/cucumber.json");
                sendJson(ex, 200, com.centroid.testautomation.core.report.FlowResult.forScenario(json, query(ex, "file"),
                        Integer.parseInt(query(ex, "line"))));
            }
            case "GET record/shot" -> sendShot(ex, query(ex, "slug"), query(ex, "file"));
            case "GET record/draft" -> sendJson(ex, 200, draftJson(query(ex, "slug")));
            case "POST project/remove-feature" -> {
                if (jobs.busy()) {
                    throw new IllegalArgumentException("Wait until the running job has finished");
                }
                String file = str(body(ex), "file");
                String moved = removeFeature(file);
                meta.remove(ProjectMeta.featureKey(file));
                sendJson(ex, 200, Map.of("movedTo", moved));
            }
            case "GET revisions" -> sendJson(ex, 200, Map.of("revisions", Revisions.list(projectDir)));
            case "GET revision/scenarios" -> sendJson(ex, 200, revisionScenariosJson(query(ex, "file")));
            case "GET revision/item-blocks" -> sendJson(ex, 200, Map.of("blocks", revision(() -> Parameterizer.itemBlocks(
                    projectDir, query(ex, "file"), Integer.parseInt(query(ex, "line")))).stream()
                    .map(b -> Map.of("item", b.item(), "steps", b.steps())).toList()));
            case "POST revision/add-checks" -> {
                idleOrFail();
                Map<String, Object> b = body(ex);
                revision(() -> {
                    Parameterizer.addChecks(projectDir, str(b, "file"), intOf(b, "line"), intOf(b, "checkAfter"));
                    return "";
                });
                sendJson(ex, 200, Map.of("edited", true));
            }
            case "POST revision/parameterize" -> {
                idleOrFail();
                Map<String, Object> b = body(ex);
                String mode = str(b, "mode");
                Parameterizer.Mode m = "outline".equals(mode) ? Parameterizer.Mode.OUTLINE
                        : "session".equals(mode) ? Parameterizer.Mode.SESSION : null;
                if (m == null) {
                    throw new IllegalArgumentException("Choose Scenario Outline or One session");
                }
                List<String> items = Parameterizer.parseItems(str(b, "items"));
                revision(() -> {
                    Parameterizer.apply(projectDir, str(b, "file"), intOf(b, "line"), intOf(b, "from"), intOf(b, "to"),
                            str(b, "value"), str(b, "param"), items, m, b.get("between") == null ? "" : b.get("between").toString(),
                            b.get("checkAfter") == null || b.get("checkAfter").toString().isBlank() ? 0 : intOf(b, "checkAfter"));
                    return "";
                });
                sendJson(ex, 200, Map.of("items", items.size(), "mode", mode));
            }
            case "GET revision/lines" -> sendJson(ex, 200, Map.of("lines", revision(() -> Revisions.lines(projectDir, query(ex, "file")))));
            case "POST revision/edit-step" -> {
                idleOrFail();
                Map<String, Object> b = body(ex);
                revision(() -> {
                    Revisions.editStep(projectDir, str(b, "file"), intOf(b, "line"), str(b, "op"), b.get("text") == null ? "" : b.get("text").toString());
                    return "";
                });
                sendJson(ex, 200, Map.of("edited", true));
            }
            case "POST revision/start" -> {
                idleOrFail();
                sendJson(ex, 200, Map.of("path", revision(() -> Revisions.start(projectDir, str(body(ex), "file")))));
            }
            case "POST revision/promote" -> {
                idleOrFail();
                Map<String, Object> b = body(ex);
                List<String> done = revision(() -> Revisions.promote(projectDir, str(b, "file"), Boolean.TRUE.equals(b.get("retire"))));
                stampNewFeatures();
                sendJson(ex, 200, Map.of("written", done.get(0), "retired", done.get(1)));
            }
            case "POST revision/discard" -> {
                idleOrFail();
                revision(() -> {
                    Revisions.discard(projectDir, str(body(ex), "file"));
                    return "";
                });
                sendJson(ex, 200, Map.of("discarded", true));
            }
            case "POST record/promote" -> {
                if (jobs.busy()) {
                    throw new IllegalArgumentException("Wait until the running job has finished");
                }
                Map<String, Object> b = body(ex);
                sendJson(ex, 200, Map.of("written", promote(str(b, "slug"), str(b, "feature"))));
            }
            default -> sendJson(ex, 404, Map.of("error", "Unknown API call: " + method + " " + name));
        }
    }

    /** Plain TCP connect to the selected application's host (no TLS, no credentials, short timeout). */
    private Map<String, Object> reachableJson() {
        Map<String, Object> out = new LinkedHashMap<>();
        String url = ConfigManager.getInstance().get("app.base.url", "");
        try {
            java.net.URI u = java.net.URI.create(url.trim());
            String host = u.getHost();
            if (host == null) {
                out.put("configured", false);
                out.put("online", false);
                return out;
            }
            int port = u.getPort() > 0 ? u.getPort() : "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
            out.put("configured", true);
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new InetSocketAddress(host, port), 2000);
                out.put("online", true);
            } catch (IOException e) {
                out.put("online", false);
            }
        } catch (IllegalArgumentException e) {
            out.put("configured", false);
            out.put("online", false);
        }
        return out;
    }

    private Map<String, Object> revisionScenariosJson(String file) throws IOException {
        if (!file.matches("[A-Za-z0-9_.-]+\\.feature") || file.contains("..")) {
            throw new IllegalArgumentException("Not a feature file name");
        }
        Path p = projectDir.resolve("recordings/revisions").resolve(file);
        if (!Files.isRegularFile(p)) {
            throw new IllegalArgumentException("No revision in progress for " + file);
        }
        FeatureCatalog.Feature f = FeatureCatalog.parse(file, Files.readAllLines(p, StandardCharsets.UTF_8));
        return Map.of("scenarios", f.scenarios().stream().map(sc -> Map.of("name", sc.name(), "line", sc.line(),
                "outline", sc.outline(),
                "steps", sc.steps().stream().filter(t -> !t.startsWith("(Background) ")).toList())).toList());
    }

    private static int intOf(Map<String, Object> m, String key) {
        try {
            return Integer.parseInt(str(m, key).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + key + "' must be a number");
        }
    }

    private void idleOrFail() {
        if (jobs.busy()) {
            throw new IllegalArgumentException("Wait until the running job has finished");
        }
    }

    private interface RevisionCall<T> {
        T call() throws IOException;
    }

    private static <T> T revision(RevisionCall<T> call) {
        try {
            return call.call();
        } catch (IOException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ JSON builders

    private Map<String, Object> statusJson() {
        JobManager.Status s = jobs.status();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", s.kind().name());
        out.put("state", s.state().name());
        out.put("title", s.title());
        out.put("attempt", s.attempt());
        out.put("message", s.message());
        out.put("startedAt", s.startedAtMillis());
        out.put("learned", s.learned());
        out.put("reportAvailable", s.reportAvailable());
        return out;
    }

    private Map<String, Object> connectionsJson() throws IOException {
        List<Map<String, Object>> list = new ArrayList<>();
        for (LocalSettings.Connection c : settings.connections()) {
            list.add(Map.of("id", c.id(), "name", c.name(), "type", c.type(), "url", c.url(), "username", c.username(),
                    "passwordSet", c.passwordSet(), "active", c.active()));
        }
        return Map.of("connections", list, "active", settings.activeConnection(), "types", appsJson().get("apps"));
    }

    /** Tests and recordings need a connection: the person must have chosen one. */
    private void requireConnection() throws IOException {
        if (settings.activeConnection().isBlank()) {
            throw new IllegalArgumentException("Choose a connection first (add one under Connections in the left menu)");
        }
    }

    /** The applications that have a profile, which one is selected, and what each uses. No settings or secrets. */
    private Map<String, Object> appsJson() throws IOException {
        List<Map<String, Object>> apps = new ArrayList<>();
        for (String id : AppProfile.available()) {
            AppProfile p = AppProfile.load(id);
            apps.add(Map.of("id", p.id(), "name", p.displayName(), "forms", p.hasTier("forms")));
        }
        return Map.of("selected", settings.selectedApp(), "apps", apps);
    }

    private Map<String, Object> featuresJson() throws IOException {
        List<Map<String, Object>> features = new ArrayList<>();
        AppProfile app = AppProfile.current();
        for (FeatureCatalog.Feature f : FeatureCatalog.scan(projectDir.resolve("src/test/resources/features"))) {
            if (!app.owns(f.tags())) {
                continue; // belongs to another application
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("file", f.file());
            m.put("name", f.name());
            m.put("tags", f.tags());
            m.putAll(stampJson(meta.of(ProjectMeta.featureKey(f.file()),
                    projectDir.resolve("src/test/resources/features").resolve(f.file()))));
            m.put("scenarios", f.scenarios().stream().map(sc -> Map.of("name", sc.name(), "line", sc.line(), "tags", sc.tags(), "steps", sc.steps(), "examples", sc.examples())).toList());
            features.add(m);
        }
        return Map.of("features", features);
    }

    /** A read-only overview of what the project contains, so people can see it without opening the source. */
    /** Values the running (or last) test run captured, read from its file: one row per scope and name with every value in order. */
    private Map<String, Object> capturedJson() {
        Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
        List<String[]> rows = com.centroid.testautomation.core.CapturedValues.readFile(
                projectDir.resolve("target/run/captured-values.tsv"));
        java.util.Set<String> secrets = com.centroid.testautomation.core.CapturedValues.secretNamesIn(rows);
        for (String[] r : rows) {
            if (com.centroid.testautomation.core.CapturedValues.SECRET_ROW.equals(r[0])) {
                continue;
            }
            Map<String, Object> row = byKey.computeIfAbsent(r[0] + "\u0000" + r[1], k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("scope", r[0]);
                m.put("name", r[1]);
                m.put("values", new ArrayList<String>());
                return m;
            });
            @SuppressWarnings("unchecked")
            List<String> values = (List<String>) row.get("values");
            values.add(com.centroid.testautomation.core.CapturedValues.display(r[1], r[2], secrets));
        }
        return Map.of("values", new ArrayList<>(byKey.values()));
    }

    private Map<String, Object> projectJson() throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("folder", projectDir.toAbsolutePath().toString());
        AppProfile app = AppProfile.current();
        out.put("appId", app.id());
        out.put("appName", app.displayName());
        out.put("appHost", hostOf(ConfigManager.getInstance().get("app.base.url", "")));
        out.put("formsTier", app.hasTier("forms"));
        out.put("formsAgent", ConfigManager.getInstance().getBoolean("forms.agent.enabled", false));
        out.put("browser", ConfigManager.getInstance().get("browser", "chrome"));
        out.put("webPages", names(projectDir.resolve("src/main/java/com/centroid/testautomation/pages/web"), ".java"));
        out.put("formsPages", names(projectDir.resolve("src/main/java/com/centroid/testautomation/pages/forms"), ".java"));
        out.put("stepClasses", names(projectDir.resolve("src/test/java/com/centroid/testautomation/stepdefs"), ".java"));
        out.put("anchorImages", countFiles(projectDir.resolve("src/test/resources/images/forms").resolve(AppProfile.current().id()), ".png"));
        out.put("recordings", RecordingCatalog.list(projectDir.resolve("recordings")).size());
        out.put("projectName", projectDir.getFileName().toString());
        out.putAll(stampJson(meta.project()));
        return out;
    }

    private static Map<String, Object> stampJson(ProjectMeta.Stamp s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("createdAt", s.createdAt());
        m.put("createdBy", s.createdBy());
        m.put("updatedAt", s.updatedAt());
        m.put("updatedBy", s.updatedBy());
        return m;
    }

    private static java.util.Set<String> featureNames(Path dir) throws IOException {
        java.util.Set<String> out = new java.util.TreeSet<>();
        if (Files.isDirectory(dir)) {
            try (var s = Files.list(dir)) {
                s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".feature")).forEach(out::add);
            }
        }
        return out;
    }

    /** Gives every feature that has no entry yet one (created now, by the current user). */
    private void stampNewFeatures() throws IOException {
        for (String name : featureNames(projectDir.resolve("src/test/resources/features"))) {
            if (meta.get(ProjectMeta.featureKey(name)) == null) {
                meta.touch(ProjectMeta.featureKey(name));
            }
        }
    }

    /** GET export?kind=project | recording&slug=.. | feature&file=.. : streams a zip for the browser to save. */
    private void export(HttpExchange ex) throws IOException {
        String kind = query(ex, "kind");
        String fileName;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        switch (kind) {
            case "project" -> {
                archive.exportProject(buf);
                fileName = projectDir.getFileName() + "-project.zip";
            }
            case "recording" -> {
                String slug = NameUtil.slug(query(ex, "slug"));
                archive.exportRecording(slug, buf);
                fileName = "recording-" + slug + ".zip";
            }
            case "feature" -> {
                String file = query(ex, "file");
                archive.exportFeature(file, buf);
                fileName = "test-" + file.replace(".feature", "") + ".zip";
            }
            default -> throw new IllegalArgumentException("kind must be project, recording or feature");
        }
        byte[] data = buf.toByteArray();
        ex.getResponseHeaders().set("Content-Type", "application/zip");
        ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + fileName.replaceAll("[^A-Za-z0-9_.-]", "_") + "\"");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, data.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(data);
        }
    }

    private static String hostOf(String url) {
        try {
            String h = java.net.URI.create(url).getHost();
            return h == null ? "" : h;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static List<String> names(Path dir, String suffix) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (var s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).map(p -> p.getFileName().toString()).filter(n -> n.endsWith(suffix))
                    .map(n -> n.substring(0, n.length() - suffix.length())).sorted().toList();
        }
    }

    private static long countFiles(Path dir, String suffix) throws IOException {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (var s = Files.walk(dir)) {
            return s.filter(p -> p.toString().endsWith(suffix)).count();
        }
    }

    private Map<String, Object> learnedJson() {
        ClientProfile p = Learned.profile();
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("known", p.isKnown());
        profile.put("fingerprint", p.fingerprint());
        profile.put("formsJavaVersion", p.formsJavaVersion());
        profile.put("formsJavaVendor", p.formsJavaVendor());
        profile.put("launcher", p.launcher());
        profile.put("os", p.os());
        profile.put("testJdkVersion", p.testJdkVersion());
        profile.put("jnlpJavaRequest", p.jnlpJavaRequest());
        List<Map<String, Object>> entries = new ArrayList<>();
        for (LearningStore.View v : Learned.store().view()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("category", v.category());
            m.put("key", v.key());
            m.put("value", v.entry().value());
            m.put("state", v.entry().state().name());
            m.put("hits", v.entry().hits());
            m.put("lastUsed", v.entry().lastUsed());
            entries.add(m);
        }
        return Map.of("profile", profile, "entries", entries, "discovery", Learned.discovery());
    }

    /** The recording as numbered steps (what "re-record steps N-M" refers to), each with its screenshot if there is one. */
    private List<Map<String, Object>> issuesJson(String slug) throws IOException {
        Path file = projectDir.resolve("recordings").resolve(NameUtil.slug(slug)).resolve("recording.tsv");
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("No such recording: " + NameUtil.slug(slug));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (var i : com.centroid.testautomation.core.record.RecordingLint.check(
                RecordingAnalyzer.analyze(Recording.load(NameUtil.slug(slug), file).events()))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", i.code());
            m.put("level", i.level());
            m.put("from", i.from());
            m.put("to", i.to());
            m.put("message", i.message());
            m.put("fix", i.fix());
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> stepsJson(String slug) throws IOException {
        String safe = NameUtil.slug(slug);
        Path file = projectDir.resolve("recordings").resolve(safe).resolve("recording.tsv");
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("No such recording: " + safe);
        }
        List<RecordedEvent> events = Recording.sorted(Recording.load(safe, file).events());
        List<Map<String, Object>> steps = new java.util.ArrayList<>();
        for (RecordingAnalyzer.Step step : RecordingAnalyzer.steps(events)) {
            String shot = "";
            for (int i = step.last(); i >= step.first() && shot.isEmpty(); i--) {
                shot = events.get(i).shot(); // the picture taken after the step's last event that has one
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("n", steps.size() + 1);
            m.put("text", Rerecord.describe(step.action()));
            m.put("forms", step.action().isForms());
            m.put("shot", SHOT_NAME.matcher(shot).matches() ? shot : "");
            String before = "";
            for (int i = step.first(); i <= step.last() && before.isEmpty(); i++) {
                String candidate = events.get(i).ts() + "-before.png"; // the Java prompt itself, saved before the click
                if (Files.isRegularFile(file.resolveSibling("shots").resolve(candidate))) {
                    before = candidate;
                }
            }
            m.put("before", before);
            m.put("launcher", step.action().isForms() && RecordingGenerator.isLauncherWindow(step.action().window()));
            steps.add(m);
        }
        // Values this recording captures and the {variables} its steps read, for the variables line in the steps card
        java.util.Set<String> made = new java.util.LinkedHashSet<>();
        java.util.Set<String> used = new java.util.LinkedHashSet<>();
        java.util.regex.Pattern ref = java.util.regex.Pattern.compile("\\{([A-Za-z][A-Za-z0-9_.-]*)(?:\\[[A-Za-z0-9]+])?}");
        java.util.regex.Pattern msg = java.util.regex.Pattern.compile("captures the (Forms status bar|page) message as \"([^\"]+)\"");
        for (RecordingAnalyzer.Step step : RecordingAnalyzer.steps(events)) {
            var a = step.action();
            switch (a.type()) {
                case CAPTURE -> made.add(a.value());
                case LOGIC -> {
                    var m = msg.matcher(a.value());
                    if (m.find()) {
                        made.add(m.group(2));
                        made.add(m.group(2) + ".severity");
                        made.add(m.group(2) + ".code");
                        if (!"page".equals(m.group(1))) {
                            made.add(m.group(2) + ".record");
                        }
                    }
                    var r = ref.matcher(a.value());
                    while (r.find()) {
                        used.add(r.group(1));
                    }
                }
                case ENTER, CHOOSE -> {
                    if (!a.secret()) {
                        var r = ref.matcher(a.value());
                        while (r.find()) {
                            used.add(r.group(1));
                        }
                    }
                }
                default -> { }
            }
        }
        var flow = com.centroid.testautomation.core.record.FlowGraph.from(RecordingAnalyzer.steps(events));
        return Map.of("slug", safe, "steps", steps, "captured", new ArrayList<>(made), "used", new ArrayList<>(used),
                "flow", flow.toMap(), "mermaid", flow.toMermaid());
    }

    private void sendShot(HttpExchange ex, String slug, String name) throws IOException {
        String safe = NameUtil.slug(slug);
        if (!SHOT_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Not a screenshot name");
        }
        serveFrom(ex, projectDir.resolve("recordings").resolve(safe).resolve("shots").normalize(), name);
    }

    private List<RecordedEvent> loadRecordingEvents(String slug) throws IOException {
        String safe = NameUtil.slug(slug);
        Path file = projectDir.resolve("recordings").resolve(safe).resolve("recording.tsv");
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("No such recording: " + safe);
        }
        return Recording.load(safe, file).events();
    }

    private Map<String, Object> draftJson(String slug) throws IOException {
        GeneratedFiles generated = generate(slug);
        return Map.of("slug", generated.slug(), "files", generated.files());
    }

    private GeneratedFiles generate(String slug) throws IOException {
        String safe = NameUtil.slug(slug);
        Path file = projectDir.resolve("recordings").resolve(safe).resolve("recording.tsv");
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("No such recording: " + safe);
        }
        return RecordingGenerator.generate(Recording.load(safe, file));
    }

    /** Renames a recording. The draft is generated from the recording on demand, so the old copy is dropped. */
    /** Feature file (and optional scenario line) to run, validated so nothing but a features/ file can be named. */
    String featureTarget(String file, Object line) {
        if (!file.matches("[A-Za-z0-9_.-]+\\.feature") || file.contains("..")
                || !Files.isRegularFile(projectDir.resolve("src/test/resources/features").resolve(file))) {
            throw new IllegalArgumentException("No such feature: " + file);
        }
        String target = "src/test/resources/features/" + file;
        if (line instanceof Number n && n.intValue() > 0) {
            target += ":" + n.intValue();
        }
        return target;
    }

    /** Moves a feature file to {@code .ta-profile/trash/} (recoverable); only plain *.feature names are accepted. */
    String removeFeature(String file) throws IOException {
        if (file == null || !file.matches("[A-Za-z0-9_.-]+\\.feature") || file.contains("..")) {
            throw new IllegalArgumentException("Not a feature file name: " + file);
        }
        Path source = projectDir.resolve("src/test/resources/features").resolve(file);
        if (!Files.isRegularFile(source)) {
            throw new IllegalArgumentException("No such feature: " + file);
        }
        Path trash = projectDir.resolve(".ta-profile/trash");
        Files.createDirectories(trash);
        Path target = trash.resolve(java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-" + file);
        Files.move(source, target);
        LOG.info("Feature {} moved to {}", file, target);
        // a feature generated from a recording also leaves page objects and steps behind: clean them like "remove recording" does
        var generated = java.util.regex.Pattern.compile("recorded_(.+)\\.feature").matcher(file);
        if (generated.matches()) {
            Path saved = trash.resolve(target.getFileName() + ".promoted");
            Files.createDirectories(saved);
            RecordingCleanup.Result cleaned = RecordingCleanup.removePromoted(projectDir, generated.group(1), saved);
            LOG.info("Generated files removed with {}: {}; kept: {}", file, cleaned.removed(), cleaned.kept());
        }
        return projectDir.relativize(target).toString();
    }

    /**
     * Moves a recording (with its screenshots) to {@code .ta-profile/trash/} and removes what was promoted from it
     * (feature or scenario, page objects, steps) unless something else still uses it. Everything is recoverable from
     * the trash folder; the answer lists what was removed and what was kept and why.
     */
    Map<String, Object> removeRecording(String slug) throws IOException {
        String name = NameUtil.slug(slug);
        Path source = projectDir.resolve("recordings").resolve(name);
        if (slug == null || !name.equals(slug) || !Files.isRegularFile(source.resolve("recording.tsv"))) {
            throw new IllegalArgumentException("No such recording: " + slug);
        }
        Path trash = projectDir.resolve(".ta-profile/trash");
        Files.createDirectories(trash);
        Path target = trash.resolve(java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-recording-" + name);
        Files.move(source, target);
        RecordingCleanup.Result promoted = RecordingCleanup.removePromoted(projectDir, name, target);
        LOG.info("Recording {} moved to {}; promoted files removed: {}; kept: {}", name, target, promoted.removed(), promoted.kept());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("movedTo", projectDir.relativize(target).toString());
        out.put("removed", promoted.removed());
        out.put("kept", promoted.kept());
        return out;
    }

    private String rename(String oldSlug, String newName) throws IOException {
        String from = NameUtil.slug(oldSlug);
        String to = NameUtil.slug(newName);
        if (newName == null || newName.isBlank()) {
            throw new IllegalArgumentException("Give the recording a name");
        }
        Path dir = projectDir.resolve("recordings");
        if (!Files.isRegularFile(dir.resolve(from).resolve("recording.tsv"))) {
            throw new IllegalArgumentException("No such recording: " + from);
        }
        if (!from.equals(to)) {
            if (Files.exists(dir.resolve(to))) {
                throw new IllegalArgumentException("A recording named " + to + " already exists");
            }
            Files.move(dir.resolve(from), dir.resolve(to));
            Path draft = dir.resolve(to).resolve("draft");
            if (Files.isDirectory(draft)) {
                try (var s = Files.walk(draft)) {
                    for (Path p : (Iterable<Path>) s.sorted(java.util.Comparator.reverseOrder())::iterator) {
                        Files.delete(p);
                    }
                }
            }
        }
        return to;
    }

    private List<String> promote(String slug, String feature) throws IOException {
        try {
            Path dir = projectDir.resolve("src/test/resources/features");
            java.util.Set<String> before = featureNames(dir);
            List<String> written = feature.isEmpty() ? Promoter.write(generate(slug), projectDir)
                    : Promoter.appendToFeature(generate(slug), projectDir, feature);
            for (String name : featureNames(dir)) {
                if (!before.contains(name) || name.equals(feature)) {
                    meta.touch(ProjectMeta.featureKey(name)); // new test, or one that just gained a scenario
                }
            }
            return written;
        } catch (IOException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ security

    private boolean hostAllowed(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        int port = server.getAddress().getPort();
        return host != null && (host.equals("127.0.0.1:" + port) || host.equals("localhost:" + port));
    }

    /** A valid token in the URL (first visit), in the header, or in the cookie set on the first visit. */
    private boolean authorised(HttpExchange ex) {
        String q = query(ex, "t");
        if (token.equals(q)) {
            ex.getResponseHeaders().add("Set-Cookie", "ebs_token=" + token + "; Path=/; HttpOnly; SameSite=Strict");
            return true;
        }
        return tokenHeaderOk(ex) || token.equals(cookie(ex, "ebs_token"));
    }

    private boolean tokenHeaderOk(HttpExchange ex) {
        return token.equals(ex.getRequestHeaders().getFirst("X-Token"));
    }

    private static String cookie(HttpExchange ex, String name) {
        List<String> headers = ex.getRequestHeaders().get("Cookie");
        if (headers != null) {
            for (String h : headers) {
                for (String part : h.split(";")) {
                    String[] kv = part.trim().split("=", 2);
                    if (kv.length == 2 && kv[0].equals(name)) {
                        return kv[1];
                    }
                }
            }
        }
        return "";
    }

    // ------------------------------------------------------------------ static content

    private void servePage(HttpExchange ex) throws IOException {
        try (InputStream in = UiServer.class.getResourceAsStream("/ui/index.html")) {
            if (in == null) {
                send(ex, 500, "text/plain", "GUI page missing from the build");
                return;
            }
            send(ex, 200, "text/html; charset=utf-8", new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("{{FLOW_JS}}", com.centroid.testautomation.core.report.FlowScript.source())
                    .replace("{{TOKEN}}", token));
        }
    }

    private void serveHistory(HttpExchange ex, String relative) throws IOException {
        int slash = relative.indexOf('/');
        String id = slash < 0 ? relative : relative.substring(0, slash);
        if (!ReportHistory.ID.matcher(id).matches()) {
            send(ex, 404, "text/plain", "Unknown run");
            return;
        }
        if (slash < 0) { // keep relative links (css, images) working
            ex.getResponseHeaders().set("Location", "/history/" + id + "/index.html");
            ex.sendResponseHeaders(302, -1);
            return;
        }
        serveFrom(ex, jobs.historyDir().resolve(id).normalize(), relative.substring(slash + 1));
    }

    private void serveReport(HttpExchange ex, String relative) throws IOException {
        serveFrom(ex, projectDir.resolve("target/cucumber-html-reports").normalize(), relative);
    }

    private void serveFrom(HttpExchange ex, Path root, String relative) throws IOException {
        Path file = root.resolve(relative.isEmpty() ? "index.html" : relative).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            send(ex, 404, "text/plain", "Report file not found. Run the tests first.");
            return;
        }
        String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        String type = name.endsWith(".html") ? "text/html; charset=utf-8" : name.endsWith(".css") ? "text/css"
                : name.endsWith(".png") ? "image/png" : name.endsWith(".js") ? "text/javascript" : "application/octet-stream";
        byte[] data = Files.readAllBytes(file);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, data.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(data);
        }
    }

    // ------------------------------------------------------------------ helpers

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(HttpExchange ex) throws IOException {
        byte[] raw = ex.getRequestBody().readNBytes(MAX_BODY + 1);
        if (raw.length > MAX_BODY) {
            throw new IllegalArgumentException("Request too large");
        }
        if (raw.length == 0) {
            return Map.of();
        }
        Object parsed = new Json().toType(new String(raw, StandardCharsets.UTF_8), Object.class);
        if (parsed instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        throw new IllegalArgumentException("Expected a JSON object");
    }

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? "" : v.toString();
    }

    private static String query(HttpExchange ex, String name) {
        String q = ex.getRequestURI().getRawQuery();
        if (q != null) {
            for (String part : q.split("&")) {
                String[] kv = part.split("=", 2);
                if (kv[0].equals(name)) {
                    return kv.length > 1 ? java.net.URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "";
                }
            }
        }
        return "";
    }

    private static long parseLong(String s, long fallback) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        send(ex, status, "application/json; charset=utf-8", new Json().toJson(payload));
    }

    private static void send(HttpExchange ex, int status, String type, String text) throws IOException {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(status, data.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(data);
        }
    }

    /** Lists the models of the configured local Ollama (loopback only), for the Local AI settings card. */
    private static Map<String, Object> aiModelsJson() {
        ConfigManager c = ConfigManager.getInstance();
        java.net.URI url = com.centroid.testautomation.core.ai.AiSettings.configuredUrl();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("enabled", c.getBoolean("ai.enabled", false));
        out.put("url", url.toString());
        out.put("model", c.get("ai.model", com.centroid.testautomation.core.ai.AiSettings.DEFAULT_MODEL));
        out.put("visionEnabled", c.getBoolean("ai.vision.enabled", false));
        out.put("visionModel", c.get("ai.vision.model", "gemma4"));
        if (!com.centroid.testautomation.core.ai.AiSettings.isLoopback(url)) {
            out.put("reachable", false);
            out.put("models", List.of());
            out.put("message", "The Ollama address must be localhost or 127.0.0.1.");
            return out;
        }
        var settings = new com.centroid.testautomation.core.ai.AiSettings(true, url, "", java.time.Duration.ofSeconds(5), 0);
        var models = new com.centroid.testautomation.core.ai.OllamaClient(settings).listModels();
        out.put("reachable", models.isPresent());
        out.put("models", models.orElse(List.of()));
        var client = new com.centroid.testautomation.core.ai.OllamaClient(settings);
        List<String> vision = new java.util.ArrayList<>();
        for (String m : models.orElse(List.of())) {
            if (client.capabilities(m).map(caps -> caps.contains("vision")).orElse(false)) {
                vision.add(m);
            }
        }
        out.put("visionModels", vision);
        out.put("message", models.isPresent() ? models.get().size() + " model(s) installed"
                : "Ollama is not reachable at " + url + ". Start it with `ollama serve`.");
        return out;
    }
}
