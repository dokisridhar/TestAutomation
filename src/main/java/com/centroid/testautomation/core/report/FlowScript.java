package com.centroid.testautomation.core.report;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** The flow chart drawing code (flow/flow.js), inlined into both the GUI page and the HTML report so it exists once. */
public final class FlowScript {

    private static final String RESOURCE = "flow/flow.js";
    private static volatile String cached;

    private FlowScript() {
    }

    public static String source() {
        String s = cached;
        if (s == null) {
            try (InputStream in = FlowScript.class.getClassLoader().getResourceAsStream(RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException("Missing resource " + RESOURCE);
                }
                s = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read " + RESOURCE, e);
            }
            cached = s;
        }
        return s;
    }
}
