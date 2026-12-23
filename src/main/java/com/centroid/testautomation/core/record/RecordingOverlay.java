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
    private Runnable onCapture;
    private JButton stopButton;
    private JPanel panel;
    private JPanel buttonBar;
    private volatile String notice;
    private volatile int count;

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

    /**
     * As {@link #show(String, Runnable)}, plus a Capture button that runs {@code onCapture} (null = no button): the
     * person clicks it while a field is highlighted to keep that field's value for the report. The badge never takes
     * focus, so the highlighted field stays highlighted.
     */
    public static RecordingOverlay show(String name, Runnable onStop, Runnable onCapture) {
        RecordingOverlay overlay = new RecordingOverlay(name, false, "top-right", onStop);
        overlay.onCapture = onCapture;
        return create(overlay);
    }

    /**
     * Asks for a name in an always-on-top dialog and returns it, or {@code null} when cancelled. Without a display the
     * suggestion is used. Blocks the calling (recorder) thread, never the Swing thread.
     */
    public String askName(String message, String suggestion) {
        if (GraphicsEnvironment.isHeadless() || window == null) {
            return suggestion;
        }
        String[] answer = new String[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                javax.swing.JOptionPane pane = new javax.swing.JOptionPane(message, javax.swing.JOptionPane.QUESTION_MESSAGE,
                        javax.swing.JOptionPane.OK_CANCEL_OPTION);
                pane.setWantsInput(true);
                pane.setInitialSelectionValue(suggestion);
                javax.swing.JDialog dialog = pane.createDialog(null, "Capture value");
                dialog.setAlwaysOnTop(true);
                dialog.setVisible(true);
                Object chosen = pane.getInputValue();
                Object result = pane.getValue();
                answer[0] = result instanceof Integer i && i == javax.swing.JOptionPane.OK_OPTION && chosen instanceof String t
                        && !t.isBlank() ? t.trim() : null;
            });
        } catch (Exception e) {
            LOG.debug("Name prompt failed: {}", e.toString());
            return null;
        }
        return answer[0];
    }

    /** Lets the person pick one of {@code options} in an always-on-top dialog; returns its index, or -1 when cancelled. */
    public int askChoice(String message, java.util.List<String> options) {
        if (GraphicsEnvironment.isHeadless() || window == null || options.isEmpty()) {
            return -1;
        }
        int[] picked = {-1};
        try {
            SwingUtilities.invokeAndWait(() -> {
                javax.swing.JComboBox<String> box = new javax.swing.JComboBox<>(options.toArray(new String[0]));
                javax.swing.JOptionPane pane = new javax.swing.JOptionPane(new Object[] {message, box},
                        javax.swing.JOptionPane.QUESTION_MESSAGE, javax.swing.JOptionPane.OK_CANCEL_OPTION);
                javax.swing.JDialog dialog = pane.createDialog(null, "Capture value");
                dialog.setAlwaysOnTop(true);
                dialog.setVisible(true);
                if (pane.getValue() instanceof Integer i && i == javax.swing.JOptionPane.OK_OPTION) {
                    picked[0] = box.getSelectedIndex();
                }
            });
        } catch (Exception e) {
            LOG.debug("Choice prompt failed: {}", e.toString());
        }
        return picked[0];
    }

    /**
     * Asks whether the field shown is the one to capture. Returns 0 for yes, 1 for "choose another field" (only offered
     * when {@code canChoose}) and -1 when cancelled. Without a display the answer is yes.
     */
    public int confirmField(String message, boolean canChoose) {
        if (GraphicsEnvironment.isHeadless() || window == null) {
            return 0;
        }
        int[] result = {-1};
        String[] buttons = canChoose ? new String[] {"Yes, capture this", "Choose another field...", "Cancel"}
                : new String[] {"Yes, capture this", "Cancel"};
        try {
            SwingUtilities.invokeAndWait(() -> {
                javax.swing.JOptionPane pane = new javax.swing.JOptionPane(message, javax.swing.JOptionPane.QUESTION_MESSAGE,
                        javax.swing.JOptionPane.DEFAULT_OPTION, null, buttons, buttons[0]);
                javax.swing.JDialog dialog = pane.createDialog(null, "Capture value");
                dialog.setAlwaysOnTop(true);
                dialog.setVisible(true);
                Object v = pane.getValue();
                if (buttons[0].equals(v)) {
                    result[0] = 0;
                } else if (canChoose && buttons[1].equals(v)) {
                    result[0] = 1;
                }
            });
        } catch (Exception e) {
            LOG.debug("Confirm prompt failed: {}", e.toString());
        }
        return result[0];
    }

    /** Tells the person something in an always-on-top dialog (used when a capture finds nothing to read). */
    public void tell(String message) {
        if (GraphicsEnvironment.isHeadless() || window == null) {
            LOG.warn(message);
            return;
        }
        try {
            SwingUtilities.invokeAndWait(() -> {
                javax.swing.JOptionPane pane = new javax.swing.JOptionPane(message, javax.swing.JOptionPane.INFORMATION_MESSAGE);
                javax.swing.JDialog dialog = pane.createDialog(null, "Capture value");
                dialog.setAlwaysOnTop(true);
                dialog.setVisible(true);
            });
        } catch (Exception e) {
            LOG.warn(message);
        }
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
        panel = new JPanel(new BorderLayout());
        panel.setBackground(label.getBackground());
        panel.add(label, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 2, 0));
        buttonBar = buttons;
        buttons.setBackground(label.getBackground());
        if (onCapture != null) {
            JButton capture = new JButton("◉");
            capture.setFocusable(false);
            capture.setToolTipText("Capture (keep the value of the highlighted field for the report; in the browser you can also Alt+click any field or text)");
            capture.addActionListener(e -> {
                try {
                    onCapture.run();
                } catch (RuntimeException ex) {
                    LOG.warn("Capture request failed: {}", ex.toString());
                }
            });
            compact(capture);
            buttons.add(capture);
        }
        if (onStop != null) {
            // A click on a non-focusable window never steals focus from the browser or the Forms applet.
            stopButton = new JButton("■");
            stopButton.setFocusable(false);
            stopButton.setToolTipText(playback ? "Stop (end the test run)" : "Stop (end recording and save)");
            stopButton.addActionListener(e -> {
                stopButton.setEnabled(false);
                stopButton.setText("…");
                try {
                    onStop.run();
                } catch (RuntimeException ex) {
                    LOG.warn("Stop request failed: {}", ex.toString());
                    stopButton.setEnabled(true);
                    stopButton.setText("■");
                }
                place();
            });
            compact(stopButton);
            buttons.add(stopButton);
        }
        panel.add(buttons, BorderLayout.EAST);
        window.add(panel);
        place();
        window.setVisible(true);
    }

    /** Narrow flat button: the platform look keeps a wide minimum, which squeezes the step number out of the badge. */
    private static void compact(JButton button) {
        button.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        button.setOpaque(true);
        button.setBackground(Color.WHITE);
        button.setForeground(Color.BLACK);
        button.setBorder(javax.swing.BorderFactory.createEmptyBorder());
        button.setPreferredSize(new java.awt.Dimension(22, 20));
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

    /** Adds a small button to the badge. Like the others it never takes focus. No effect without a display. */
    public void addButton(String symbol, String tip, Runnable onClick) {
        if (window == null) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            if (window == null) {
                return;
            }
            JButton button = new JButton(symbol);
            button.setFocusable(false);
            button.setToolTipText(tip);
            compact(button);
            button.addActionListener(e -> {
                try {
                    onClick.run();
                } catch (RuntimeException ex) {
                    LOG.warn("'{}' failed: {}", tip, ex.toString());
                }
            });
            buttonBar.add(button, 0);
            place();
        });
    }

    /** Shows an amber message (paused, stuck) instead of the usual text; null goes back to normal. */
    public void notice(String message) {
        if (window == null || java.util.Objects.equals(message, notice)) {
            return;
        }
        notice = message;
        SwingUtilities.invokeLater(() -> {
            if (window == null) {
                return;
            }
            Color color = message != null ? new Color(0xB2, 0x6A, 0x00)
                    : playback ? new Color(0x15, 0x65, 0xC0) : new Color(0xC6, 0x28, 0x28);
            label.setBackground(color);
            panel.setBackground(color);
            buttonBar.setBackground(color);
            label.setText(text(count));
            label.setToolTipText(message);
            place();
        });
    }

    private String text(int events) {
        if (notice != null) {
            String brief = shortNotice(notice);
            return brief.length() > 60 ? brief.substring(0, 60) + "..." : brief;
        }
        if (playback) {
            return "▶ " + shortStep(status);
        }
        return "● REC " + events;
    }

    /** "STUCK at Step 7/10: And ..." becomes "STUCK Step 7/10", so the number survives a narrow badge. */
    static String shortNotice(String message) {
        for (String[] form : new String[][] {{"STUCK at ", "STUCK "}, {"PAUSED before ", "PAUSED "}}) {
            if (message.startsWith(form[0])) {
                return form[1] + shortStep(message.substring(form[0].length()));
            }
        }
        return message;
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
        count = events;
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
