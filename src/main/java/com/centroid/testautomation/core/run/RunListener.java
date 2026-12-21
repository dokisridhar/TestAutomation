package com.centroid.testautomation.core.run;

/** Receives {@link RunEvent}s as a run progresses. Called from the run thread; must not block. */
@FunctionalInterface
public interface RunListener {

    void onEvent(RunEvent event);

    RunListener NONE = e -> { };
}
