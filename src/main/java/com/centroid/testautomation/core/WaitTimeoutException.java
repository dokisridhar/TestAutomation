package com.centroid.testautomation.core;

/** A bounded wait ({@link Waits#until}) ran out of time. */
public class WaitTimeoutException extends RuntimeException {

    public WaitTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
