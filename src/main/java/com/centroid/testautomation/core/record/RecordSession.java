package com.centroid.testautomation.core.record;

import com.centroid.testautomation.core.forms.ClickTrace;
import com.centroid.testautomation.core.Waits;
import com.centroid.testautomation.core.config.ConfigManager;
import com.centroid.testautomation.core.forms.FormsAgentClient;
import com.centroid.testautomation.core.forms.FormsRecorder;
import com.centroid.testautomation.core.report.AuditScreenshotManager;
import com.centroid.testautomation.core.web.DriverManager;
import com.centroid.testautomation.core.web.OafRecorder;
import com.centroid.testautomation.pages.web.ebs.OafLoginPage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.microsoft.playwright.PlaywrightException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records a manual session: opens the application login page in a visible browser, then captures what the user does in
 * the browser and in Oracle Forms until a file named {@code STOP} appears in the recording folder (the GUI creates
 * it), the browser is closed, or {@code record.max.minutes} pass. Then saves the recording and writes draft files.
 *
 * <p>Usage: {@code RecordSession <name>}. Output: {@code recordings/<slug>/recording.tsv} and
 * {@code recordings/<slug>/draft/...}. The recorder never types or clicks anything itself.
 */
public final class RecordSession {

    private static final Logger LOG = LoggerFactory.getLogger(RecordSession.class);

    /** Set by the Capture button on the desktop badge; the recording loop reads the highlighted field on its next turn. */
    /** Short name of the recording in progress; prefixes suggested capture names so two recordings rarely clash. */
    private static volatile String recordingPrefix = "";
    private static final java.util.concurrent.atomic.AtomicBoolean CAPTURE_REQUESTED = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean SCAN_REQUESTED = new java.util.concurrent.atomic.AtomicBoolean();

    private RecordSession() {
    }

    public static Path folderFor(String name) {
        return Path.of(ConfigManager.getInstance().get("record.dir", "recordings"), NameUtil.slug(name));
    }

    public static void main(String[] args) throws IOException {
        try {
            run(args);
        } catch (IOException | RuntimeException | Error e) {
            e.printStackTrace();
            System.exit(1);
        } finally {
            // Non-daemon AWT/Playwright threads can keep the JVM (and the GUI's progress bar) alive after the recording is saved.
            System.exit(0);
        }
    }

    private static void run(String[] rawArgs) throws IOException {
        // "--after a,b" (anywhere after the name): replay these recordings first, so this one starts mid-session
        String after = null;
        List<String> rest = new ArrayList<>(List.of(rawArgs));
        int at = rest.indexOf("--after");
        if (at >= 0) {
            after = at + 1 < rest.size() ? rest.get(at + 1) : "";
            rest.subList(at, Math.min(rest.size(), at + 2)).clear();
        }
        boolean useOpen = rest.remove("--use-open");
        String[] args = rest.toArray(String[]::new);
        if (args.length < 1 || args[0].isBlank()) {
            throw new IllegalArgumentException("Usage: RecordSession <name> [--continue | --rerecord N[-M] [--replay-before]]");
        }
        System.setProperty("browser.headless", "false");
        ConfigManager.reload();
        String name = args[0];
        recordingPrefix = NameUtil.slug(name);
        boolean resume = args.length > 1 && "--continue".equals(args[1]);
        Rerecord.Range range = args.length > 2 && "--rerecord".equals(args[1]) ? Rerecord.parse(args[2]) : null;
        boolean replayBefore = range != null && args.length > 3 && "--replay-before".equals(args[3]);
        Path folder = folderFor(name);
        Path recordingsDir = folder.toAbsolutePath().getParent();
        // setup recordings: the ones asked for now, else (when replaying before a re-record) the ones saved with the recording
        List<String> direct = after != null ? RecordingRequires.parse(after)
                : replayBefore ? RecordingRequires.load(folder) : List.<String>of();
        List<String> setup = RecordingRequires.expand(recordingsDir, recordingPrefix, direct); // fails before a browser opens
        for (String s : setup) {
            if (FeatureSetup.isFeature(s)) {
                continue; // already checked by expand
            }
            String blocked = PrefixReplayer.firstUnreplayable(s, Recording.load(s, recordingsDir.resolve(s).resolve("recording.tsv")).events());
            if (blocked != null) {
                throw new IllegalArgumentException("The setup recording '" + s + "' contains a step that cannot be replayed ('" + blocked + "').");
            }
        }
        Files.createDirectories(folder);
        if (after != null) {
            RecordingRequires.save(folder, direct);
        }
        Path stop = folder.resolve("STOP");
        Files.deleteIfExists(stop);
        Path file = folder.resolve("recording.tsv");
        // A re-recording is written to its own file until it is spliced in, so the original is never half-changed.
        Path target = range == null ? file : folder.resolve("rerecord.tsv");
        Path shots = folder.resolve("shots");

        List<RecordedEvent> events = new ArrayList<>();
        List<RecordedEvent> original = List.of();
        if (range != null) {
            if (!Files.isRegularFile(file)) {
                throw new IllegalArgumentException("Nothing to re-record: no recording named '" + name + "'");
            }
            original = Recording.load(name, file).events();
            Rerecord.eventSpan(original, range); // fail now, before a browser opens, if the steps do not exist
            Files.deleteIfExists(target);
            new Recording(name, List.of()).save(target);
            if (replayBefore) {
                String blocked = PrefixReplayer.firstUnreplayable(PrefixReplayer.prefix(original, range)); // fail before a browser opens
                if (blocked != null) {
                    throw new IllegalArgumentException("Steps before step " + range.from() + " contain a step that cannot be replayed ('"
                            + blocked + "'). Re-record without replaying first and navigate by hand.");
                }
                LOG.info("RE-RECORDING steps {} of '{}'. Steps 1-{} are replayed first; recording starts when the application is "
                        + "where step {} begins. Press Stop when done; the old steps are replaced.", range, name, range.from() - 1,
                        range.from());
            } else {
                LOG.info("RE-RECORDING steps {} of '{}'. Nothing is replayed: get the application to the screen where step {} starts, "
                        + "then do the new steps. Press Stop when done; the old steps are replaced.", range, name, range.from());
            }
        } else if (resume) {
            if (!Files.isRegularFile(file)) {
                throw new IllegalArgumentException("Nothing to continue: no recording named '" + name + "'");
            }
            events.addAll(Recording.load(name, file).events());
            LOG.info("CONTINUING '{}' after {} saved events. Navigate back to where you stopped; nothing is replayed.",
                    name, events.size());
        } else {
            new Recording(name, List.of()).save(file);
        }
        FormsRecorder forms = new FormsRecorder(FormsAgentClient.getInstance());
        try {
            DriverManager.getPage();
            OafLoginPage loginPage = new OafLoginPage();
            // use what is already open: do not navigate away from it
            boolean reusing = useOpen && setup.isEmpty() && !replayBefore && probeOpenSession();
            if (!reusing && (setup.isEmpty() || !FeatureSetup.isFeature(setup.get(0)))) {
                loginPage.openLoginPage();
            }
            for (String s : setup) {
                if (FeatureSetup.isFeature(s)) {
                    FeatureSetup.run(FeatureSetup.folder(recordingsDir), s);
                    continue;
                }
                PrefixReplayer.replayFlow(s, Recording.load(s, recordingsDir.resolve(s).resolve("recording.tsv")).events(), loginPage);
            }
            if (!setup.isEmpty()) {
                LOG.info("SETUP done ({}): recording starts from here.", String.join(", ", setup));
            }
            if (replayBefore) {
                PrefixReplayer.replay(recordingPrefix, original, range, loginPage); // recording has not started yet
            }
            recordLive(name, folder, target, events, forms, stop);
        } finally {
            forms.stop();
            DriverManager.quitDriver();
        }
        if (range != null) {
            if (events.isEmpty()) {
                throw new IllegalStateException("Nothing was recorded, so steps " + range + " were left as they were.");
            }
            int recordedNow = events.size();
            List<RecordedEvent> merged = Rerecord.apply(original, range, events);
            Rerecord.save(name, file, merged);
            Files.deleteIfExists(target);
            events = merged;
            LOG.info("RE-RECORDED steps {}: {} new events spliced in; the previous version is kept as {}.bak-*", range,
                    recordedNow, file.getFileName());
        } else {
            new Recording(name, events).save(file);
        }
        GeneratedFiles generated = writeDraft(name, folder, events);
        Files.deleteIfExists(folder.resolve("STOP"));
        String named = ClickTrace.summary("Forms clicks named by: ");
        if (!named.isEmpty()) {
            LOG.info("{}", named);
        }
        ClickTrace.reset();
        ClickTrace.saveRecorded(java.nio.file.Path.of("src/test/resources", ClickTrace.LAYERS_FILE));
        long unnamed = events.stream().filter(ClickNamer::needsName).count();
        if (unnamed > 0) {
            LOG.warn("{} Forms click(s) in '{}' have no name and will replay by window position, which breaks when the "
                    + "window size changes. Run RenameClicks on this recording, or re-record with OCR available.", unnamed, name);
        }
        LOG.info("RECORDING finished: {} events, {} draft files in {}", events.size(), generated.files().size(),
                folder.resolve("draft"));
    }

    /** Looks for an open application tab and an open Forms client, and says what it found. */
    private static boolean probeOpenSession() {
        boolean web = DriverManager.selectInstanceWindow();
        java.util.Optional<String> forms = FormsAgentClient.getInstance().formsJvmDisplayName();
        LOG.info("PROBE browser: {}", web ? "using the open tab " + DriverManager.getPage().url()
                : "no open tab of the application (the browser must be started with --remote-debugging-port and "
                        + "reuse.oaf.debugger.address set)");
        LOG.info("PROBE Forms: {}", forms.map(f -> "using the running client " + f).orElse("no running client found"));
        if (!web && forms.isEmpty()) {
            LOG.warn("Nothing open to use; starting from the login page.");
        }
        return web || forms.isPresent();
    }

    static GeneratedFiles writeDraft(String name, Path folder, List<RecordedEvent> events) throws IOException {
        GeneratedFiles generated = RecordingGenerator.generate(new Recording(name, events));
        for (Map.Entry<String, String> draft : generated.files().entrySet()) {
            Path out = folder.resolve("draft").resolve(draft.getKey());
            Files.createDirectories(out.getParent());
            Files.writeString(out, draft.getValue());
        }
        return generated;
    }

    /**
     * Records until {@code stop} exists (or the badge's Stop, Ctrl+Shift+S, a STOP file or the time limit), adding to
     * {@code events} and {@code file}. A {@code PAUSE} file holds the recording and {@code UNDO} drops the last step.
     */
    static void recordLive(String name, Path folder, Path file, List<RecordedEvent> events, FormsRecorder forms, Path stop)
            throws IOException {
        for (String f : List.of("PAUSE", "UNDO")) {
            Files.deleteIfExists(folder.resolve(f));
        }
        Files.deleteIfExists(stop);
        recordingPrefix = NameUtil.slug(name);
        CAPTURE_REQUESTED.set(false);
        SCAN_REQUESTED.set(false);
        OafRecorder oaf = new OafRecorder(DriverManager::getPage);
        oaf.poll(); // drop anything the page listener queued before this recording (for example during a replay)
        if (forms.ensureStarted()) {
            forms.drain();
        }
        try (RecordingOverlay overlay = RecordingOverlay.show(name, () -> touch(stop), () -> CAPTURE_REQUESTED.set(true))) {
            overlay.addButton("\u23ef", "Pause / resume recording", () -> {
                Path pause = folder.resolve("PAUSE");
                if (Files.exists(pause)) {
                    pause.toFile().delete();
                } else {
                    touch(pause);
                }
            });
            overlay.addButton("\u2315", "Scan this screen: save its field names and values", () -> SCAN_REQUESTED.set(true));
            overlay.addButton("\u232b", "Remove the last recorded step", () -> touch(folder.resolve("UNDO")));
            LOG.info("RECORDING started for '{}'. Use the application as normal; press Ctrl+Shift+S in the browser, Stop in the GUI, or the Stop button on the desktop badge, when you are done.", name);
            record(oaf, forms, events, () -> Files.exists(stop) || Files.exists(folder.resolve("STOP")), folder, overlay,
                    name, file, events.size(), folder.resolve("shots"));
        } finally {
            Files.deleteIfExists(folder.resolve("PAUSE"));
        }
    }

    private static void touch(Path file) {
        try {
            Files.writeString(file, "x");
        } catch (IOException e) {
            throw new IllegalStateException("Could not create " + file + ": " + e.getMessage(), e);
        }
    }

    /** The events without their last step; used by "Remove last step". */
    static List<RecordedEvent> withoutLastStep(List<RecordedEvent> events) {
        List<RecordedEvent> sorted = Recording.sorted(events);
        int steps = RecordingAnalyzer.steps(sorted).size();
        int keep = sorted.size();
        while (keep > 0 && RecordingAnalyzer.steps(sorted.subList(0, keep)).size() >= steps) {
            keep--;
        }
        return new ArrayList<>(sorted.subList(0, keep));
    }

    private static void record(OafRecorder oaf, FormsRecorder forms, List<RecordedEvent> events,
                               java.util.function.BooleanSupplier stopped, Path folder, RecordingOverlay overlay,
                               String name, Path file, int alreadySaved, Path shots) {
        int saved = alreadySaved;
        Instant deadline = Instant.now().plus(Duration.ofMinutes(ConfigManager.getInstance().getInt("record.max.minutes", 60)));
        Instant nextFormsCheck = Instant.MIN;
        boolean formsActive = false;
        PromptFrames frames = new PromptFrames();
        ClickNamer namer = new ClickNamer();
        PopListWatcher popLists = new PopListWatcher();
        Instant pausedAt = null;
        Instant nextScan = Instant.MIN;
        int scannedEvents = -1;
        ScreenScan screens = new ScreenScan(folder);
        try (screens) {
        while (!stopped.getAsBoolean() && !oaf.stopRequested() && Instant.now().isBefore(deadline)) {
            try {
                if (!DriverManager.hasOpenPage()) {
                    LOG.info("Browser closed - stopping the recording");
                    return;
                }
            } catch (PlaywrightException e) {
                LOG.info("Browser closed - stopping the recording");
                return;
            }
            boolean pause = Files.exists(folder.resolve("PAUSE"));
            if (pause || pausedAt != null) {
                // what is done while paused is read and thrown away, so it never reaches the recording
                oaf.poll();
                if (formsActive) {
                    forms.drain();
                }
                CAPTURE_REQUESTED.set(false);
                if (pause) {
                    if (pausedAt == null) {
                        pausedAt = Instant.now();
                        LOG.info("Recording PAUSED: nothing is recorded until you resume");
                    }
                    Duration held = Duration.between(pausedAt, Instant.now());
                    if (held.toMinutes() >= ConfigManager.getInstance().getInt("record.pause.max.minutes", 30)) {
                        LOG.info("Paused too long - saving and stopping the recording");
                        break;
                    }
                    overlay.notice(held.toMinutes() >= 5 ? "PAUSED " + held.toMinutes() + " min - resume or stop" : "PAUSED");
                    Waits.pause(Duration.ofMillis(300));
                    continue;
                }
                deadline = deadline.plus(Duration.between(pausedAt, Instant.now()));
                pausedAt = null;
                popLists = new PopListWatcher();
                overlay.notice(null);
                LOG.info("Recording RESUMED");
            }
            if (folder.resolve("UNDO").toFile().delete() && !events.isEmpty()) {
                List<RecordedEvent> kept = withoutLastStep(events);
                events.clear();
                events.addAll(kept);
                try {
                    new Recording(name, events).save(file);
                    saved = events.size();
                } catch (IOException e) {
                    LOG.warn("Could not save after removing the last step: {}", e.getMessage());
                }
                LOG.info("Removed the last recorded step");
                overlay.update(events.size());
            }
            int before = events.size();
            frames.capture(events);
            addAll(events, resolveCaptures(oaf.poll(), overlay));
            if (CAPTURE_REQUESTED.getAndSet(false)) {
                addAll(events, resolveCaptures(captureHighlighted(oaf, forms, events, overlay), overlay));
            }
            if (formsActive || Instant.now().isAfter(nextFormsCheck)) {
                nextFormsCheck = Instant.now().plusSeconds(2);
                formsActive = forms.ensureStarted();
                if (formsActive) {
                    if (events.isEmpty() || !events.get(events.size() - 1).isSecret()) {
                        namer.capture(AuditScreenshotManager::captureDesktop);
                        namer.captureUi(FormsAgentClient.getInstance()::snapshot);
                    }
                    List<RecordedEvent> got = nameClicks(namer, forms, forms.drain(), shots);
                    addAll(events, got);
                    addAll(events, popLists.picks(forms, got));
                }
            }
            boolean asked = SCAN_REQUESTED.getAndSet(false);
            // after every step, and now and then for what Forms fills in by itself
            if (formsActive && (asked || events.size() != scannedEvents || Instant.now().isAfter(nextScan))) {
                nextScan = Instant.now().plusSeconds(3);
                scannedEvents = events.size();
                scanScreen(screens, events, asked);
            }
            frames.savePromptShots(events, before, shots);
            takeShot(events, before, shots);
            saved = persist(file, events, saved);
            overlay.update(events.size());
            Waits.pause(Duration.ofMillis(300));
        }
        LOG.debug("Stop requested (or browser closed / time limit): taking the last events");
        if (pausedAt != null) {
            return; // stopped while paused: everything up to the pause is already saved
        }
        int before = events.size();
        addAll(events, resolveCaptures(oaf.poll(), overlay));
        List<RecordedEvent> last = nameClicks(namer, forms, forms.drain(), shots);
        addAll(events, last);
        addAll(events, popLists.picks(forms, last));
        frames.savePromptShots(events, before, shots);
        takeShot(events, before, shots);
        persist(file, events, saved);
        }
    }

    private static void scanScreen(ScreenScan screens, List<RecordedEvent> events, boolean force) {
        if (!events.isEmpty() && events.get(events.size() - 1).isSecret()) {
            return;
        }
        FormsAgentClient agent = FormsAgentClient.getInstance();
        agent.snapshot().ifPresent(s -> screens.scan(s, agent.windowBounds().orElse(null),
                AuditScreenshotManager::captureDesktop, force));
    }

    /**
     * The Capture button was pressed: reads the highlighted field. Tries the side the person used last first (a
     * browser field after a browser step, a Forms field after a Forms step), then the other side.
     */
    private static List<RecordedEvent> captureHighlighted(OafRecorder oaf, FormsRecorder forms, List<RecordedEvent> events,
                                                          RecordingOverlay overlay) {
        String lastSource = RecordedEvent.OAF;
        for (int i = events.size() - 1; i >= 0; i--) {
            if (!"CAPTURE".equals(events.get(i).type())) {
                lastSource = events.get(i).source();
                break;
            }
        }
        boolean formsFirst = RecordedEvent.FORMS.equals(lastSource);
        java.util.Optional<RecordedEvent> field = formsFirst ? forms.focusedField() : oaf.focusedField();
        if (field.isEmpty() && !formsFirst) {
            field = forms.focusedField();
        }
        // A disabled (display only) field, such as the PO number, cannot take focus: a click on it leaves the focus on
        // another field. So when the last thing done was a click on a different field, that field is the one meant.
        java.util.Optional<RecordedEvent> clicked = lastClickedField(events);
        if (clicked.isPresent() && !(field.isPresent() && field.get().label().equalsIgnoreCase(clicked.get().label().trim()))) {
            java.util.Optional<RecordedEvent> named = forms.fieldNamed(clicked.get().window(), clicked.get().label());
            if (named.isPresent()) {
                field = named;
            }
        }
        // After a Forms step never fall back to the browser: the page behind Forms still has a focused link
        // (for example the navigator's "Requisitions"), which would be recorded as a web capture of the wrong thing.
        if (field.isEmpty() && formsFirst) {
            // No field reports focus (common right after a click): use the field the person last clicked.
            for (int i = events.size() - 1; i >= 0 && field.isEmpty(); i--) {
                RecordedEvent e = events.get(i);
                if (RecordedEvent.FORMS.equals(e.source()) && "CLICK".equals(e.type()) && !e.label().isBlank()) {
                    field = forms.fieldNamed(e.window(), e.label());
                    break;
                }
            }
        }
        // Always confirm the field before it is recorded; Forms also offers every field that shows a value.
        boolean choose = field.isEmpty() && formsFirst;
        if (field.isPresent()) {
            RecordedEvent f = field.get();
            boolean forms2 = RecordedEvent.FORMS.equals(f.source());
            int answer = overlay.confirmField("Capture this field?\n\n" + (forms2 ? "Window: " + f.window() + "\n" : "Page: " + f.window() + "\n")
                    + "Field: " + (f.label().isBlank() ? "(focused field)" : f.label()) + "\nValue: "
                    + (f.value().length() > 120 ? f.value().substring(0, 120) + "..." : f.value()), forms2);
            if (answer < 0) {
                return List.of();
            }
            choose = answer == 1;
        }
        if (choose) {
            List<RecordedEvent> seen = forms.fieldsWithValues();
            if (seen.isEmpty()) {
                overlay.tell("No Forms field with a value was found.\n\n"
                        + "Click inside the field first, make sure it has a value (save first), then press Capture value again.");
                return List.of();
            }
            int pick = overlay.askChoice("These Forms fields show a value now.\n"
                    + "Pick the one to capture (window > field = value), or Cancel:",
                    seen.stream().map(e -> e.window() + " > " + e.label() + " = " + (e.value().length() > 60 ? e.value().substring(0, 60) + "..." : e.value())).toList());
            if (pick < 0) {
                return List.of();
            }
            field = java.util.Optional.of(seen.get(pick));
        }
        if (field.isEmpty()) {
            overlay.tell("No highlighted field was found, so nothing was captured.\n\nClick inside the field first (in Forms), "
                    + "or Alt+click the field or text in the browser, then press Capture value.");
            return List.of();
        }
        return List.of(field.get());
    }

    /** The Forms field the person clicked last, if nothing but drags and captures followed the click. */
    static java.util.Optional<RecordedEvent> lastClickedField(List<RecordedEvent> events) {
        for (int i = events.size() - 1; i >= 0; i--) {
            RecordedEvent e = events.get(i);
            if ("CAPTURE".equals(e.type()) || "DRAG".equals(e.type())) {
                continue;
            }
            return RecordedEvent.FORMS.equals(e.source()) && "CLICK".equals(e.type()) && "FIELD".equals(e.kind())
                    && !e.label().isBlank() ? java.util.Optional.of(e) : java.util.Optional.empty();
        }
        return java.util.Optional.empty();
    }

    /**
     * Turns a capture request (a browser Alt+click or the Capture button) into a CAPTURE event once the person has
     * named the value; the dialog shows the value read now so they can see it is the right field. A cancelled dialog
     * records nothing. All other events pass through unchanged.
     */
    private static List<RecordedEvent> resolveCaptures(List<RecordedEvent> polled, RecordingOverlay overlay) {
        if (polled.stream().noneMatch(e -> "CAPTUREREQ".equals(e.type()))) {
            return polled;
        }
        List<RecordedEvent> out = new ArrayList<>();
        for (RecordedEvent e : polled) {
            if (!"CAPTUREREQ".equals(e.type())) {
                out.add(e);
                continue;
            }
            String field = e.label().isBlank() ? "the highlighted field" : "'" + e.label() + "'";
            String base = e.label().isBlank() ? "value" : NameUtil.slug(e.label());
            String suggestion = recordingPrefix.isBlank() ? base : recordingPrefix + "_" + base;
            String answer = overlay.askName("Captured " + field + " = \"" + e.value() + "\"\n\nName to keep this value under "
                    + "(shown in the report; later steps can use {name}):", suggestion);
            if (answer == null) {
                LOG.info("Capture of {} cancelled", field);
                continue;
            }
            LOG.info("Capture step recorded: {} = '{}' as '{}'", field, e.value(), answer);
            out.add(new RecordedEvent(e.ts(), e.source(), "CAPTURE", "", e.window(), e.label(), NameUtil.slug(answer),
                    e.locator()));
        }
        return out;
    }

    /**
     * Java Web Start / security prompts are gone by the time the click is reported, so the normal "after" screenshot
     * never shows them. Until the first real Forms window appears this keeps the last few desktop frames in memory
     * and, when a click on such a prompt is recorded, saves the newest frame taken before the click as
     * {@code <ts>-before.png}. That picture is what an anchor for the prompt is cropped from. Frames are skipped
     * while a secret was just typed and are never written unless they belong to a prompt click.
     */
    private static final class PromptFrames {
        private record Frame(long at, byte[] png) { }

        private final java.util.ArrayDeque<Frame> frames = new java.util.ArrayDeque<>();
        private long lastAt;
        private boolean realFormsSeen;

        void capture(List<RecordedEvent> events) {
            long now = System.currentTimeMillis();
            if (realFormsSeen || now - lastAt < 600
                    || !ConfigManager.getInstance().getBoolean("record.screenshots", true)
                    || (!events.isEmpty() && events.get(events.size() - 1).isSecret())) {
                return;
            }
            lastAt = now;
            AuditScreenshotManager.captureDesktop().ifPresent(png -> {
                frames.addLast(new Frame(now, png));
                while (frames.size() > 6) {
                    frames.removeFirst();
                }
            });
        }

        void savePromptShots(List<RecordedEvent> events, int from, Path shots) {
            for (int i = from; i < events.size(); i++) {
                RecordedEvent e = events.get(i);
                if (!RecordedEvent.FORMS.equals(e.source())) {
                    continue;
                }
                if (!RecordingGenerator.isLauncherWindow(e.window())) {
                    realFormsSeen = true;
                    frames.clear();
                    continue;
                }
                if (!"CLICK".equals(e.type()) && !"KEY".equals(e.type())) {
                    continue;
                }
                Frame best = null;
                for (Frame f : frames) {
                    if (f.at() <= e.ts()) {
                        best = f;
                    }
                }
                if (best == null) {
                    continue;
                }
                try {
                    Files.createDirectories(shots);
                    Files.write(shots.resolve(e.ts() + "-before.png"), best.png());
                    LOG.debug("Saved the screen before the Java prompt click '{}' ({}-before.png)", e.label(), e.ts());
                } catch (IOException ex) {
                    LOG.warn("Could not save a recording screenshot: {}", ex.getMessage());
                }
            }
        }
    }

    /** Names unnamed Forms clicks by OCR of the frame taken just before them (see {@link ClickNamer}). */
    private static List<RecordedEvent> nameClicks(ClickNamer namer, FormsRecorder forms, List<RecordedEvent> captured, Path shots) {
        if (captured.stream().noneMatch(ClickNamer::needsName)) {
            return captured;
        }
        if (!namer.canName()) {
            if (!namer.warnedOff()) {
                LOG.warn("Unnamed Forms clicks will be recorded by position only: OCR is off (needs the bundled Tesseract, "
                        + "forms.ocr.click=true and record.name.clicks=true)");
            }
            return captured;
        }
        int[] window = forms.windowBounds().orElse(null);
        Path debugDir = ConfigManager.getInstance().getBoolean("record.debug.ocr", false) ? shots.resolve("ocr-debug") : null;
        List<RecordedEvent> named = new java.util.ArrayList<>();
        for (RecordedEvent e : captured) {
            RecordedEvent result = namer.name(e, window, debugDir);
            named.add(result);
            java.awt.image.BufferedImage crop = namer.takeAnchor(e.ts());
            int[] at = ClickNamer.position(e.locator());
            if (crop != null && at != null) {
                try {
                    var file = com.centroid.testautomation.core.forms.RecordedAnchors.save(crop, at[0], at[1],
                            "Control at window position " + at[0] + "," + at[1] + " with no readable name (recorded)");
                    LOG.info("Forms click at ({},{}) has no name: image anchor saved as {}", at[0], at[1], file);
                } catch (RuntimeException ex) {
                    LOG.warn("Could not save the image anchor for the click at ({},{}): {}", at[0], at[1], ex.getMessage());
                }
            }
        }
        return named;
    }

    /** Adds captured events and logs each one at DEBUG (the GUI's Full log), so a missing or odd step can be traced. */
    private static void addAll(List<RecordedEvent> events, List<RecordedEvent> captured) {
        for (RecordedEvent e : captured) {
            events.add(e);
            LOG.debug("Captured #{}: {}", events.size(), e.describe());
            if (RecordedEvent.FORMS.equals(e.source()) && "CLICK".equals(e.type()) && e.label().isBlank()) {
                LOG.info("Forms click #{} has no name ({}); it is kept in the draft as a TODO", events.size(), e.locator());
                com.centroid.testautomation.core.Decisions.recordForms("position", "click #" + events.size(),
                        "neither the agent, OCR nor vision could name it; it will replay from an image anchor if one was cut, else by window position");
            }
        }
    }

    /**
     * Saves one screenshot of what the user sees after the events added since {@code from} and attaches it to the last
     * of them (the GUI shows it next to the step). Browser only when every new event is a browser event, otherwise the
     * whole desktop (Forms is not in the browser). Nothing is captured when a new event is a secret, so a typed secret
     * can never end up in an image. A failed capture is logged and ignored: recording matters more than pictures.
     */
    private static void takeShot(List<RecordedEvent> events, int from, Path shots) {
        if (events.size() <= from) {
            return;
        }
        if (!ConfigManager.getInstance().getBoolean("record.screenshots", true)) {
            LOG.debug("No screenshot: record.screenshots is off");
            return;
        }
        List<RecordedEvent> added = events.subList(from, events.size());
        if (added.stream().anyMatch(RecordedEvent::isSecret)) {
            LOG.debug("No screenshot for step {}: the new events include a secret", events.size());
            return;
        }
        boolean forms = added.stream().anyMatch(e -> RecordedEvent.FORMS.equals(e.source()));
        var png = forms ? AuditScreenshotManager.captureDesktop() : AuditScreenshotManager.captureWeb();
        if (png.isEmpty()) {
            LOG.debug("No screenshot for step {}: the {} capture returned nothing (screen recording permission, or the browser is busy)",
                    events.size(), forms ? "desktop" : "browser");
            return;
        }
        RecordedEvent last = events.get(events.size() - 1);
        String file = String.format("%d-%d.png", last.ts(), events.size());
        try {
            Files.createDirectories(shots);
            Files.write(shots.resolve(file), png.get());
            events.set(events.size() - 1, last.withShot(file));
            LOG.debug("Screenshot for step {} ({}): {}", events.size(), forms ? "desktop" : "browser", file);
        } catch (IOException e) {
            LOG.warn("Could not save a recording screenshot: {}", e.getMessage());
        }
    }

    /** Appends events not yet on disk so a crash keeps the recording so far. A write problem is logged, not fatal. */
    private static int persist(Path file, List<RecordedEvent> events, int saved) {
        if (events.size() <= saved) {
            return saved;
        }
        try {
            Recording.append(file, events.subList(saved, events.size()));
            return events.size();
        } catch (IOException e) {
            LOG.warn("Could not save the recording so far ({}); will retry", e.getMessage());
            return saved;
        }
    }
}
