package com.centroid.testautomation.core.run;

import com.centroid.testautomation.core.report.ModernHtmlReportGenerator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** Builds the final HTML report from every attempt of a run (same report as a terminal run, plus the reruns). */
public final class ReportAssembler {

    private ReportAssembler() {
    }

    public static void assemble(RunSummary summary, Path runDir, Path outputHtml, String projectName) throws IOException {
        List<Path> files = new ArrayList<>();
        List<String> learnedBefore = new ArrayList<>();
        for (int i = 0; i < summary.attempts().size(); i++) {
            AttemptResult a = summary.attempts().get(i);
            files.add(a.json());
            learnedBefore.add(i == 0 ? "" : String.join("; ", new TreeSet<>(summary.attempts().get(i - 1).learned())));
        }
        if (files.stream().allMatch(f -> f == null)) {
            return;
        }
        Files.createDirectories(runDir);
        Path merged = runDir.resolve("merged.json");
        Files.writeString(merged, AttemptMerger.merge(files, learnedBefore), StandardCharsets.UTF_8);
        ModernHtmlReportGenerator.generate(merged, outputHtml, projectName);
    }
}
