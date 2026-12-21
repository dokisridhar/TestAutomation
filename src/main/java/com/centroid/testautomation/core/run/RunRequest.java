package com.centroid.testautomation.core.run;

import java.util.List;

/**
 * What to run. Credentials are never part of a request; they come from the environment or config.local.properties.
 *
 * @param tags     Cucumber tag expression, e.g. {@code @Smoke} or {@code @selftest}; blank means {@code @Smoke}
 * @param env      environment profile name ({@code -Denv}), may be blank
 * @param headless run the browser headless
 * @param extra    additional {@code -Dkey=value} arguments (validated by {@link MavenCommand})
 */
public record RunRequest(String tags, String env, boolean headless, List<String> extra) {

    public RunRequest {
        tags = tags == null || tags.isBlank() ? "@Smoke" : tags.trim();
        env = env == null ? "" : env.trim();
        extra = extra == null ? List.of() : List.copyOf(extra);
    }

    public static RunRequest tags(String tags) {
        return new RunRequest(tags, "", false, List.of());
    }
}
