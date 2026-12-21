package com.centroid.testautomation.core.report;

import com.centroid.testautomation.core.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the last run did with one scenario, one status per step, for the flow chart's "actual run" view. Reads the same
 * Cucumber JSON the report is made from, so the chart and the report always agree.
 */
public final class FlowResult {

    private FlowResult() {
    }

    /**
     * @param featureFile the feature file name as the GUI lists it (matched against the end of the report's uri)
     * @param line        the scenario's line in that file
     * @return found=false when the run has no such scenario; otherwise steps (passed, warning, failed or notrun, background first)
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> forScenario(Path json, String featureFile, int line) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("found", false);
        if (!Files.isRegularFile(json)) {
            return out;
        }
        Object parsed = new Json().toType(Files.readString(json, StandardCharsets.UTF_8), Object.class);
        ModernHtmlReportGenerator.liftEbsMarkers(parsed);
        if (!(parsed instanceof List<?> features)) {
            return out;
        }
        String wanted = "/" + featureFile.replace('\\', '/');
        for (Object featureObj : features) {
            if (!(featureObj instanceof Map<?, ?> feature) || !(feature.get("elements") instanceof List<?> elements)
                    || !("/" + String.valueOf(feature.get("uri")).replace(':', '/')).endsWith(wanted)) {
                continue;
            }
            Map<String, Object> background = null;
            for (Object elObj : elements) {
                Map<String, Object> el = (Map<String, Object>) elObj;
                if ("background".equals(el.get("type"))) {
                    background = el;
                    continue;
                }
                Map<String, Object> bg = background;
                background = null;
                if (!(el.get("line") instanceof Number n) || n.intValue() != line) {
                    continue;
                }
                List<String> steps = new ArrayList<>();
                for (Map<String, Object> source : bg == null ? List.of(el) : List.of(bg, el)) {
                    if (source.get("steps") instanceof List<?> list) {
                        list.forEach(s -> steps.add(status((Map<String, Object>) s)));
                    }
                }
                out.put("found", true); // a later attempt of the same scenario replaces an earlier one
                out.put("steps", steps);
                out.put("items", items(el));
                out.put("ranAt", Files.getLastModifiedTime(json).toMillis());
            }
        }
        return out;
    }

    /** The per-item results the run saved (item, result DONE / NO_DATA / ERROR, skippedSteps); empty when none. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(Map<String, Object> scenario) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (scenario.get("ebs_summary") instanceof Map<?, ?> summary && summary.get("items") instanceof List<?> list) {
            for (Object o : list) {
                Map<String, Object> m = (Map<String, Object>) o;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("item", String.valueOf(m.get("item")));
                item.put("result", String.valueOf(m.get("result")));
                item.put("skippedSteps", m.get("skippedSteps") instanceof Number n ? n.intValue() : 0);
                out.add(item);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static String status(Map<String, Object> step) {
        Object marker = step.get("ebs_step");
        if (marker instanceof Map<?, ?> m) {
            if (Boolean.TRUE.equals(((Map<String, Object>) m).get("skipped"))) {
                return "notrun";
            }
            Object flag = ((Map<String, Object>) m).get("flag");
            if ("warning".equals(flag)) {
                return "warning";
            }
            if ("error".equals(flag)) {
                return "failed";
            }
        }
        Object result = step.get("result");
        String s = result instanceof Map<?, ?> r && r.get("status") != null ? r.get("status").toString() : "";
        return "passed".equals(s) ? "passed" : "failed".equals(s) ? "failed" : "notrun";
    }
}
