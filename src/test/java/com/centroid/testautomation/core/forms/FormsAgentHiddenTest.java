package com.centroid.testautomation.core.forms;

import org.junit.jupiter.api.Test;

import javax.swing.JPanel;
import java.awt.Component;
import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Forms stacks tab panels on one another: what lies under one is not on screen. */
class FormsAgentHiddenTest {

    private static boolean hidden(Component c, String kind) throws Exception {
        // the agent is compiled apart, for the Java of the Forms client
        URL built = new File("target/classes/forms-agent-bytecode").toURI().toURL();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {built})) {
            Method m = loader.loadClass("com.centroid.testautomation.agent.FormsAgent")
                    .getDeclaredMethod("isHidden", Component.class, String.class);
            m.setAccessible(true);
            return (Boolean) m.invoke(null, c, kind);
        }
    }

    private static <T extends Component> T in(JPanel parent, T child, int x, int y, int width, int height) {
        child.setBounds(x, y, width, height);
        parent.add(child);
        return child;
    }

    @Test
    void aControlUnderAHigherTabPanelIsHidden() throws Exception {
        JPanel form = new JPanel(null);
        // the agent knows a stacked surface by the end of its class name
        JPanel front = in(form, new FormsTabPanel(), 50, 250, 500, 300);
        JPanel behind = in(form, new FormsTabPanel(), 50, 250, 500, 310);
        JPanel header = in(form, new FScrollBox(), 0, 0, 600, 600);
        Component shown = in(front, new JPanel(), 10, 40, 100, 20);
        Component covered = in(behind, new JPanel(), 10, 40, 100, 20);
        Component above = in(header, new JPanel(), 10, 10, 100, 20);

        // scrolled sideways, past the edge of its canvas and of the panel in front
        form.setSize(1000, 700);
        front.setSize(500, 300);
        Component scrolledBehind = in(behind, new JPanel(), 700, 40, 100, 20);
        Component scrolledShown = in(front, new JPanel(), 700, 40, 100, 20);
        assertTrue(hidden(scrolledBehind, "FIELD"), "its page is covered");
        assertFalse(hidden(scrolledShown, "FIELD"), "its page is the one on top");

        // a grid scrolls in a canvas of its own, and its scrollbar lies one pixel over that canvas's right edge
        in(front, new FScrollBox(), 199, 100, 20, 50);
        JPanel grid = in(front, new FScrollBox(), 0, 100, 200, 50);
        Component pastTheScrollbar = in(grid, new JPanel(), 700, 10, 100, 20);
        assertFalse(hidden(pastTheScrollbar, "FIELD"), "scrolled out of an uncovered canvas");

        assertFalse(hidden(shown, "FIELD"));
        assertTrue(hidden(covered, "FIELD"));
        assertTrue(hidden(covered, "BUTTON"));
        assertFalse(hidden(above, "FIELD"), "the canvas at the bottom shows where nothing lies over it");
    }
}

class FormsTabPanel extends JPanel {
    FormsTabPanel() {
        super(null);
    }
}

class FScrollBox extends JPanel {
    FScrollBox() {
        super(null);
    }
}
