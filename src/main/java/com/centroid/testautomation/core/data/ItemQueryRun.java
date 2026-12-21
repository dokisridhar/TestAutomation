package com.centroid.testautomation.core.data;

import com.centroid.testautomation.core.forms.ItemQueryOutcome;

import java.util.ArrayList;
import java.util.List;

/** Per-row results of a data-driven item lookup, with the summary shown in the report and the final failure message. */
public final class ItemQueryRun {

    /** @param actual what Forms showed; @param problem an exception message when the row could not be evaluated, else empty */
    public record Result(ItemQueryData.Row row, ItemQueryOutcome actual, String problem) {
        public boolean passed() {
            return problem.isEmpty() && actual == row.expected();
        }
    }

    private final List<Result> results = new ArrayList<>();

    public void add(ItemQueryData.Row row, ItemQueryOutcome actual) {
        results.add(new Result(row, actual, ""));
    }

    public void addProblem(ItemQueryData.Row row, String problem) {
        results.add(new Result(row, ItemQueryOutcome.UNKNOWN, problem.isEmpty() ? "unknown problem" : problem));
    }

    public List<Result> results() {
        return List.copyOf(results);
    }

    public List<Result> failures() {
        return results.stream().filter(r -> !r.passed()).toList();
    }

    /** Plain-text table: one line per item with PASS/FAIL, expected and actual. Contains no credentials. */
    public String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append(results.size() - failures().size()).append(" of ").append(results.size()).append(" items as expected\n");
        for (Result r : results) {
            sb.append(r.passed() ? "PASS  " : "FAIL  ")
                    .append(r.row().organization()).append(' ').append(r.row().item())
                    .append("  expected=").append(r.row().expected()).append("  actual=").append(r.actual());
            if (!r.problem().isEmpty()) {
                sb.append("  problem=").append(r.problem().replaceAll("\\s+", " "));
            }
            sb.append("  (data line ").append(r.row().line()).append(")\n");
        }
        return sb.toString();
    }
}
