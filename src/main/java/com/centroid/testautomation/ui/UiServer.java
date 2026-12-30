package com.centroid.testautomation.ui;

import com.centroid.testautomation.core.report.ReportHistory;
import com.centroid.testautomation.core.config.AppProfile;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.learn.ClientProfile;
import com.centroid.testautomation.core.learn.Learned;
import com.centroid.testautomation.core.learn.LearningStore;
import com.centroid.testautomation.core.record.GeneratedFiles;
import com.centroid.testautomation.core.record.NameUtil;
import com.centroid.testautomation.core.record.NewFeature;
import com.centroid.testautomation.core.record.Promoter;
import com.centroid.testautomation.core.data.DataRun;
import com.centroid.testautomation.core.record.Parameterizer;
import com.centroid.testautomation.core.record.Revisions;
import com.centroid.testautomation.core.record.RecordedEvent;
import com.centroid.testautomation.core.record.Recording;
import com.centroid.testautomation.core.record.RecordingCleanup;
import com.centroid.testautomation.core.record.RecordingAnalyzer;
import com.centroid.testautomation.core.record.RecordingRequires;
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
    private static final int MAX_DATA_FILE = 5 * 1024 * 1024;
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

    // ------------------------------------------------------------------ assistant

    private static final java.util.regex.Pattern ASSISTANT_ADDRESS =
            java.util.regex.Pattern.compile("http://127\\.0\\.0\\.1:[0-9]+/\\?t=[0-9a-zA-Z]+");

    /**
     * Address of the assistant's page (tools/assistant), a separate program that is started when it is not already
     * running. It shares the log with tools/assistant/gui.sh, so that script can show and stop it.
     */
    private synchronized String assistantUrl() throws IOException {
        Path source = projectDir.resolve("tools/assistant/AgentGui.java");
        if (!Files.isRegularFile(source)) {
            throw new IllegalArgumentException("The assistant is not in this project (tools/assistant).");
        }
        Path log = projectDir.resolve("target/assistant/gui.log");
        String running = assistantAddress(log);
        if (running != null && answers(running)) {
            return running;
        }
        Files.createDirectories(log.getParent());
        Files.writeString(log, "");
        log.toFile().setReadable(false, false); // it holds the page's access token
        log.toFile().setReadable(true, true);
        Process started = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", String.join(java.io.File.pathSeparator, "target/classes", "src/test/resources", "target/lib/*"),
                "tools/assistant/AgentGui.java")
                .directory(projectDir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
        long until = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < until) {
            String address = assistantAddress(log);
            if (address != null) {
                return address;
            }
            if (!started.isAlive()) {
                break;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        started.destroy();
        throw new IllegalArgumentException("The assistant did not start. See target/assistant/gui.log.");
    }

    private static String assistantAddress(Path log) throws IOException {
        if (!Files.isRegularFile(log)) {
            return null;
        }
        java.util.regex.Matcher m = ASSISTANT_ADDRESS.matcher(Files.readString(log));
        String last = null;
        while (m.find()) {
            last = m.group();
        }
        return last;
    }

    private static boolean answers(String address) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) java.net.URI.create(address).toURL().openConnection();
            c.setConnectTimeout(2000);
            c.setReadTimeout(2000);
            try {
                return c.getResponseCode() == 200;
            } finally {
                c.disconnect();
            }
        } catch (IOException e) {
            return false;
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
                extra.add("-Ddebug.decisions=" + jobs.debugDecisions());
                if (Boolean.TRUE.equals(b.get("useOpen"))) {
                    extra.addAll(List.of("-Dreuse.oaf.session=true", "-Dreuse.forms.session=true",
                            "-D" + com.centroid.testautomation.core.record.FeatureSetup.KEEP_SESSION + "=true"));
                    com.centroid.testautomation.core.web.ReuseChrome.attachOption().ifPresent(extra::add);
                }
                boolean started = jobs.startRun(JobManager.Kind.RUN, new RunRequest(tags, str(b, "env"),
                        Boolean.TRUE.equals(b.get("headless")), extra));
                sendJson(ex, started ? 200 : 409, Map.of("started", started, "message", started ? "Started" : "Another job is running"));
            }
            case "POST data/inspect" -> {
                byte[] content;
                try (InputStream in = ex.getRequestBody()) {
                    content = in.readNBytes(MAX_DATA_FILE + 1);
                }
                if (content.length > MAX_DATA_FILE) {
                    throw new IllegalArgumentException("The data file is larger than 5 MB");
                }
                sendJson(ex, 200, new DataRunFiles(projectDir).inspect(query(ex, "feature"),
                        (int) parseLong(query(ex, "line"), 0), query(ex, "name"), content));
            }
            case "POST data/preview" -> {
                Map<String, Object> b = body(ex);
                Map<String, String> mapping = stringMap(b.get("mapping"));
                sendJson(ex, 200, Map.of("feature", new DataRunFiles(projectDir).generate(str(b, "feature"), intOf(b, "line"),
                        str(b, "upload"), mapping, intOf(b, "from"), intOf(b, "to"), str(b, "group"),
                        new DataRun.Navigation(str(b, "responsibility"), str(b, "function")),
                        stringMap(b.get("auto"))).feature()));
            }
            case "POST data/run" -> {
                requireConnection();
                Map<String, Object> b = body(ex);
                Map<String, String> mapping = stringMap(b.get("mapping"));
                String target = new DataRunFiles(projectDir).prepare(str(b, "feature"), intOf(b, "line"), str(b, "upload"),
                        mapping, intOf(b, "from"), intOf(b, "to"), str(b, "group"),
                        new DataRun.Navigation(str(b, "responsibility"), str(b, "function")),
                        stringMap(b.get("auto")));
                boolean started = jobs.startRun(JobManager.Kind.RUN, new RunRequest("not @none", str(b, "env"),
                        Boolean.TRUE.equals(b.get("headless")),
                        List.of("-Dcucumber.features=" + target, "-Ddebug.decisions=" + jobs.debugDecisions(),
                                // a failed group is closed and the next one starts, with no pause and no reused window
                                "-Ddata.run=true", "-Dplayback.pause.on.failure=false",
                                // groups that continue under one sign-in need the Forms window kept between them
                                "-Dreuse.forms.session=" + Files.readString(projectDir.resolve(target))
                                        .contains(DataRun.NEXT_GROUP))));
                sendJson(ex, started ? 200 : 409, Map.of("started", started, "message", started ? "Started" : "Another job is running"));
            }
            case "GET data/results" -> sendJson(ex, 200, DataResults.read(projectDir));
            case "POST debug" -> {
                jobs.setDebugDecisions(Boolean.TRUE.equals(body(ex).get("on")));
                sendJson(ex, 200, Map.of("on", jobs.debugDecisions()));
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
            case "GET live" -> sendJson(ex, 200, jobs.live());
            case "POST live" -> {
                jobs.control(str(body(ex), "action"));
                sendJson(ex, 200, jobs.live());
            }
            case "POST step/start" -> {
                requireConnection();
                boolean started = jobs.startStepThrough(str(body(ex), "slug"));
                sendJson(ex, started ? 200 : 409, Map.of("started", started, "message", started ? "Started" : "Another job is running"));
            }
            case "POST stop" -> {
                jobs.stop();
                sendJson(ex, 200, Map.of("stopping", true));
            }
            case "POST assistant/open" -> sendJson(ex, 200, Map.of("url", assistantUrl()));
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
            case "GET keys/differences" -> sendJson(ex, 200,
                    Map.of("values", com.centroid.testautomation.core.record.KeyboardHelp.pending()));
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
                    m.put("requires", RecordingRequires.load(projectDir.resolve("recordings").resolve(r.slug())));
                    m.putAll(stampJson(meta.of(ProjectMeta.recordingKey(r.slug()),
                            projectDir.resolve("recordings").resolve(r.slug()).resolve("recording.tsv"))));
                    list.add(m);
                }
                List<String> features = FeatureCatalog.scan(projectDir.resolve("src/test/resources/features")).stream()
                        .map(f -> String.valueOf(f.file())).toList();
                sendJson(ex, 200, Map.of("recordings", list, "features", features));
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
            case "POST chrome/open" -> {
                requireConnection();
                ConfigManager config = ConfigManager.getInstance();
                String url = config.getRequired("app.base.url").replaceAll("/+$", "")
                        + config.get("oaf.login.path", "/OA_HTML/AppsLocalLogin.jsp");
                boolean opened = com.centroid.testautomation.core.web.ReuseChrome.open(projectDir, url).isPresent();
                sendJson(ex, 200, Map.of("message", opened ? "Chrome opened - log in there, then use open windows"
                        : "That Chrome is already open"));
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
                List<String> after = RecordingRequires.parse(str(startBody, "after"));
                if (!after.isEmpty()) { // fail here, with a clear message, rather than in the recorder process
                    RecordingRequires.expand(projectDir.resolve("recordings"), recordingName, after);
                }
                boolean started = jobs.startRecording(recordingName, Boolean.parseBoolean(str(startBody, "resume")),
                        str(startBody, "steps"), Boolean.parseBoolean(str(startBody, "replayBefore")), after,
                        Boolean.parseBoolean(str(startBody, "useOpen")));
                if (started) {
                    meta.touch(ProjectMeta.recordingKey(NameUtil.slug(recordingName)));
                }
                sendJson(ex, started ? 200 : 409, Map.of("started", started, "message", started ? "Started" : "Another job is running"));
            }
            case "POST record/requires" -> {
                if (jobs.busy()) {
                    throw new IllegalArgumentException("Wait until the running job has finished");
                }
                Map<String, Object> b = body(ex);
                String slug = NameUtil.slug(str(b, "slug"));
                List<String> direct = RecordingRequires.parse(str(b, "requires"));
                RecordingRequires.expand(projectDir.resolve("recordings"), slug, direct);
                RecordingRequires.save(projectDir.resolve("recordings").resolve(slug), direct);
                meta.touch(ProjectMeta.recordingKey(slug));
                sendJson(ex, 200, Map.of("slug", slug, "requires", direct));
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
            case "GET ai/copilot/models" -> sendJson(ex, 200, copilotModelsJson());
            case "GET copilot/state" -> sendJson(ex, 200, copilotState());
            case "POST copilot/login" -> sendJson(ex, 200, copilotLoginStart());
            case "GET copilot/login/poll" -> {
                var in = com.centroid.testautomation.core.ai.CopilotService.get().signInState();
                sendJson(ex, 200, Map.of("state", in.state(), "message", in.message()));
            }
            case "POST copilot/logout" -> {
                try {
                    com.centroid.testautomation.core.ai.CopilotService.get().signOut();
                } catch (Exception e) {
                    throw new IllegalArgumentException("Copilot sign-out failed: " + e.getMessage());
                }
                sendJson(ex, 200, copilotState());
            }
            case "GET record/advice" -> sendJson(ex, 200, adviceJson(query(ex, "slug"), query(ex, "part"), "1".equals(query(ex, "fresh"))));
            case "POST record/advice/preview" -> {
                Map<String, Object> b = body(ex);
                List<RecordedEvent> events = loadEvents(str(b, "slug"));
                List<Map<String, String>> lines = new ArrayList<>();
                for (var l : com.centroid.testautomation.core.record.StepAdvisor.preview(events, changesOf(b, events))) {
                    lines.add(Map.of("kind", l.kind(), "text", l.text()));
                }
                sendJson(ex, 200, Map.of("lines", lines));
            }
            case "POST record/advice/apply" -> {
                idleOrFail();
                Map<String, Object> b = body(ex);
                String slug = NameUtil.slug(str(b, "slug"));
                Path folder = projectDir.resolve("recordings").resolve(slug);
                Path file = folder.resolve("recording.tsv");
                List<RecordedEvent> events = loadEvents(slug);
                var applied = changesOf(b, events);
                List<RecordedEvent> edited = com.centroid.testautomation.core.record.StepAdvisor.apply(events, applied);
                Map<String, String> oldKeys = new LinkedHashMap<>();
                for (String prov : List.of("ollama", "copilot")) {
                    oldKeys.put(prov, adviceKey(slug, prov));
                }
                int stepsBefore = com.centroid.testautomation.core.record.RecordingAnalyzer.steps(
                        com.centroid.testautomation.core.record.Recording.sorted(events)).size();
                Rerecord.save(slug, file, edited); // the previous version is kept as a backup
                boolean shiftOk = com.centroid.testautomation.core.record.RecordingAnalyzer.steps(
                        com.centroid.testautomation.core.record.Recording.sorted(edited)).size()
                        == com.centroid.testautomation.core.record.StepAdvisor.expectedSteps(stepsBefore, applied);
                shiftAdviceCaches(slug, oldKeys, applied, shiftOk);
                shiftDeleted(slug, applied, shiftOk);
                GeneratedFiles generated = generate(slug);
                for (Map.Entry<String, String> draft : generated.files().entrySet()) {
                    Path out = folder.resolve("draft").resolve(draft.getKey());
                    Files.createDirectories(out.getParent());
                    Files.writeString(out, draft.getValue());
                }
                meta.touch(ProjectMeta.recordingKey(slug));
                List<Map<String, Object>> shifts = new ArrayList<>();
                for (var c : applied) {
                    shifts.add(Map.of("step", c.step(), "op", c.op()));
                }
                sendJson(ex, 200, Map.of("applied", applied.size(), "changes", shifts));
            }
            case "POST record/advice/delete" -> {
                Map<String, Object> b = body(ex);
                sendJson(ex, 200, deleteAdvice(str(b, "slug"), b.get("id") == null ? null : String.valueOf(b.get("id"))));
            }
            case "POST record/advice/restore-deleted" -> sendJson(ex, 200, restoreDeletedAdvice(str(body(ex), "slug")));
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
            case "GET record/screens" -> sendJson(ex, 200, Map.of("screens",
                    com.centroid.testautomation.core.record.ScreenScan.load(recordingDir(query(ex, "slug")))));
            case "GET record/screen-image" -> {
                String image = query(ex, "file");
                if (image == null || !image.matches("[A-Za-z0-9_-]+\\.png")) {
                    throw new IllegalArgumentException("Not a screen picture name");
                }
                serveFrom(ex, recordingDir(query(ex, "slug")).resolve("screens").normalize(), image);
            }
            case "POST record/field-name" -> {
                Map<String, Object> b = body(ex);
                com.centroid.testautomation.core.forms.FieldNames.save(projectDir, str(b, "window"), str(b, "prompt"),
                        str(b, "name"));
                sendJson(ex, 200, Map.of("saved", true));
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
            case "GET revisions" -> sendJson(ex, 200, Map.of("revisions", Revisions.list(projectDir), "changed", Revisions.changed(projectDir)));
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
            case "GET revision/diff" -> sendJson(ex, 200, Map.of("diff", revision(() -> Revisions.diff(projectDir, query(ex, "file")))));
            case "POST revision/edit-step" -> {
                idleOrFail();
                Map<String, Object> b = body(ex);
                revision(() -> {
                    if ("delete-many".equals(str(b, "op")) && b.get("lines") instanceof List<?> picked) {
                        Revisions.deleteSteps(projectDir, str(b, "file"),
                                picked.stream().map(n -> ((Number) n).intValue()).toList());
                    } else if (("disable-many".equals(str(b, "op")) || "enable-many".equals(str(b, "op"))) && b.get("lines") instanceof List<?> picked) {
                        Revisions.toggleSteps(projectDir, str(b, "file"),
                                picked.stream().map(n -> ((Number) n).intValue()).toList(), "enable-many".equals(str(b, "op")));
                    } else {
                        Revisions.editStep(projectDir, str(b, "file"), intOf(b, "line"), str(b, "op"), b.get("text") == null ? "" : b.get("text").toString());
                    }
                    return "";
                });
                sendJson(ex, 200, Map.of("edited", true));
            }
            case "GET feature/steps" -> sendJson(ex, 200, Map.of("steps", NewFeature.steps(projectDir)));
            case "POST feature/new" -> {
                idleOrFail();
                Map<String, Object> b = body(ex);
                String file = revision(() -> NewFeature.create(projectDir, str(b, "name"), str(b, "start"),
                        b.get("flow") == null ? "" : b.get("flow").toString(), AppProfile.current().tag()));
                stampNewFeatures();
                sendJson(ex, 200, Map.of("file", file));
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

    private static Map<String, String> stringMap(Object value) {
        Map<String, String> out = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> m) {
            m.forEach((k, v) -> out.put(String.valueOf(k), String.valueOf(v)));
        }
        return out;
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
    private List<RecordedEvent> loadEvents(String slug) throws IOException {
        String clean = NameUtil.slug(slug);
        Path file = projectDir.resolve("recordings").resolve(clean).resolve("recording.tsv");
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("No such recording: " + clean);
        }
        return Recording.load(clean, file).events();
    }

    /** The changes the user accepted. Only the known operations are allowed and the step must exist: nothing else is trusted. */
    private static List<com.centroid.testautomation.core.record.StepAdvisor.Change> changesOf(Map<String, Object> b, List<RecordedEvent> events) {
        if (!(b.get("changes") instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException("Pick at least one suggestion");
        }
        List<com.centroid.testautomation.core.record.StepAdvisor.Change> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m) || !(m.get("step") instanceof Number step)) {
                throw new IllegalArgumentException("A suggestion has no step number");
            }
            String op = String.valueOf(m.get("op"));
            if (!com.centroid.testautomation.core.record.StepAdvisor.OPS.contains(op)
                    || !com.centroid.testautomation.core.record.StepAdvisor.validStep(events, step.intValue())) {
                throw new IllegalArgumentException("Not a valid suggestion: " + op + " after step " + step);
            }
            out.add(new com.centroid.testautomation.core.record.StepAdvisor.Change(step.intValue(), op,
                    m.get("input") == null ? "" : m.get("input").toString()));
        }
        return out;
    }

    /** The chat models of the signed-in Copilot account, for the AI page when Copilot is chosen. */
    private static Map<String, Object> copilotModelsJson() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            var models = com.centroid.testautomation.core.ai.CopilotService.get().models();
            out.put("models", models.stream().map(m -> m.id()).toList());
            out.put("visionModels", models.stream().filter(m -> m.vision()).map(m -> m.id()).toList());
            out.put("message", models.size() + " model(s) available to your Copilot account");
        } catch (IllegalArgumentException e) {
            out.put("models", List.of());
            out.put("visionModels", List.of());
            out.put("message", e.getMessage());
        }
        return out;
    }

    private static Map<String, Object> copilotState() {
        var st = com.centroid.testautomation.core.ai.CopilotService.get().status();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("signedIn", st.signedIn());
        m.put("login", st.login());
        m.put("message", st.message());
        m.put("selected", com.centroid.testautomation.core.ai.AiProviders.copilotSelected());
        return m;
    }

    /** Starts the Copilot device sign-in; the page gets the short code and the address to type it at. */
    private static Map<String, Object> copilotLoginStart() {
        try {
            var code = com.centroid.testautomation.core.ai.CopilotService.get().startSignIn();
            return Map.of("userCode", code.userCode(), "url", code.verificationUri(), "interval", 3, "expiresIn", code.expiresInSeconds());
        } catch (Exception e) {
            throw new IllegalArgumentException(e.getMessage() == null ? "Could not start the Copilot sign-in" : e.getMessage());
        }
    }

    /**
     * @param part {@code rules} (fast, always on this machine), {@code model} (only the local model's extras, slow) or
     *             empty for both. The page asks for the two separately so it can show the model's progress.
     */
    private Map<String, Object> adviceJson(String slug, String part, boolean fresh) throws IOException {
        List<RecordedEvent> events = loadEvents(slug);
        String provider = com.centroid.testautomation.core.ai.AiProviders.selected();
        Path cacheFile = projectDir.resolve("recordings").resolve(NameUtil.slug(slug)).resolve("advice-model-" + provider + ".json");
        String cacheKey = adviceKey(slug, provider);
        if (fresh && "model".equals(part)) {
            // A fresh list means a fresh list: no saved answer of any provider (Ollama or Copilot) is kept.
            try (var saved = Files.list(cacheFile.getParent())) {
                for (Path f : saved.filter(x -> x.getFileName().toString().startsWith("advice-model-")).toList()) {
                    Files.deleteIfExists(f);
                }
            }
        }
        if ("cached".equals(part) || ("model".equals(part) && !fresh)) {
            Map<String, Object> hit = readAdviceCache(cacheFile, cacheKey);
            if (hit != null) {
                return hit;
            }
            if ("cached".equals(part)) {
                return Map.of("suggestions", List.of(), "ai", "none", "summary", "", "where", "", "cloud", false, "cached", false);
            }
        }
        var rules = new ArrayList<>(com.centroid.testautomation.core.record.StepAdvisor.advise(events));
        boolean wantRules = !"model".equals(part);
        boolean wantModel = !"rules".equals(part);
        var found = new ArrayList<com.centroid.testautomation.core.record.StepAdvisor.Suggestion>();
        if (wantRules) {
            found.addAll(rules);
        }
        String ai = "off";
        String summary = "";
        boolean github = com.centroid.testautomation.core.ai.AiProviders.cloudSelected();
        String where = com.centroid.testautomation.core.ai.AiProviders.displayName();
        boolean aiOn = !"off".equals(com.centroid.testautomation.core.ai.AiProviders.selected());
        if (aiOn && !wantModel) {
            ai = "on";
        } else if (aiOn) {
            try {
                var advisor = com.centroid.testautomation.core.ai.AiStepAdvisor.fromConfig();
                if (advisor.isPresent()) {
                    var result = advisor.get().adviseWithSummary(RecordingAnalyzer.analyze(events), rules);
                    var extra = result.suggestions();
                    summary = result.summary();
                    found.addAll(extra);
                    where = advisor.get().label();
                    ai = "on: " + extra.size() + " extra suggestion" + (extra.size() == 1 ? "" : "s");
                } else {
                    ai = "not used: " + com.centroid.testautomation.core.ai.AiProviders
                            .problem(com.centroid.testautomation.core.ai.AiProviders.textModel()).orElse("no model");
                }
            } catch (IllegalArgumentException e) {
                ai = "not used: " + e.getMessage();
            }
        }
        found.sort(java.util.Comparator.comparingInt(com.centroid.testautomation.core.record.StepAdvisor.Suggestion::step));
        java.util.Set<String> deletedIds = readDeleted(slug);
        int deletedNow = (int) rules.stream().filter(r -> deletedIds.contains(r.id())).count();
        List<Map<String, Object>> list = new ArrayList<>();
        for (var f : found) {
            if ("rule".equals(f.source()) && deletedIds.contains(f.id())) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", f.id());
            m.put("source", f.source());
            m.put("step", f.step());
            m.put("op", f.op());
            m.put("title", f.title());
            m.put("reason", f.reason());
            m.put("prompt", f.prompt());
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("suggestions", list);
        out.put("ai", ai);
        out.put("summary", summary);
        out.put("where", where);
        out.put("cloud", github);
        out.put("cached", false);
        out.put("deleted", deletedNow);
        if (wantModel && aiOn && ai.startsWith("on")) {
            writeAdviceCache(cacheFile, cacheKey, out);
        }
        return out;
    }

    /**
     * After changes were applied, the saved model suggestions that were not used stay: their step numbers are moved to
     * where those steps are now, and the answer is saved again for the new steps. A suggestion that was applied, or whose
     * step was deleted, goes. If the step count is not what the changes predict, the saved answer is dropped (ask again)
     * rather than risk a suggestion pointing at the wrong step.
     */
    private void shiftAdviceCaches(String slug, Map<String, String> oldKeys, List<com.centroid.testautomation.core.record.StepAdvisor.Change> applied, boolean shiftOk) {
        for (var e : oldKeys.entrySet()) {
            Path cacheFile = projectDir.resolve("recordings").resolve(NameUtil.slug(slug)).resolve("advice-model-" + e.getKey() + ".json");
            try {
                Map<String, Object> hit = readAdviceCache(cacheFile, e.getValue());
                if (hit == null) {
                    continue;
                }
                if (!shiftOk) {
                    Files.deleteIfExists(cacheFile);
                    continue;
                }
                List<Map<String, Object>> kept = new ArrayList<>();
                for (Object o : (List<?>) hit.get("suggestions")) {
                    @SuppressWarnings("unchecked") Map<String, Object> m = new LinkedHashMap<>((Map<String, Object>) o);
                    String op = String.valueOf(m.get("op"));
                    int step = ((Number) m.get("step")).intValue();
                    boolean used = applied.stream().anyMatch(c -> c.step() == step && c.op().equals(op));
                    int now = com.centroid.testautomation.core.record.StepAdvisor.mapStep(step, applied);
                    if (used || now < 1) {
                        continue;
                    }
                    m.put("step", now);
                    m.put("id", op + ":" + now);
                    m.put("title", com.centroid.testautomation.core.ai.AiStepAdvisor.titleFor(op, now));
                    m.put("prompt", com.centroid.testautomation.core.ai.AiStepAdvisor.askFor(op, now));
                    kept.add(m);
                }
                hit.put("suggestions", kept);
                hit.remove("cached");
                writeAdviceCache(cacheFile, adviceKey(slug, e.getKey()), hit);
            } catch (IOException | RuntimeException ex) {
                LOG.warn("Could not move the helper cache to the new steps: {}", ex.getMessage());
                try {
                    Files.deleteIfExists(cacheFile);
                } catch (IOException ignored) {
                    // a stale file is ignored by its key anyway
                }
            }
        }
    }

    // ---- Deleted suggestions: kept on the server, per recording, so they stay gone on every browser and after a restart ----

    private Path deletedFile(String slug) {
        return projectDir.resolve("recordings").resolve(NameUtil.slug(slug)).resolve("advice-deleted.json");
    }

    /** Ids (op:step) of rule suggestions the user deleted. The model's deleted ones are removed from its saved answer instead. */
    private java.util.Set<String> readDeleted(String slug) {
        try {
            Path f = deletedFile(slug);
            if (Files.isRegularFile(f)) {
                @SuppressWarnings("unchecked") Map<String, Object> m = new Json().toType(Files.readString(f, StandardCharsets.UTF_8), Map.class);
                java.util.Set<String> out = new java.util.LinkedHashSet<>();
                if (m.get("rule") instanceof List<?> l) {
                    l.forEach(x -> out.add(String.valueOf(x)));
                }
                return out;
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not read the deleted helper suggestions: {}", e.getMessage());
        }
        return new java.util.LinkedHashSet<>();
    }

    private void writeDeleted(String slug, java.util.Set<String> ids) throws IOException {
        Path f = deletedFile(slug);
        if (ids.isEmpty()) {
            Files.deleteIfExists(f);
        } else {
            Files.writeString(f, new Json().toJson(Map.of("rule", new ArrayList<>(ids))), StandardCharsets.UTF_8);
        }
    }

    /**
     * Deletes one suggestion ({@code id}) or every suggestion shown ({@code id} null), for good, on the server.
     * A rule suggestion is remembered as deleted (it would be worked out again otherwise). A model suggestion is removed
     * from its saved answer. The recording is never changed. What was applied is no longer offered, so it cannot be deleted
     * here; a model answer that no longer matches the steps is stale and is not edited.
     */
    private Map<String, Object> deleteAdvice(String slug, String id) throws IOException {
        List<RecordedEvent> events = loadEvents(slug);
        java.util.Set<String> deleted = readDeleted(slug);
        java.util.Set<String> ruleIds = new java.util.LinkedHashSet<>();
        for (var r : com.centroid.testautomation.core.record.StepAdvisor.advise(events)) {
            ruleIds.add(r.id());
        }
        int removed = 0;
        boolean found = false;
        for (String provider : List.of("ollama", "copilot")) {
            Path cacheFile = projectDir.resolve("recordings").resolve(NameUtil.slug(slug)).resolve("advice-model-" + provider + ".json");
            Map<String, Object> hit = readAdviceCache(cacheFile, adviceKey(slug, provider));
            if (hit == null) {
                continue;
            }
            List<Map<String, Object>> all = new ArrayList<>();
            for (Object o : (List<?>) hit.get("suggestions")) {
                @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
                all.add(m);
            }
            int before = all.size();
            all.removeIf(m -> "ai".equals(m.get("source")) && (id == null || id.equals(m.get("id"))));
            if (all.size() != before) {
                found = true;
                removed += before - all.size();
                hit.put("suggestions", all);
                hit.remove("cached");
                writeAdviceCache(cacheFile, adviceKey(slug, provider), hit);
            }
        }
        if (id == null) {
            deleted.addAll(ruleIds);
        } else if (ruleIds.contains(id)) {
            deleted.add(id);
            found = true;
            removed++;
        }
        if (id != null && !found) {
            throw new IllegalArgumentException("That suggestion is no longer there (the steps may have changed).");
        }
        writeDeleted(slug, deleted);
        return Map.of("deleted", removed);
    }

    /** Brings back the rule suggestions that were deleted (the model's deleted ones come back with "Ask the model again"). */
    private Map<String, Object> restoreDeletedAdvice(String slug) throws IOException {
        loadEvents(slug);
        writeDeleted(slug, new java.util.LinkedHashSet<>());
        return Map.of("restored", true);
    }

    /** The deleted ids follow their step when changes are applied; an applied or removed one is forgotten. */
    private void shiftDeleted(String slug, List<com.centroid.testautomation.core.record.StepAdvisor.Change> applied, boolean shiftOk) throws IOException {
        java.util.Set<String> now = new java.util.LinkedHashSet<>();
        if (shiftOk) {
            for (String id : readDeleted(slug)) {
                int colon = id.lastIndexOf(':');
                try {
                    String op = id.substring(0, colon);
                    int step = Integer.parseInt(id.substring(colon + 1));
                    int to = com.centroid.testautomation.core.record.StepAdvisor.mapStep(step, applied);
                    if (to > 0 && applied.stream().noneMatch(c -> c.step() == step && c.op().equals(op))) {
                        now.add(op + ":" + to);
                    }
                } catch (RuntimeException e) {
                    // an id of an unknown shape is dropped
                }
            }
        }
        writeDeleted(slug, now);
    }

    /** Key of a saved model answer: the recording's steps and the provider. A changed recording or a changed model makes it stale. */
    private String adviceKey(String slug, String provider) throws IOException {
        Path file = projectDir.resolve("recordings").resolve(NameUtil.slug(slug)).resolve("recording.tsv");
        try {
            var md = java.security.MessageDigest.getInstance("SHA-256");
            md.update(Files.readAllBytes(file));
            md.update(("|" + com.centroid.testautomation.core.ai.AiStepAdvisor.promptVersion() + "|" + provider + "|" + com.centroid.testautomation.core.config.ConfigManager.getInstance().get("ai.model", "")
                    + "|" + com.centroid.testautomation.core.config.ConfigManager.getInstance().get("ai.copilot.model", "")).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readAdviceCache(Path file, String key) {
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            Map<String, Object> m = new Json().toType(Files.readString(file, StandardCharsets.UTF_8), Map.class);
            if (!key.equals(m.get("key"))) {
                return null;
            }
            Map<String, Object> out = new LinkedHashMap<>(m);
            out.remove("key");
            out.put("cached", true);
            return out;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void writeAdviceCache(Path file, String key, Map<String, Object> answer) {
        try {
            Map<String, Object> m = new LinkedHashMap<>(answer);
            m.put("key", key);
            m.putIfAbsent("savedAt", java.time.Instant.now().toString());
            Files.writeString(file, new Json().toJson(m), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not save the helper cache: {}", e.getMessage());
        }
    }

    private List<Map<String, Object>> issuesJson(String slug) throws IOException {
        Path file = projectDir.resolve("recordings").resolve(NameUtil.slug(slug)).resolve("recording.tsv");
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("No such recording: " + NameUtil.slug(slug));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        var steps = RecordingAnalyzer.analyze(Recording.load(NameUtil.slug(slug), file).events());
        var issues = new ArrayList<>(com.centroid.testautomation.core.record.RecordingLint.check(steps));
        issues.addAll(com.centroid.testautomation.core.record.ScreenScan.check(steps,
                com.centroid.testautomation.core.record.ScreenScan.load(recordingDir(slug)), projectDir));
        for (var i : issues) {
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

    private Path recordingDir(String slug) {
        return projectDir.resolve("recordings").resolve(NameUtil.slug(slug));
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
        return RecordingGenerator.generate(Recording.load(safe, file), RecordingRequires.load(file.getParent()));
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

    /** Lists the models of the configured local Ollama (loopback only), for the AI settings card. */
    private static Map<String, Object> aiModelsJson() {
        ConfigManager c = ConfigManager.getInstance();
        java.net.URI url = com.centroid.testautomation.core.ai.AiSettings.configuredUrl();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("enabled", c.getBoolean("ai.enabled", false));
        out.put("provider", com.centroid.testautomation.core.ai.AiProviders.selected());
        out.put("copilotModel", com.centroid.testautomation.core.ai.CopilotService.textModel());
        out.put("copilotVisionModel", com.centroid.testautomation.core.ai.CopilotService.visionModel());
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
