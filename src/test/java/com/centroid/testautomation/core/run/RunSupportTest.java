package com.centroid.testautomation.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centroid.testautomation.core.learn.FailureClassifier.Kind;
import com.centroid.testautomation.core.report.SecretMasker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

public class RunSupportTest {

    @TempDir Path tmp;

    @Test
    public void commandHasTagsEnvHeadlessAndRerunFile() throws IOException {
        Path rerunFile = tmp.resolve("rerun-2.txt");
        Files.write(rerunFile, List.of("classpath:features/a.feature:3", "", "classpath:features/b.feature:9",
                "classpath:features/a.feature:3"));
        RunRequest r = new RunRequest("@Smoke and not @wip", "uat", true, List.of("-Dforms.agent.enabled=false"));
        List<String> cmd = MavenCommand.build(r, Optional.of(rerunFile), false);
        assertEquals("./mvnw", cmd.get(0));
        assertTrue(cmd.contains("-Dcucumber.filter.tags=@Smoke and not @wip"));
        assertTrue(cmd.contains("-Denv=uat"));
        assertTrue(cmd.contains("-Dbrowser.headless=true"));
        assertTrue(cmd.contains("-Dcucumber.features=classpath:features/a.feature:3,classpath:features/b.feature:9"),
                "rerun entries are a de-duplicated comma list (no @file syntax): " + cmd);
        assertTrue(cmd.contains("-Dforms.agent.enabled=false"));
        assertTrue(cmd.contains("-Dtest=RunCucumberTest"));
        assertEquals("mvnw.cmd", MavenCommand.build(RunRequest.tags("@x"), Optional.empty(), true).get(0));
    }


    @Test
    public void singleScenarioTargetIsUsedFirstAttemptAndRerunFileWinsAfterwards() throws IOException {
        Path rerunFile = tmp.resolve("rerun-2.txt");
        Files.write(rerunFile, List.of("file:///work/src/test/resources/features/a.feature:7"));
        RunRequest r = new RunRequest("not @none", "", false, List.of("-Dcucumber.features=src/test/resources/features/a.feature:7"));
        List<String> first = MavenCommand.build(r, Optional.empty(), false);
        assertTrue(first.contains("-Dcucumber.features=src/test/resources/features/a.feature:7"));
        List<String> rerun = MavenCommand.build(r, Optional.of(rerunFile), false);
        assertTrue(rerun.contains("-Dcucumber.features=file:///work/src/test/resources/features/a.feature:7"), rerun.toString());
        assertEquals(1, rerun.stream().filter(a -> a.startsWith("-Dcucumber.features=")).count());
    }

    @Test
    public void emptyRerunFileFailsInsteadOfRunningNothingOrEverything() throws IOException {
        Path empty = tmp.resolve("empty.txt");
        Files.write(empty, List.of("", "# nothing"));
        assertThrows(IllegalStateException.class, () -> MavenCommand.build(RunRequest.tags("@x"), Optional.of(empty), false));
        assertThrows(java.io.UncheckedIOException.class,
                () -> MavenCommand.build(RunRequest.tags("@x"), Optional.of(tmp.resolve("missing.txt")), false));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"classpath:features/a.feature", "a.feature:7; rm -rf /",
            "a.feature:7,b.feature:8", "$(id).feature:7", "a.feature:x"})
    public void unsafeRerunEntriesAreRejected(String entry) throws IOException {
        Path file = tmp.resolve("bad.txt");
        Files.write(file, List.of(entry));
        assertThrows(IllegalArgumentException.class, () -> MavenCommand.build(RunRequest.tags("@x"), Optional.of(file), false));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"classpath:features/a.feature:7",
            "file:///Users/me/My Project/src/test/resources/features/a.feature:7",
            "C:\\work\\src\\test\\resources\\features\\a.feature:7", "src/test/resources/features/a.feature:12"})
    public void rerunEntryFormsTheEngineUnderstandsAreAccepted(String entry) throws IOException {
        Path file = tmp.resolve("ok.txt");
        Files.write(file, List.of(entry));
        assertTrue(MavenCommand.build(RunRequest.tags("@x"), Optional.of(file), false)
                .contains("-Dcucumber.features=" + entry));
    }

    @Test
    public void blankTagsDefaultToSmoke() {
        assertEquals("@Smoke", RunRequest.tags("  ").tags());
    }

    @Test
    public void unsafeInputIsRejectedBeforeAnythingRuns() {
        assertThrows(IllegalArgumentException.class, () -> MavenCommand.build(RunRequest.tags("@x; rm -rf /"), Optional.empty(), false));
        assertThrows(IllegalArgumentException.class, () -> MavenCommand.build(new RunRequest("@x", "a b;c", false, null), Optional.empty(), false));
        assertThrows(IllegalArgumentException.class, () -> MavenCommand.build(new RunRequest("@x", "", false, List.of("-Dx=$(id)")), Optional.empty(), false));
        assertThrows(IllegalArgumentException.class, () -> MavenCommand.build(new RunRequest("@x", "", false, List.of("clean")), Optional.empty(), false));
    }

    @Test
    public void failureLogRoundTripsAndMasksSecrets() throws IOException {
        SecretMasker.register("Sup3rS3cret!");
        FailureLog log = new FailureLog(tmp.toFile().toPath().resolve("f.tsv"));
        log.append(new FailureRecord("classpath:features/a.feature", 7, "Scenario\twith tab", Kind.LOCATOR,
                "login failed for Sup3rS3cret!\nsecond line"));
        List<FailureRecord> read = log.read();
        assertEquals(1, read.size());
        assertEquals(7, read.get(0).line());
        assertEquals(Kind.LOCATOR, read.get(0).kind());
        assertTrue(read.get(0).learnable());
        assertFalse(read.get(0).reason().contains("Sup3rS3cret!"));
        assertEquals("classpath:features/a.feature:7", read.get(0).location());
        log.clear();
        assertTrue(log.read().isEmpty());
    }

    @Test
    public void failureLogSkipsDamagedLines() throws IOException {
        Path f = tmp.toFile().toPath().resolve("f.tsv");
        Files.writeString(f, "garbage\nuri\tnotanumber\tLOCATOR\tn\tr\nuri\t1\tBOGUS\tn\tr\nuri\t2\tLOCATOR\tn\tr\n");
        assertEquals(1, new FailureLog(f).read().size());
    }

    @Test
    public void mergerLabelsEveryAttemptAndSaysWhatWasLearned() throws IOException {
        Path a = TempFiles.newFile(tmp, "a.json").toPath();
        Path b = TempFiles.newFile(tmp, "b.json").toPath();
        Files.writeString(a, "[{\"name\":\"Feature\",\"elements\":[]}]", StandardCharsets.UTF_8);
        Files.writeString(b, "[{\"name\":\"Feature\",\"elements\":[]}]", StandardCharsets.UTF_8);
        String merged = AttemptMerger.merge(List.of(a, b), List.of("", "component-class|X=FIELD"));
        assertTrue(merged.contains("Feature [attempt 1]"));
        assertTrue(merged.contains("Feature [attempt 2] - rerun after learning: component-class|X=FIELD"));
    }

    @Test
    public void singleAttemptKeepsTheNormalReport() throws IOException {
        Path a = TempFiles.newFile(tmp, "a.json").toPath();
        Files.writeString(a, "[{\"name\":\"Feature\"}]", StandardCharsets.UTF_8);
        String merged = AttemptMerger.merge(List.of(a), List.of(""));
        assertTrue(merged.contains("\"Feature\""));
        assertFalse(merged.contains("[attempt"));
    }

    @Test
    public void mergerIgnoresMissingAndEmptyFiles() throws IOException {
        Path empty = TempFiles.newFile(tmp, "e.json").toPath();
        String merged = AttemptMerger.merge(java.util.Arrays.asList(null, empty, tmp.toFile().toPath().resolve("missing.json")),
                List.of("", "", ""));
        assertEquals("[]", merged.replaceAll("\\s", ""));
    }

    @Test
    public void assemblerWritesOneReportForAllAttempts() throws IOException {
        Path a = TempFiles.newFile(tmp, "a1.json").toPath();
        Path b = TempFiles.newFile(tmp, "a2.json").toPath();
        Files.writeString(a, "[{\"name\":\"F\",\"uri\":\"u\",\"elements\":[]}]");
        Files.writeString(b, "[{\"name\":\"F\",\"uri\":\"u\",\"elements\":[]}]");
        RunSummary summary = new RunSummary(List.of(
                new AttemptResult(1, 1, List.of(), java.util.Set.of("c|k=v"), a),
                new AttemptResult(2, 0, List.of(), java.util.Set.of(), b)), List.of(), false);
        Path html = tmp.toFile().toPath().resolve("out/index.html");
        ReportAssembler.assemble(summary, tmp.toFile().toPath().resolve("run"), html, "P");
        String content = Files.readString(html);
        assertTrue(content.contains("[attempt 1]"));
        assertTrue(content.contains("rerun after learning: c|k=v"));
    }
}
