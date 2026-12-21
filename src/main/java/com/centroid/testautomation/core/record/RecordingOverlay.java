package com.centroid.testautomation.core.record;

import java.awt.Color;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.BorderLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A small always-on-top "REC" badge on the desktop, so the person recording can see that recording is on while they
 * work in an Oracle Forms applet, which a web page cannot draw on. It is a separate window of the recorder process:
 * it never touches the Forms client, never takes focus and never clicks. Where no display exists it does nothing.
 */
public final class RecordingOverlay implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(RecordingOverlay.class);

    private JWindow window;
    private JLabel label;
    private final String name;
    private final boolean playback;
    private final String position;
    private volatile String status = "";
    private final Runnable onStop;
    private JButton stopButton;

    private RecordingOverlay(String name, boolean playback, String position, Runnable onStop) {
        this.onStop = onStop;
        this.name = name;
        this.playback = playback;
        this.position = position;
    }

    /**
     * Shows the "automation test in progress" badge during playback. {@code position} is one of top-right (default),
     * top-left, bottom-right, bottom-left. Same rules as the REC badge: never takes focus, never clicks, inert
     * without a display.
     */
    public static RecordingOverlay showPlayback(String scenarioName, String position) {
        return create(new RecordingOverlay(scenarioName, true, position == null ? "top-right" : position,
                com.centroid.testautomation.core.RunStopSignal::request));
    }

    /** Updates the playback badge with the step now running. Safe to call often and from any thread. */
    public void updateStatus(String step) {
        status = step == null ? "" : step;
        if (window == null) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            if (window != null) {
                label.setText(text(0));
                place();
            }
        });
    }

    /** Shows the badge, or returns an inert overlay when there is no display. */
    public static RecordingOverlay show(String name) {
        return show(name, null);
    }

    /** As {@link #show(String)}, with a Stop button that runs {@code onStop} (null = no button). */
    public static RecordingOverlay show(String name, Runnable onStop) {
        return create(new RecordingOverlay(name, false, "top-right", onStop));
    }

    private static RecordingOverlay create(RecordingOverlay overlay) {
        if (GraphicsEnvironment.isHeadless()) {
            return overlay;
        }
        try {
            SwingUtilities.invokeAndWait(overlay::create);
        } catch (Exception | LinkageError e) {
            LOG.debug("Recording badge not shown: {}", e.toString());
            overlay.window = null;
        }
        return overlay;
    }

    private void create() {
        window = new JWindow();
        window.setAlwaysOnTop(true);
        window.setFocusableWindowState(false);
        label = new JLabel(text(0));
        label.setOpaque(true);
        label.setBackground(playback ? new Color(0x15, 0x65, 0xC0) : new Color(0xC6, 0x28, 0x28));
        label.setForeground(Color.WHITE);
        label.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
        label.setBorder(javax.swing.BorderFactory.createEmptyBorder(3, 8, 3, 8));
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(label.getBackground());
        panel.add(label, BorderLayout.CENTER);
        if (onStop != null) {
            // A click on a non-focusable window never steals focus from the browser or the Forms applet.
            stopButton = new JButton("■ Stop");
            stopButton.setFocusable(false);
            stopButton.setToolTipText(playback ? "Stop the test run" : "Stop recording and save");
            stopButton.addActionListener(e -> {
                stopButton.setEnabled(false);
                stopButton.setText("Stopping…");
                try {
                    onStop.run();
                } catch (RuntimeException ex) {
                    LOG.warn("Stop request failed: {}", ex.toString());
                    stopButton.setEnabled(true);
                    stopButton.setText("■ Stop");
                }
                place();
            });
            panel.add(stopButton, BorderLayout.EAST);
        }
        window.add(panel);
        place();
        window.setVisible(true);
    }

    private void place() {
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice()
                .getDefaultConfiguration().getBounds();
        window.pack();
        int maxWidth = screen.width / 3;
        if (window.getWidth() > maxWidth) {
            window.setSize(maxWidth, window.getHeight());
        }
        int insetTop = Toolkit.getDefaultToolkit().getScreenInsets(
                GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDefaultConfiguration()).top;
        int x = position.endsWith("left") ? screen.x + 12 : screen.x + screen.width - window.getWidth() - 12;
        int y = position.startsWith("bottom") ? screen.y + screen.height - window.getHeight() - 12
                : screen.y + insetTop + 8;
        window.setLocation(x, y);
    }

    private String text(int events) {
        if (playback) {
            return "▶ " + shortStep(status);
        }
        return "● REC  " + name + "  (" + events + " events)";
    }

    /** "Step 7/10: And ..." becomes "Step 7/10"; no step yet becomes "Test running". */
    static String shortStep(String status) {
        if (status == null || status.isBlank()) {
            return "Test running";
        }
        int colon = status.indexOf(':');
        return colon > 0 ? status.substring(0, colon).trim() : status.trim();
    }

    /** Updates the event count. Safe to call often and from any thread. */
    public void update(int events) {
        if (window == null) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            label.setText(text(events));
            place();
        });
    }

    @Override
    public void close() {
        if (window == null) {
            return;
        }
        Window w = window;
        window = null;
        SwingUtilities.invokeLater(w::dispose);
    }
}
