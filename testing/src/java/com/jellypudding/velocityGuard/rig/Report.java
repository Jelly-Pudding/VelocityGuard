package com.jellypudding.velocityGuard.rig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// What a run leaves behind. The summary is for reading and the other file holds one line a case.
final class Report {

    record Outcome(String name, double seconds, List<String> notes, List<String> failures) {

        boolean passed() {
            return failures.isEmpty();
        }
    }

    private static final String SUMMARY = "summary.txt";
    private static final String RESULTS = "results.jsonl";

    private Report() {
    }

    static void write(Path out, List<Outcome> outcomes, String broke) throws IOException {
        Files.createDirectories(out);
        List<String> summary = new ArrayList<>();
        List<String> results = new ArrayList<>();
        long failed = outcomes.stream().filter(outcome -> !outcome.passed()).count();

        summary.add("Rig run " + out.getFileName());
        for (Outcome outcome : outcomes) {
            summary.add((outcome.passed() ? "PASSED  " : "FAILED  ") + outcome.name());
            outcome.failures().forEach(line -> summary.add("        " + line));
            outcome.notes().forEach(line -> summary.add("        " + line));
            results.add(String.format(Locale.ROOT, "{\"case\":%s,\"passed\":%s,\"seconds\":%.1f,\"failures\":%s,\"notes\":%s}",
                quoted(outcome.name()), outcome.passed(), outcome.seconds(), listed(outcome.failures()),
                listed(outcome.notes())));
        }
        if (broke != null) {
            summary.add("BROKE   " + broke);
        }
        boolean passed = failed == 0 && broke == null && !outcomes.isEmpty();
        summary.add(String.format(Locale.ROOT, "RESULT %s  %d passed  %d failed", passed ? "PASSED" : "FAILED",
            outcomes.size() - failed, failed));
        summary.add("Results " + out.toAbsolutePath());

        Files.write(out.resolve(RESULTS), results, StandardCharsets.UTF_8);
        Files.write(out.resolve(SUMMARY), summary, StandardCharsets.UTF_8);
    }

    private static String listed(List<String> lines) {
        return "[" + String.join(",", lines.stream().map(Report::quoted).toList()) + "]";
    }

    private static String quoted(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }
}
