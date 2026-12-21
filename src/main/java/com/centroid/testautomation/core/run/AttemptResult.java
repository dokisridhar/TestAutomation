package com.centroid.testautomation.core.run;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Outcome of one attempt.
 *
 * @param attempt  1-based attempt number
 * @param exitCode exit code of the run process (informational; failures are read from {@code failures})
 * @param failures failed scenarios with their classification
 * @param learned  what the framework learned during this attempt (journal entries)
 * @param json     copy of this attempt's Cucumber JSON, or null when none was produced
 */
public record AttemptResult(int attempt, int exitCode, List<FailureRecord> failures, Set<String> learned, Path json) {

    public AttemptResult {
        failures = List.copyOf(failures);
        learned = Set.copyOf(learned);
    }

    public boolean passed() {
        return exitCode == 0 && failures.isEmpty();
    }
}
