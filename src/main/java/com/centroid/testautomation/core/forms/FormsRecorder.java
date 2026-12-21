package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.record.RecordedEvent;
import com.centroid.testautomation.core.record.SecretLabels;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Records what the user does in Oracle Forms, through the agent's event listener (nothing is clicked or typed). */
public final class FormsRecorder {

    private static final Logger LOG = LoggerFactory.getLogger(FormsRecorder.class);

    private final FormsAgentClient client;
    private boolean started;
    private String lastState = "";

    public FormsRecorder(FormsAgentClient client) {
        this.client = client;
    }

    /** Parses the agent's recording lines ({@code ts, type, window, kind, label, value, class}); damaged lines are skipped. */
    public static List<RecordedEvent> parse(List<String> lines) {
        List<RecordedEvent> out = new ArrayList<>();
        for (String line : lines) {
            String[] c = line.split("\t", -1);
            if (line.startsWith("ERROR")) {
                LOG.debug("Forms agent reported: {}", line);
                continue;
            }
            if (c.length < 7) {
                LOG.debug("Skipped a damaged Forms recording line ({} columns instead of 7)", c.length);
                continue;
            }
            try {
                String label = c[4];
                String value = c[5];
                // The agent already masks; mask again here so an older agent can never leak a typed secret.
                if ("CHAR".equals(c[1]) && SecretLabels.looksSecret(label)) {
                    value = "*";
                }
                out.add(new RecordedEvent(Long.parseLong(c[0]), RecordedEvent.FORMS, c[1], c[3], c[2], label, value,
                        diagnostics(c)));
            } catch (NumberFormatException e) {
                LOG.debug("Skipped a Forms recording line with a bad timestamp");
            }
        }
        return out;
    }

    /**
     * What the agent saw about the component, for CLICK and KEY events: {@code class:..;x:..;y:..;via:..}. Position is
     * relative to the window. It is kept so an unnamed click can be traced; it never holds typed text.
     */
    static String diagnostics(String[] c) {
        if (!"CLICK".equals(c[1]) && !"KEY".equals(c[1])) {
            return "";
        }
        StringBuilder s = new StringBuilder("class:").append(c[6].replace(';', ','));
        if (c.length > 8 && !"-1".equals(c[7])) {
            s.append(";x:").append(c[7]).append(";y:").append(c[8]);
        }
        if (c.length > 9 && !c[9].isBlank()) {
            s.append(";via:").append(c[9]);
        }
        return s.toString();
    }

    /** Starts listening once Forms is attached; returns true when the listener is active. Call repeatedly until it is. */
    public boolean ensureStarted() {
        if (!started) {
            boolean enabled = client.isEnabled();
            started = enabled && client.startRecording();
            String state = !enabled ? "agent disabled (forms.agent.enabled=false), Forms is not recorded"
                    : started ? "listening to Forms" : "waiting for Forms to start (the agent is not attached yet)";
            if (!state.equals(lastState)) {
                LOG.info("Forms recording: {}", state);
                lastState = state;
            }
        }
        return started;
    }

    public List<RecordedEvent> drain() {
        if (!started) {
            return List.of();
        }
        List<String> lines = client.drainRecording();
        if (!lines.isEmpty()) {
            LOG.debug("Forms agent returned {} recording line(s)", lines.size());
        }
        return parse(lines);
    }

    /** Screen bounds of the main Forms window (x, y, w, h), or empty; used to turn a recorded position into a screen point. */
    public java.util.Optional<int[]> windowBounds() {
        return started ? client.windowBounds() : java.util.Optional.empty();
    }

    public void stop() {
        if (started) {
            client.stopRecording();
            started = false;
        }
    }
}
