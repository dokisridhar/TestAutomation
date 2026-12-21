package com.centroid.testautomation.core.record;

import java.util.Map;

/** Draft files produced from a recording, keyed by path relative to the project root. */
public record GeneratedFiles(String slug, Map<String, String> files) {

    public GeneratedFiles {
        files = Map.copyOf(files);
    }
}
