package com.centroid.testautomation.core.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Builds the Maven command line for one attempt. Pure, so the quoting and validation rules are testable. */
public final class MavenCommand {

    /** Only simple {@code -Dkey=value} arguments are accepted from a request: no shell, no other Maven options. */
    private static final Pattern SAFE_EXTRA = Pattern.compile("-D[A-Za-z0-9_.-]+=[A-Za-z0-9_.:/@ ,|!()-]*");
    private static final Pattern SAFE_TAGS = Pattern.compile("[A-Za-z0-9_@ ()!|,-]+");
    /** One rerun entry: {@code uri:line} such as {@code classpath:features/a.feature:7} or a file path with a line. */
    private static final Pattern SAFE_RERUN_ENTRY = Pattern.compile("[A-Za-z0-9_.:/\\\\ +%~-]+:[0-9]+");
    private static final Pattern SAFE_ENV = Pattern.compile("[A-Za-z0-9_.-]*");

    private MavenCommand() {
    }

    public static List<String> build(RunRequest request, Optional<Path> rerunFile, boolean windows) {
        if (!SAFE_TAGS.matcher(request.tags()).matches()) {
            throw new IllegalArgumentException("Tag expression contains unsupported characters: " + request.tags());
        }
        if (!SAFE_ENV.matcher(request.env()).matches()) {
            throw new IllegalArgumentException("Environment name contains unsupported characters: " + request.env());
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(windows ? "mvnw.cmd" : "./mvnw");
        cmd.add("-B");
        cmd.add("verify");
        // GUI runs execute scenarios only; the unit tests belong to the Definition of Done and CI.
        cmd.add("-Dtest=RunCucumberTest");
        cmd.add("-Dsurefire.failIfNoSpecifiedTests=false");
        // The GUI archives the final merged report itself; per-attempt reports must not be archived.
        cmd.add("-Dreport.history.dir=off");
        cmd.add("-Dcucumber.filter.tags=" + request.tags());
        if (!request.env().isEmpty()) {
            cmd.add("-Denv=" + request.env());
        }
        cmd.add("-Dbrowser.headless=" + request.headless());
        // The JUnit Platform engine has no "@rerun-file" syntax (it would silently run nothing), so the entries
        // of the file are passed as a comma-separated list of uri:line targets instead.
        rerunFile.ifPresent(f -> {
            cmd.add("-Dcucumber.features=" + rerunTargets(f));
            // a rerun of a later scenario needs what the earlier ones captured (requisition number, PO number ...)
            cmd.add("-Dcapture.reuse=true");
        });
        for (String extra : request.extra()) {
            if (rerunFile.isPresent() && extra.startsWith("-Dcucumber.features=")) {
                continue; // the rerun list of failed scenarios takes precedence
            }
            if (!SAFE_EXTRA.matcher(extra).matches()) {
                throw new IllegalArgumentException("Unsupported extra argument: " + extra);
            }
            cmd.add(extra);
        }
        return cmd;
    }

    /** Reads a rerun file and joins its entries for {@code cucumber.features}. Fails instead of running everything or nothing. */
    static String rerunTargets(Path rerunFile) {
        List<String> lines;
        try {
            lines = Files.readAllLines(rerunFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the rerun file " + rerunFile, e);
        }
        List<String> entries = lines.stream().map(String::trim).filter(l -> !l.isEmpty() && !l.startsWith("#")).distinct().toList();
        if (entries.isEmpty()) {
            throw new IllegalStateException("The rerun file " + rerunFile + " lists no scenarios; nothing to rerun");
        }
        for (String entry : entries) {
            if (!SAFE_RERUN_ENTRY.matcher(entry).matches()) {
                throw new IllegalArgumentException("Unsupported rerun entry '" + entry + "' in " + rerunFile);
            }
        }
        return String.join(",", entries);
    }
}
