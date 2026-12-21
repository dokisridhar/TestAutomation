package com.centroid.testautomation.core.forms;

/** Raised when a bounded SikuliX search for a visual anchor times out. */
public class FormsElementNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public FormsElementNotFoundException(String message, Throwable cause) {
        super(message, cause);
    }

    public FormsElementNotFoundException(String message) {
        super(message);
    }
}
