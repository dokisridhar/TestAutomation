package com.centroid.testautomation.core.record;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import com.centroid.testautomation.TempFiles;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

public class RerecordTest {

    @TempDir Path tmp;

    private static RecordedEvent click(long ts, String label) {
        return new RecordedEvent(ts, RecordedEvent.OAF, "CLICK", "BUTTON", "Page", label, "", "id:" + label);
    }

    private static RecordedEvent type(long ts, String label, String value) {
        return new RecordedEvent(ts, RecordedEvent.OAF, "CHANGE", "SELECT", "Page", label, value, "id:" + label);
    }

    /** Five single-event steps: A B C D E. */
    private static List<RecordedEvent> five() {
        return List.of(click(1000, "A"), click(5000, "B"), click(9000, "C"), click(13000, "D"), click(17000, "E"));
    }

    private static List<String> labels(List<RecordedEvent> events) {
        return RecordingAnalyzer.analyze(events).stream().map(Action::label).toList();
    }

    @Test
    public void parsesSingleStepAndRange() {
        assertEquals(new Rerecord.Range(4, 4), Rerecord.parse("4"));
        assertEquals(new Rerecord.Range(2, 5), Rerecord.parse(" 2-5 "));
        assertEquals("2-5", Rerecord.parse("2-5").toString());
        assertEquals("3", Rerecord.parse("3-3").toString());
    }

    @Test
    public void rejectsBadRanges() {
        for (String bad : new String[] {"", "0", "5-2", "a-b", "1-2-3", "1;rm", "-1", "1 2", "123456"}) {
            assertThrows(IllegalArgumentException.class, () -> Rerecord.parse(bad), bad);
        }
    }

    @Test
    public void replacesMiddleStepsAndKeepsOrderEvenWhenNewEventsAreLater() {
        // the new take happens "now", long after the recording: far later than every old timestamp
        List<RecordedEvent> fresh = List.of(click(900_000, "X"), click(905_000, "Y"), click(906_000, "Z"));
        List<RecordedEvent> merged = Rerecord.apply(five(), new Rerecord.Range(2, 3), fresh);
        assertEquals(List.of("A", "X", "Y", "Z", "D", "E"), labels(merged));
    }

    @Test
    public void tailIsMovedOnWhenTheNewTakeIsLongerThanTheGap() {
        List<RecordedEvent> fresh = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            fresh.add(click(500_000 + i * 20_000L, "N" + i));
        }
        List<RecordedEvent> merged = Rerecord.apply(five(), new Rerecord.Range(3, 3), fresh);
        List<String> expected = new ArrayList<>(List.of("A", "B"));
        for (int i = 0; i < 10; i++) {
            expected.add("N" + i);
        }
        expected.addAll(List.of("D", "E"));
        assertEquals(expected, labels(merged));
    }

    @Test
    public void firstAndLastStepsCanBeReplaced() {
        assertEquals(List.of("X", "B", "C", "D", "E"),
                labels(Rerecord.apply(five(), new Rerecord.Range(1, 1), List.of(click(50_000, "X")))));
        assertEquals(List.of("A", "B", "C", "D", "X"),
                labels(Rerecord.apply(five(), new Rerecord.Range(5, 5), List.of(click(50_000, "X")))));
    }

    @Test
    public void emptyReplacementDeletesTheRange() {
        assertEquals(List.of("A", "E"), labels(Rerecord.apply(five(), new Rerecord.Range(2, 4), List.of())));
    }

    @Test
    public void rangePastTheEndIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Rerecord.apply(five(), new Rerecord.Range(4, 6), List.of()));
    }

    @Test
    public void stepSpansCoverAllEventsOfAMergedStep() {
        List<RecordedEvent> events = new ArrayList<>();
        events.add(click(1000, "A"));
        for (int i = 0; i < 4; i++) { // typing "abcd" in Forms is one step made of four events
            events.add(new RecordedEvent(2000 + i * 100, RecordedEvent.FORMS, "CHAR", "FIELD", "PO", "Item", "abcd".substring(i, i + 1), ""));
        }
        events.add(click(9000, "B"));
        List<RecordingAnalyzer.Step> steps = RecordingAnalyzer.steps(events);
        assertEquals(3, steps.size());
        assertEquals(1, steps.get(1).first());
        assertEquals(4, steps.get(1).last());
        assertEquals("abcd", steps.get(1).action().value());
        // replacing the typing step must remove all four characters
        List<RecordedEvent> merged = Rerecord.apply(events, new Rerecord.Range(2, 2), List.of(type(70_000, "Item", "zz")));
        assertEquals(List.of("A", "Item", "B"), labels(merged));
        assertEquals("zz", RecordingAnalyzer.analyze(merged).get(1).value());
    }

    @Test
    public void loginStepSpanIncludesTheUserNameAndSubmit() {
        List<RecordedEvent> events = List.of(
                new RecordedEvent(1000, RecordedEvent.OAF, "CHANGE", "TEXT", "Login", "User Name", "OPS", "id:u"),
                new RecordedEvent(2000, RecordedEvent.OAF, "CHANGE", "PASSWORD", "Login", "Password", "*", "id:p"),
                new RecordedEvent(3000, RecordedEvent.OAF, "CLICK", "BUTTON", "Login", "Login", "", "id:l"),
                click(9000, "Home"));
        List<RecordingAnalyzer.Step> steps = RecordingAnalyzer.steps(events);
        assertEquals(2, steps.size());
        assertEquals(0, steps.get(0).first());
        assertEquals(2, steps.get(0).last());
    }

    @Test
    public void shotsSurviveSaveAndLoadButNeverForSecrets() throws IOException {
        Path file = tmp.toFile().toPath().resolve("recording.tsv");
        List<RecordedEvent> events = List.of(click(1000, "A").withShot("1000-1.png"),
                new RecordedEvent(2000, RecordedEvent.OAF, "CHANGE", "PASSWORD", "Login", "Password", "hunter2", "id:p", "2000-2.png"));
        new Recording("t", events).save(file);
        List<RecordedEvent> back = Recording.load("t", file).events();
        assertEquals("1000-1.png", back.get(0).shot());
        assertEquals("", back.get(1).shot());
        assertTrue(!Files.readString(file).contains("hunter2"));
    }

    @Test
    public void oldFilesWithoutAShotColumnStillLoad() throws IOException {
        Path file = tmp.toFile().toPath().resolve("old.tsv");
        Files.writeString(file, "#ebs-recording v1\n1000\tOAF\tCLICK\tBUTTON\tPage\tA\t\tid:A\n");
        assertEquals("", Recording.load("old", file).events().get(0).shot());
    }

    @Test
    public void saveKeepsABackupOfThePreviousVersion() throws IOException {
        Path file = tmp.toFile().toPath().resolve("recording.tsv");
        new Recording("t", five()).save(file);
        String before = Files.readString(file);
        Rerecord.save("t", file, Rerecord.apply(five(), new Rerecord.Range(2, 2), List.of(click(60_000, "X"))));
        try (var files = Files.list(file.getParent())) {
            Path bak = files.filter(p -> p.getFileName().toString().startsWith("recording.tsv.bak-")).findFirst().orElseThrow();
            assertEquals(before, Files.readString(bak));
        }
        assertEquals(List.of("A", "X", "C", "D", "E"), labels(Recording.load("t", file).events()));
    }

    @Test
    public void restoreBringsBackAnOlderVersionAndKeepsTheCurrentOneAsBackup() throws IOException {
        Path folder = tmp.toFile().toPath();
        Path file = folder.resolve("recording.tsv");
        new Recording("t", five()).save(file);
        Rerecord.save("t", file, Rerecord.apply(five(), new Rerecord.Range(2, 2), List.of(click(60_000, "X"))));
        List<String> backups = Rerecord.listBackups(folder);
        assertEquals(1, backups.size());

        Rerecord.restore(folder, backups.get(0));

        assertEquals(List.of("A", "B", "C", "D", "E"), labels(Recording.load("t", file).events()));
        assertEquals(2, Rerecord.listBackups(folder).size()); // the "X" version can be restored again
    }

    @Test
    public void restoreRefusesNamesThatAreNotBackups() throws IOException {
        Path folder = tmp.toFile().toPath();
        new Recording("t", five()).save(folder.resolve("recording.tsv"));
        for (String bad : new String[] {"../recording.tsv", "recording.tsv", "recording.tsv.bak-1", "x/recording.tsv.bak-20200101-000000", ""}) {
            assertThrows(IllegalArgumentException.class, () -> Rerecord.restore(folder, bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> Rerecord.restore(folder, "recording.tsv.bak-20200101-000000"));
    }
}
