package com.centroid.testautomation.core.run;

/** Progress notification for the GUI (and anything else that listens). Messages never contain secrets. */
public record RunEvent(Type type, String message) {

    public enum Type { STARTED, ATTEMPT, LOG, LEARNED, RERUN, FINISHED }
}
