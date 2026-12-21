package com.centroid.testautomation.core.web;

/**
 * A recorded link/button is not on the page at all (not merely slow). Typical cause: the user running the test does
 * not have the responsibility the recording was made with. It is not retried or "learned"; the run stops with a clear message.
 */
public class RecordedTargetNotFoundException extends RuntimeException {

    public RecordedTargetNotFoundException(String message) {
        super(message);
    }
}
