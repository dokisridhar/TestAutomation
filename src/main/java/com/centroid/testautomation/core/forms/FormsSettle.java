package com.centroid.testautomation.core.forms;

import com.centroid.testautomation.core.config.ConfigManager;

import java.util.Optional;

/**
 * Waits for Forms to stop changing after a step (a form opening, a query running, a dialog appearing): polls the
 * agent snapshot until two reads in a row are identical, or {@code forms.settle.timeout.ms} passes. Never throws.
 */
public final class FormsSettle {

    private FormsSettle() {
    }

    /** True when the screen settled, false when it was still changing at the timeout or the agent is unavailable. */
    public static boolean waitIdle() {
        ConfigManager cfg = ConfigManager.getInstance();
        if (!cfg.getBoolean("forms.settle.enabled", true)) {
            return true;
        }
        FormsAgentClient agent = FormsAgentClient.getInstance();
        if (!agent.isEnabled()) {
            return true;
        }
        long end = System.currentTimeMillis() + cfg.getInt("forms.settle.timeout.ms", 4000);
        int poll = cfg.getInt("forms.settle.poll.ms", 200);
        Optional<FormsSnapshot> prev = agent.snapshot();
        if (prev.isEmpty()) {
            return false;
        }
        while (System.currentTimeMillis() < end) {
            try {
                Thread.sleep(poll);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            Optional<FormsSnapshot> now = agent.snapshot();
            if (now.isEmpty()) {
                return false;
            }
            if (now.get().elements().equals(prev.get().elements())) {
                return true;
            }
            prev = now;
        }
        return false;
    }
}
