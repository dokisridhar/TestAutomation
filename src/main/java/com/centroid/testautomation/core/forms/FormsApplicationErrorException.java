package com.centroid.testautomation.core.forms;

/** An Oracle Forms FRM-/APP- error dialog was shown. */
public class FormsApplicationErrorException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public FormsApplicationErrorException(String message) {
        super(message);
    }
}
