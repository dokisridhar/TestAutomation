package com.centroid.testautomation.core.run;

import com.centroid.testautomation.core.learn.FailureClassifier.Kind;

/** One failed scenario as seen by the test JVM. {@code uri:line} is what Cucumber needs to run it again. */
public record FailureRecord(String uri, int line, String scenario, Kind kind, String reason) {

    public boolean learnable() {
        return kind != Kind.NOT_LEARNABLE;
    }

    public String location() {
        return uri + ":" + line;
    }
}
