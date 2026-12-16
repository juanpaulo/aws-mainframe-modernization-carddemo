package com.carddemo.batch.cbtrn02c;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Cbtrn02cTest {
    private static final JsonFactory JSON = new JsonFactory();
    private static final String FROZEN = "2022-07-06-12.34.56.000000";
    private static final String ACCOUNT_ZERO = "00000000000{";
    private static final String CATEGORY_ZERO = "0000000000{";
    private static final Map<String, Shape> SAMPLE = Map.of(
            "TRANFILE.jsonl", new Shape(262, 350),
            "DALYREJS.jsonl", new Shape(38, 430),
            "ACCTFILE.jsonl", new Shape(50, 300),
            "TCATBALF.jsonl", new Shape(100, 50));

    @TempDir
    Path tmp;

    @Test
    void preparedSampleMatchesAllFrozenOutputsInByteOrder() throws Exception {
        Path repo = Path.of(System.getProperty("basedir", ".")).toAbsolutePath().resolve("../..").normalize();
        Path work = tmp.resolve("prepared");
        var prepare = new ProcessBuilder(repo.resolve("scripts/local/run_cbtrn02c.sh").toString(),
                "--prepare-only", work.toString()).directory(repo.toFile());
        prepare.environment().put("COBC", "/does-not-exist");
        assertEquals(0, execute(prepare, "prepare").status(), "prepare-only must not require COBOL");
        assertEquals(Set.of(Path.of("inputs")), inventory(work, false), "prepare-only top-level inventory");
        assertEquals(Set.of(Path.of("DALYTRAN"), Path.of("XREFFILE"), Path.of("ACCTFILE"), Path.of("TCATBALF")),
                inventory(work.resolve("inputs"), true));

        Path outputs = work.resolve("outputs");
        Run java = runJob(work.resolve("inputs"), outputs);
        assertEquals(4, java.status());
        assertTrue(java.stderr().isEmpty());
        assertCounters(java, 300, 38);

        Path golden = repo.resolve("golden/CBTRN02C");
        assertEquals(SAMPLE.keySet().stream().map(Path::of).collect(Collectors.toSet()), inventory(golden, true));
        assertEquals(inventory(golden, true), inventory(outputs, true), "complete output inventory");
        for (var file : SAMPLE.entrySet()) {
            List<byte[]> expected = decodeJsonl(golden.resolve(file.getKey()));
            List<byte[]> actual = decodeJsonl(outputs.resolve(file.getKey()));
            assertEquals(file.getValue().count(), expected.size(), file.getKey() + " reference count");
            assertTrue(expected.stream().allMatch(row -> row.length == file.getValue().width()),
                    file.getKey() + " reference width");
            assertRows(file.getKey(), expected, actual);
        }
    }

    @Test
    void validationsAndSignedMutationsFollowDailyOrderAndCopybookMoves() throws Exception {
        byte[] firstAccount = account(1, ACCOUNT_ZERO, "00000001000{", "00000000900{", "00000000100{");
        byte[] secondAccount = account(2, "00000000000}", "00000000010{", ACCOUNT_ZERO, ACCOUNT_ZERO);
        byte[] filler = latin1("seed \u00e9".repeat(3) + "    ");
        byte[] existing = category(1, "A10001", "0000000020{", filler);
        byte[] unknownCard = transaction(8, 999, "A10001", "0000000200{", "2022-07-07");
        byte[] atLimit = transaction(90, 1, "A10001", "0000000200{", "2022-07-06");
        byte[] missingAccount = transaction(7, 3, "A10001", "0000000200{", "2022-07-07");
        byte[] overLimit = transaction(22, 1, "A10001", "0000000000A", "2022-07-06");
        byte[] bothFailures = transaction(13, 1, "A10001", "0000000000A", "2022-07-07");
        byte[] negative = transaction(10, 2, "A10001", "0000000250}", "2022-07-06");
        byte[] afterDebit = transaction(2, 2, "A10001", CATEGORY_ZERO, "2022-07-06");
        byte[] negativeZero = transaction(60, 4, "A10003", "0000000000}", "2022-07-06");
        byte[] plainPositive = transaction(50, 4, "B20003", "00000000005", "2022-07-06");
        byte[] cancelling = transaction(40, 4, "B20003", "0000000000N", "2022-07-06");
        Path inputs = seed(List.of(unknownCard, atLimit, missingAccount, overLimit, bothFailures,
                        negative, afterDebit, unknownCard, negativeZero, plainPositive, cancelling),
                List.of(link(4, 2), link(3, 77), link(2, 1), link(1, 1)),
                List.of(secondAccount, firstAccount), List.of(existing));

        Path outputs = tmp.resolve("outputs");
        Run run = runJob(inputs, outputs, "2022-07-06T23:59:58.987654Z");
        assertEquals(4, run.status());
        assertTrue(run.stderr().isEmpty());
        assertCounters(run, 11, 6);
        String stamp = "2022-07-06-23.59.58.980000";
        assertOutputs(outputs, Map.of(
                "TRANFILE.jsonl", List.of(posted(negative, stamp), posted(cancelling, stamp),
                        change(posted(plainPositive, stamp), at(132, "0000000000E")),
                        posted(negativeZero, stamp), posted(atLimit, stamp)),
                "DALYREJS.jsonl", List.of(
                        reject(unknownCard, "0100INVALID CARD NUMBER FOUND"),
                        reject(missingAccount, "0101ACCOUNT RECORD NOT FOUND"),
                        reject(overLimit, "0102OVERLIMIT TRANSACTION"),
                        reject(bothFailures, "0103TRANSACTION RECEIVED AFTER ACCT EXPIRATION"),
                        reject(afterDebit, "0102OVERLIMIT TRANSACTION"),
                        reject(unknownCard, "0100INVALID CARD NUMBER FOUND")),
                "ACCTFILE.jsonl", List.of(
                        change(firstAccount, at(12, "00000000050}"),
                                at(78, "00000001100{"), at(90, "00000000150}")),
                        change(secondAccount, at(12, ACCOUNT_ZERO),
                                at(78, "00000000000E"), at(90, "00000000000N"))),
                "TCATBALF.jsonl", List.of(
                        category(1, "A10001", "0000000030}", filler),
                        category(2, "A10003", CATEGORY_ZERO, filler),
                        category(2, "B20003", CATEGORY_ZERO, filler))));
    }

    @Test
    void temporaryAndStoredPicWidthsDropHighDigitsButKeepTheSign() throws Exception {
        byte[] positiveAccount = account(1, "99999999999I", ACCOUNT_ZERO, "09999999999I", ACCOUNT_ZERO);
        byte[] negativeAccount = account(2, "99999999999R", ACCOUNT_ZERO, ACCOUNT_ZERO, ACCOUNT_ZERO);
        byte[] positive = transaction(1, 1, "A10001", "0000000000A", "2022-07-06");
        byte[] negative = transaction(2, 2, "A10001", "0000000000J", "2022-07-06");
        byte[] blanks = latin1(" ".repeat(22));
        Path inputs = seed(List.of(positive, negative), List.of(link(1, 1), link(2, 2)),
                List.of(positiveAccount, negativeAccount),
                List.of(category(1, "A10001", "9999999999I", blanks),
                        category(2, "A10001", "9999999999R", blanks)));
        Path outputs = tmp.resolve("outputs");
        Run run = runJob(inputs, outputs);
        assertEquals(0, run.status());
        assertCounters(run, 2, 0);
        assertOutputs(outputs, Map.of(
                "TRANFILE.jsonl", List.of(posted(positive, FROZEN), posted(negative, FROZEN)),
                "DALYREJS.jsonl", List.of(),
                "ACCTFILE.jsonl", List.of(change(positiveAccount, at(12, ACCOUNT_ZERO), at(78, "10000000000{")),
                        change(negativeAccount, at(12, "00000000000}"), at(90, "00000000000J"))),
                "TCATBALF.jsonl", List.of(category(1, "A10001", CATEGORY_ZERO, blanks),
                        category(2, "A10001", "0000000000}", blanks))));
    }

    @Test
    void emptyDailyFileStillExportsEveryDdWithoutUpdatingMasters() throws Exception {
        byte[] account = account(2, ACCOUNT_ZERO, ACCOUNT_ZERO, ACCOUNT_ZERO, ACCOUNT_ZERO);
        byte[] category = category(2, "C90007", "0000000000}", latin1(" ".repeat(22)));
        Path inputs = seed(List.of(), List.of(link(4, 2)), List.of(account), List.of(category));
        Path outputs = tmp.resolve("outputs");
        Run run = runJob(inputs, outputs);
        assertEquals(0, run.status());
        assertCounters(run, 0, 0);
        assertOutputs(outputs, Map.of("TRANFILE.jsonl", List.of(), "DALYREJS.jsonl", List.of(),
                "ACCTFILE.jsonl", List.of(account), "TCATBALF.jsonl", List.of(category)));
    }

    @Test
    void duplicateAcceptedIdAbendsRatherThanReplacingAnIndexedRecord() throws Exception {
        byte[] transaction = transaction(1, 1, "A10001", CATEGORY_ZERO, "2022-07-06");
        Path inputs = seed(List.of(transaction, transaction), List.of(link(1, 1)),
                List.of(account(1, ACCOUNT_ZERO, ACCOUNT_ZERO, ACCOUNT_ZERO, ACCOUNT_ZERO)), List.of());
        Path outputs = tmp.resolve("outputs");
        Run run = runJob(inputs, outputs);
        assertEquals(99, run.status());
        assertTrue(run.stderr().contains("TRANFILE duplicate transaction ID (file status 22)"));
        assertFalse(Files.exists(outputs), "the local exporter must not present an abend as a completed run");
    }

    @Test
    void partialFixedRecordAbendsInsteadOfPaddingOrDroppingIt() throws Exception {
        Path inputs = seed(List.of(new byte[349]), List.of(), List.of(), List.of());
        Path outputs = tmp.resolve("outputs");
        Run run = runJob(inputs, outputs);
        assertEquals(99, run.status());
        assertTrue(run.stderr().contains("DALYTRAN partial fixed record"));
        assertFalse(Files.exists(outputs));
    }

    private Path seed(List<byte[]> daily, List<byte[]> links, List<byte[]> accounts, List<byte[]> categories)
            throws IOException {
        Path inputs = Files.createDirectory(tmp.resolve("inputs"));
        for (var dd : Map.of("DALYTRAN", daily, "XREFFILE", links, "ACCTFILE", accounts,
                "TCATBALF", categories).entrySet()) {
            try (var out = new ByteArrayOutputStream()) {
                for (byte[] row : dd.getValue()) {
                    out.write(row);
                }
                Files.write(inputs.resolve(dd.getKey()), out.toByteArray());
            }
        }
        return inputs;
    }

    private Run runJob(Path inputs, Path outputs, String... clock) throws Exception {
        String classes = Path.of(Cbtrn02c.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classes, Cbtrn02c.class.getName(), inputs.toString(), outputs.toString()));
        command.addAll(List.of(clock));
        return execute(new ProcessBuilder(command), "posting");
    }

    private Run execute(ProcessBuilder command, String name) throws Exception {
        Path out = tmp.resolve(name + ".stdout");
        Path err = tmp.resolve(name + ".stderr");
        Process process = command.redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), name + " timed out");
            return new Run(process.exitValue(), Files.readString(out), Files.readString(err));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static void assertCounters(Run result, int examined, int rejected) {
        assertEquals(List.of(String.format(Locale.ROOT, "TRANSACTIONS PROCESSED :%09d", examined),
                        String.format(Locale.ROOT, "TRANSACTIONS REJECTED  :%09d", rejected)),
                result.stdout().lines().filter(line -> line.startsWith("TRANSACTIONS ")).toList());
    }

    private static Set<Path> inventory(Path root, boolean recursive) throws IOException {
        try (var paths = Files.walk(root, recursive ? Integer.MAX_VALUE : 1)) {
            return paths.skip(1).map(root::relativize).collect(Collectors.toSet());
        }
    }

    private static List<byte[]> decodeJsonl(Path path) throws IOException {
        String text = Files.readString(path);
        if (text.isEmpty()) {
            return List.of();
        }
        assertTrue(text.endsWith("\n"), path.getFileName() + " must end with LF");
        assertFalse(text.contains("\r"), path.getFileName() + " must use LF separators");
        var rows = new ArrayList<byte[]>();
        for (String line : text.substring(0, text.length() - 1).split("\n", -1)) {
            try (var parser = JSON.createParser(line)) {
                assertEquals(JsonToken.VALUE_STRING, parser.nextToken(), path.getFileName().toString());
                String record = parser.getText();
                assertTrue(record.chars().allMatch(c -> c <= 0xff), "export contains a non-Latin-1 character");
                assertNull(parser.nextToken(), "one record per JSON line");
                rows.add(latin1(record));
            }
        }
        return rows;
    }

    private static void assertOutputs(Path outputs, Map<String, List<byte[]>> expected) throws IOException {
        assertEquals(expected.keySet().stream().map(Path::of).collect(Collectors.toSet()), inventory(outputs, true));
        for (var entry : expected.entrySet()) {
            assertRows(entry.getKey(), entry.getValue(), decodeJsonl(outputs.resolve(entry.getKey())));
        }
    }

    private static void assertRows(String file, List<byte[]> expected, List<byte[]> actual) {
        assertEquals(expected.size(), actual.size(), file + " record count");
        for (int i = 0; i < expected.size(); i++) {
            byte[] expectedRow = expected.get(i);
            byte[] actualRow = actual.get(i);
            String row = file + " record " + (i + 1);
            assertEquals(expectedRow.length, actualRow.length, row + " width");
            int mismatch = Arrays.mismatch(expectedRow, actualRow);
            assertTrue(mismatch == -1, () -> row + " differs at byte " + (mismatch + 1));
        }
    }

    private static byte[] transaction(int id, int card, String typeAndCategory, String amount, String date) {
        return record(350, at(0, key(id, 16) + typeAndCategory), at(22, "a\"\\\n\t\u00e9"),
                at(132, amount), at(143, "000012345"), at(262, key(card, 16)),
                at(278, date + "-23.59.59.000000"), at(304, "untouched prior stamp"), at(330, "daily filler"));
    }

    private static byte[] account(int id, String balance, String limit, String credit, String debit) {
        return record(300, at(0, key(id, 11) + "Y"), at(12, balance), at(24, limit),
                at(58, "2022-07-06"), at(78, credit), at(90, debit), at(102, "untouched account suffix"));
    }

    private static byte[] link(int card, int account) {
        return record(50, at(0, key(card, 16)), at(16, "123456789"), at(25, key(account, 11)));
    }

    private static byte[] category(int account, String typeAndCategory, String balance, byte[] filler) {
        assertEquals(22, filler.length);
        return record(50, at(0, key(account, 11) + typeAndCategory + balance),
                new Field(28, filler));
    }

    private static byte[] posted(byte[] transaction, String stamp) {
        return change(transaction, at(304, stamp), at(330, " ".repeat(20)));
    }

    private static byte[] reject(byte[] transaction, String trailer) {
        return record(430, new Field(0, transaction), at(350, trailer));
    }

    private static String key(int number, int width) {
        return String.format(Locale.ROOT, "%0" + width + "d", number);
    }

    private static byte[] latin1(String value) {
        return value.getBytes(ISO_8859_1);
    }

    private static Field at(int offset, String text) {
        return new Field(offset, latin1(text));
    }

    private static byte[] record(int width, Field... fields) {
        byte[] row = new byte[width];
        Arrays.fill(row, (byte) ' ');
        return change(row, fields);
    }

    private static byte[] change(byte[] row, Field... fields) {
        byte[] result = row.clone();
        for (Field field : fields) {
            System.arraycopy(field.data(), 0, result, field.offset(), field.data().length);
        }
        return result;
    }

    private record Field(int offset, byte[] data) {}

    private record Run(int status, String stdout, String stderr) {}

    private record Shape(int count, int width) {}
}
