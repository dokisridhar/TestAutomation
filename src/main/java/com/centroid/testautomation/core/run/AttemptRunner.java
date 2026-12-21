package com.centroid.testautomation.core.run;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/** Runs the tests once. The real one starts Maven; tests use a fake. */
public interface AttemptRunner {

    /**
     * @param attempt   1-based attempt number
     * @param rerunFile when present, only the scenarios listed in it ({@code uri:line} per line) are run
     */
    AttemptResult run(int attempt, RunRequest request, Optional<Path> rerunFile, RunListener listener) throws IOException;
}
