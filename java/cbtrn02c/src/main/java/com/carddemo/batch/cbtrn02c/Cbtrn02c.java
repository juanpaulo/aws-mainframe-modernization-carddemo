package com.carddemo.batch.cbtrn02c;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;

public final class Cbtrn02c {
    private static final Instant SAMPLE_CLOCK = Instant.parse("2022-07-06T12:34:56Z");
    private static final DateTimeFormatter DB2_TIMESTAMP = DateTimeFormatter
            .ofPattern("uuuu-MM-dd-HH.mm.ss.SS'0000'", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    private Cbtrn02c() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    private static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length < 2 || args.length > 3) {
            err.println("Usage: cbtrn02c <inputs-dir> <outputs-dir> [processed-at-utc]");
            return 2;
        }
        Instant processedAt;
        try {
            processedAt = args.length == 3 ? Instant.parse(args[2]) : SAMPLE_CLOCK;
        } catch (DateTimeParseException e) {
            err.println("processed-at-utc must be an ISO-8601 instant");
            return 2;
        }
        try {
            out.println("START OF EXECUTION OF PROGRAM CBTRN02C");
            var job = new PostingJob(Path.of(args[0]), formatTimestamp(processedAt));
            var counts = job.postDailyTransactions();
            job.export(Path.of(args[1]));
            out.printf(Locale.ROOT, "TRANSACTIONS PROCESSED :%09d%n", counts.examined());
            out.printf(Locale.ROOT, "TRANSACTIONS REJECTED  :%09d%n", counts.rejected());
            out.println("END OF EXECUTION OF PROGRAM CBTRN02C");
            return counts.rejected() == 0 ? 0 : 4;
        } catch (IOException | IllegalArgumentException e) {
            err.println("CBTRN02C: " + e.getMessage());
            return 99;
        }
    }

    private static String formatTimestamp(Instant processedAt) {
        return DB2_TIMESTAMP.format(processedAt);
    }
}
