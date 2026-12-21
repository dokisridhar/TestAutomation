package com.centroid.testautomation.core.forms;

/** Raised when a page object references a visual anchor that has not been captured yet. */
public class MissingVisualAnchorException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public MissingVisualAnchorException(String message) {
        super(message);
    }
}
