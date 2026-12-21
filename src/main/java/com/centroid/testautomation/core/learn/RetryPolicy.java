package com.centroid.testautomation.core.learn;

import java.util.HashSet;
import java.util.Set;

/** Bounds automatic reruns (rule 6/12): one retry per distinct learned change, three attempts per scenario. */
public final class RetryPolicy {

    public static final int MAX_ATTEMPTS = 3;

    private final Set<String> retriedChanges = new HashSet<>();
    private int attempts = 1;

    /**
     * @param learnable  whether the failure was learnable
     * @param changeId   identifies what was learned (null/blank when nothing new was learned)
     * @return true if the scenario should be rerun now
     */
    public boolean shouldRetry(boolean learnable, String changeId) {
        if (!learnable || changeId == null || changeId.isBlank() || attempts >= MAX_ATTEMPTS) {
            return false;
        }
        if (!retriedChanges.add(changeId)) {
            return false;
        }
        attempts++;
        return true;
    }

    public int attempts() {
        return attempts;
    }
}
