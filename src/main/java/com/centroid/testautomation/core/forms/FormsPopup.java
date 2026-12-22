package com.centroid.testautomation.core.forms;

import java.util.Optional;

/**
 * Forms pop-ups (List of Values, Calendar, DFF / KFF windows) ignore Escape. When one is in front, "Escape" is replayed as a
 * click on its Cancel button through the agent.
 */
public final class FormsPopup {

    private FormsPopup() {
    }

    /** The first (front-most) Cancel button in the snapshot, if it is not part of a main form. */
    static Optional<FormsSnapshot.Element> frontCancel(FormsSnapshot snap) {
        return snap.elements().stream()
                .filter(e -> "BUTTON".equals(e.kind()) && e.enabled() && e.label() != null
                        && e.label().trim().toLowerCase(java.util.Locale.ROOT).startsWith("cancel"))
                .findFirst();
    }

    /** Clicks Cancel of the front pop-up. Returns false when there is none or the agent cannot click. */
    public static boolean cancelFront() {
        FormsAgentClient agent = FormsAgentClient.getInstance();
        if (!agent.actEnabled("click")) {
            return false;
        }
        Optional<FormsSnapshot> snap = agent.snapshot();
        if (snap.isEmpty()) {
            return false;
        }
        Optional<FormsSnapshot.Element> cancel = frontCancel(snap.get());
        if (cancel.isEmpty()) {
            return false;
        }
        FormsSnapshot.Element e = cancel.get();
        int index = (int) snap.get().elements().stream()
                .filter(o -> "BUTTON".equals(o.kind()) && o.window() != null && o.window().equals(e.window())
                        && e.label().equalsIgnoreCase(o.label()))
                .takeWhile(o -> o != e).count();
        return agent.click(e.window(), e.label(), index).ok();
    }
}
