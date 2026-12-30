import java.awt.*;
import java.awt.event.*;
import java.util.List;
import javax.swing.*;

/**
 * The recorder bar: a small always-on-top window showing the last steps recorded, with a Stop button. It never takes
 * the focus, so Forms keeps the cursor, and it can be dragged out of the way. Without a display there is none.
 */
final class RecorderBar {
    private static final int SHOWN = 5;
    private JWindow window;
    private final JLabel title = new JLabel("● REC");
    private final JLabel[] rows = new JLabel[SHOWN];
    private Point grab;

    static RecorderBar show(Runnable onStop) {
        RecorderBar bar = new RecorderBar();
        if (GraphicsEnvironment.isHeadless()) return bar;
        SwingUtilities.invokeLater(() -> bar.create(onStop));
        return bar;
    }

    private void create(Runnable onStop) {
        window = new JWindow();
        window.setAlwaysOnTop(true);
        window.setFocusableWindowState(false);
        JPanel panel = new JPanel(new BorderLayout(0, 4));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        panel.setBackground(new Color(0x26, 0x26, 0x26));
        JPanel top = new JPanel(new BorderLayout(8, 0));
        top.setOpaque(false);
        title.setForeground(new Color(0xFF, 0x6B, 0x6B));
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        JButton stop = new JButton("Stop");
        stop.setFocusable(false);
        stop.addActionListener(e -> {
            stop.setEnabled(false);
            stop.setText("Stopping…");
            onStop.run();
        });
        top.add(title, BorderLayout.CENTER);
        top.add(stop, BorderLayout.EAST);
        JPanel list = new JPanel(new GridLayout(SHOWN, 1));
        list.setOpaque(false);
        for (int i = 0; i < SHOWN; i++) {
            rows[i] = new JLabel(i == 0 ? "Do the task. Steps appear here." : " ");
            rows[i].setForeground(Color.WHITE);
            rows[i].setFont(rows[i].getFont().deriveFont(11f));
            list.add(rows[i]);
        }
        panel.add(top, BorderLayout.NORTH);
        panel.add(list, BorderLayout.CENTER);
        MouseAdapter drag = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { grab = e.getPoint(); }
            @Override public void mouseDragged(MouseEvent e) {
                window.setLocation(e.getXOnScreen() - grab.x, e.getYOnScreen() - grab.y);
            }
        };
        panel.addMouseListener(drag);
        panel.addMouseMotionListener(drag);
        window.add(panel);
        window.setSize(320, 140);
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        window.setLocation(screen.x + screen.width - window.getWidth() - 12, screen.y + 8);
        window.setVisible(true);
    }

    void steps(List<String> steps) {
        SwingUtilities.invokeLater(() -> {
            if (window == null || steps.isEmpty()) return;
            title.setText("● REC  " + steps.size() + (steps.size() == 1 ? " step" : " steps"));
            int from = Math.max(0, steps.size() - SHOWN);
            for (int i = 0; i < SHOWN; i++)
                rows[i].setText(from + i < steps.size() ? (from + i + 1) + ". " + steps.get(from + i) : " ");
        });
    }

    void close() {
        SwingUtilities.invokeLater(() -> {
            if (window != null) window.dispose();
            window = null;
        });
    }
}
