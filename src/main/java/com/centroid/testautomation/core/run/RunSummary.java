package com.centroid.testautomation.core.run;

import java.util.List;

/** Result of a whole run including automatic reruns. */
public record RunSummary(List<AttemptResult> attempts, List<FailureRecord> finalFailures, boolean cancelled) {

    public RunSummary {
        attempts = List.copyOf(attempts);
        finalFailures = List.copyOf(finalFailures);
    }

    public boolean passed() {
        return !cancelled && finalFailures.isEmpty() && !attempts.isEmpty() && attempts.get(attempts.size() - 1).exitCode() == 0;
    }
}
