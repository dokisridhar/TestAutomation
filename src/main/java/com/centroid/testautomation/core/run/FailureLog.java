package com.centroid.testautomation.core.run;

import com.centroid.testautomation.core.learn.FailureClassifier.Kind;
import com.centroid.testautomation.core.report.SecretMasker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/** Tab-separated file of failed scenarios, written by the Cucumber plugin and read by the orchestrator. */
public final class FailureLog {

    private final Path file;

    public FailureLog(Path file) {
        this.file = file;
    }

    public synchronized void clear() throws IOException {
        Files.deleteIfExists(file);
    }

    public synchronized void append(FailureRecord r) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        String line = String.join("\t", clean(r.uri()), Integer.toString(r.line()), r.kind().name(), clean(r.scenario()),
                clean(SecretMasker.mask(r.reason()))) + System.lineSeparator();
        Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public synchronized List<FailureRecord> read() throws IOException {
        List<FailureRecord> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return out;
        }
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String[] c = line.split("\t", -1);
            if (c.length < 5) {
                continue;
            }
            try {
                out.add(new FailureRecord(c[0], Integer.parseInt(c[1]), c[3], Kind.valueOf(c[2]), c[4]));
            } catch (IllegalArgumentException e) {
                // skip a damaged line rather than lose the others
            }
        }
        return out;
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }
}
