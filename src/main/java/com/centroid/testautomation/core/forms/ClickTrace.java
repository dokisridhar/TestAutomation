package com.centroid.testautomation.core.forms;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Counts, per scenario, which layer found each Forms click, so the report can say how it was found. */
public final class ClickTrace {
    private static final ThreadLocal<Map<String, List<String>>> USED = ThreadLocal.withInitial(LinkedHashMap::new);

    private static final Logger LOG = LoggerFactory.getLogger(ClickTrace.class);
    private static final String COMPARED = "compared-with-recording";
    private static final String MATCHED = "matched-recording";
    private static final List<String> RANK = List.of("agent", "OCR", "image", "vision", "position");
    /** File the recorder writes: window-relative "x,y" of a click -> the layer that named it. */
    public static final String LAYERS_FILE = "click-layers.properties";
    /** Clicks made by the step now running: {how, label} pairs, drained after each step for the report. */
    private static final ThreadLocal<List<String[]>> STEP = ThreadLocal.withInitial(ArrayList::new);
    private static final ThreadLocal<String> AT = new ThreadLocal<>();
    private static final Properties RECORDING = new Properties();
    private static Properties expected;

    private ClickTrace() {
    }

    /** Recorder: remember which layer named the click at window-relative (x,y). */
    public static synchronized void recorded(int x, int y, String how) {
        RECORDING.setProperty(x + "," + y, how);
    }

    /** Recorder: appends what {@link #recorded} collected to {@code file}, then forgets it. */
    public static synchronized void saveRecorded(Path file) {
        if (RECORDING.isEmpty()) {
            return;
        }
        try {
            Properties all = new Properties();
            if (Files.exists(file)) {
                try (InputStream in = Files.newInputStream(file)) {
                    all.load(in);
                }
            }
            all.putAll(RECORDING);
            try (OutputStream out = Files.newOutputStream(file)) {
                all.store(out, "Layer that named each recorded Forms click (x,y relative to the Forms window)");
            }
        } catch (IOException e) {
            LOG.warn("Could not save {}: {}", file, e.getMessage());
        }
        RECORDING.clear();
        expected = null;
    }

    /** Replay: the position of the click about to be found, so {@link #record} can compare with the recording. */
    public static void expect(int x, int y) {
        AT.set(x + "," + y);
    }

    private static synchronized String recordedLayer() {
        String at = AT.get();
        if (at == null) {
            return null;
        }
        if (expected == null) {
            expected = new Properties();
            try (InputStream in = ClickTrace.class.getClassLoader().getResourceAsStream(LAYERS_FILE)) {
                if (in != null) {
                    expected.load(in);
                }
            } catch (IOException e) {
                LOG.debug("No {}: {}", LAYERS_FILE, e.getMessage());
            }
        }
        return expected.getProperty(at);
    }

    public static void reset() {
        USED.get().clear();
    }

    /** @param how agent, OCR, image, vision or position */
    public static void record(String how, String label) {
        USED.get().computeIfAbsent(how, k -> new ArrayList<>()).add(label);
        STEP.get().add(new String[] {how, label});
        String was = recordedLayer();
        if (was != null) {
            USED.get().computeIfAbsent(COMPARED, k -> new ArrayList<>()).add(label);
            if (RANK.indexOf(how) <= RANK.indexOf(was)) {
                USED.get().computeIfAbsent(MATCHED, k -> new ArrayList<>()).add(label);
            }
        }
        if (was != null && RANK.indexOf(how) > RANK.indexOf(was)) {
            LOG.warn("Click '{}' was found by {} but was named by {} when recorded: the control is harder to find now "
                    + "(layout, scale or label changed, or the agent did not report it)", label, how, was);
            USED.get().computeIfAbsent("weaker-than-recording", k -> new ArrayList<>()).add(label);
        }
    }

    /** @return e.g. "Forms clicks found by: agent 12, OCR 3, position 2 (Find, Reason)"; empty when there were none */
    public static String summary() {
        return summary("Forms clicks found by: ");
    }

    public static String summary(String prefix) {
        Map<String, List<String>> m = USED.get();
        if (m.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(prefix);
        boolean first = true;
        for (var e : m.entrySet()) {
            if (COMPARED.equals(e.getKey()) || MATCHED.equals(e.getKey())) {
                continue;
            }
            sb.append(first ? "" : ", ").append(e.getKey()).append(' ').append(e.getValue().size());
            first = false;
        }
        List<String> weak = new ArrayList<>(m.getOrDefault("position", List.of()));
        if (!weak.isEmpty()) {
            sb.append(" | by position only: ").append(String.join(", ", weak));
        }
        return sb.toString();
    }
    /** Forget the clicks of the previous step; call before each step. */
    public static void startStep() {
        STEP.get().clear();
    }

    /** @return JSON [{"how":"OCR","label":"Find"},...] for the step that just ran, or "" when it made no Forms click */
    public static String drainStepJson() {
        List<String[]> clicks = STEP.get();
        if (clicks.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < clicks.size(); i++) {
            sb.append(i == 0 ? "" : ",").append("{\"how\":").append(q(clicks.get(i)[0]))
                    .append(",\"label\":").append(q(clicks.get(i)[1])).append('}');
        }
        clicks.clear();
        return sb.append(']').toString();
    }

    /** @return JSON {"counts":{"agent":12,...},"positionOnly":["Find"],"weaker":[...]} for the report; empty when no clicks */
    public static String reportJson() {
        Map<String, List<String>> m = USED.get();
        if (m.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("{\"counts\":{");
        boolean first = true;
        for (var e : m.entrySet()) {
            if ("weaker-than-recording".equals(e.getKey()) || COMPARED.equals(e.getKey()) || MATCHED.equals(e.getKey())) {
                continue;
            }
            sb.append(first ? "" : ",").append(q(e.getKey())).append(':').append(e.getValue().size());
            first = false;
        }
        sb.append("},\"positionOnly\":").append(arr(m.get("position")));
        sb.append(",\"weaker\":").append(arr(m.get("weaker-than-recording")));
        sb.append(",\"compared\":").append(m.getOrDefault(COMPARED, List.of()).size());
        sb.append(",\"matched\":").append(m.getOrDefault(MATCHED, List.of()).size()).append('}');
        return sb.toString();
    }

    private static String arr(List<String> list) {
        StringBuilder sb = new StringBuilder("[");
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                sb.append(i == 0 ? "" : ",").append(q(list.get(i)));
            }
        }
        return sb.append(']').toString();
    }

    private static String q(String text) {
        return "\"" + String.valueOf(text).replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ") + "\"";
    }
}
