package carddemo.cbact01c;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Cbact01cTest {
    private static final Set<String> OUTPUTS = Set.of(
            "OUTFILE.jsonl", "ARRYFILE.jsonl", "VBRCFILE.jsonl", "stdout.jsonl");
    private static final Path REPO = Path.of(System.getProperty("carddemo.root")).normalize();
    private static final JsonFactory JSON = new JsonFactory();

    @TempDir
    Path work;

    @Test
    void matchesEveryFrozenOutput() throws Exception {
        Path prepared = work.resolve("prepared");
        var harness = new ProcessBuilder(REPO.resolve("scripts/local/run_cbact01c.sh").toString(),
                "--prepare-only", prepared.toString());
        harness.environment().put("COBC", "/does-not-exist");
        assertEquals(0, runProcess(harness, "prepare"), "harness exit status");
        assertEquals(Set.of("inputs", "inputs/ACCTFILE"), inventory(prepared));

        Path outputs = work.resolve("outputs");
        var job = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx96m", "-cp", System.getProperty("surefire.test.class.path"),
                Cbact01c.class.getName(), prepared.resolve("inputs").toString(), outputs.toString());
        assertEquals(0, runProcess(job, "java"), "Java exit status");

        Path golden = REPO.resolve("golden/CBACT01C");
        assertEquals(OUTPUTS, inventory(golden), "frozen output inventory");
        assertEquals(inventory(golden), inventory(outputs), "Java output inventory");
        assertFrozenRecords(golden, outputs, "OUTFILE.jsonl", 50, 107);
        assertFrozenRecords(golden, outputs, "ARRYFILE.jsonl", 50, 110);
        assertFrozenRecords(golden, outputs, "VBRCFILE.jsonl", 100, 12, 39);
        List<String> stdout = assertFrozenRecords(golden, outputs, "stdout.jsonl", 752);
        byte[] expectedStdout = (String.join("\n", stdout) + '\n').getBytes(ISO_8859_1);
        assertBytes(expectedStdout, Files.readAllBytes(work.resolve("java.stdout")), "process stdout");
    }

    @Test
    void traversesUnsortedKeysAndPreservesDebitStateAndSignBytes() throws Exception {
        String id1 = "00000000002";
        String id2 = "00000000010";
        String id3 = "00000000011";
        String balance1 = "00987654321Q";
        String balance2 = "00000000009}";
        String balance3 = "00000000000}";
        String debit1 = "00000000000A";
        String debit2 = "00000000000}";
        String debit3 = "00000000000R";
        String record1 = account(id1, balance1, debit1);
        String record2 = account(id2, balance2, debit2);
        String record3 = account(id3, balance3, debit3);
        var display = execute(record3 + record1 + record2);

        String credit = "12345678901I";
        String cash = "22222222222J";
        String cycleCredit = "00000000000H";
        String dates = "OPEN      EXPIRE    ABCDEFGH  ";
        String group = "GR\u00ff       ";
        assertEquals(List.of(
                id1 + "?" + balance1 + credit + cash + dates + cycleCredit + "\0".repeat(7) + group,
                id2 + "?" + balance2 + credit + cash + dates + cycleCredit + packed("0000000252500c") + group,
                id3 + "?" + balance3 + credit + cash + dates + cycleCredit + packed("0000000252500c") + group
        ), rows("OUTFILE"));

        String initPair = "000000000000" + packed("0000000000000c");
        List<String> expectedArray = new ArrayList<>();
        for (String record : List.of(record1, record2, record3)) {
            String balance = record.substring(12, 24);
            expectedArray.add(record.substring(0, 11)
                    + balance + packed("0000000100500c") + balance + packed("0000000152500c")
                    + "00000010250}" + packed("0000000250000d") + initPair + initPair + "    ");
        }
        assertEquals(expectedArray, rows("ARRYFILE"));

        String vb1 = id1 + "?";
        String vb2 = id1 + balance1 + credit + "ABCD";
        assertEquals(List.of(vb1, vb2, id2 + "?", id2 + balance2 + credit + "ABCD",
                id3 + "?", id3 + balance3 + credit + "ABCD"), rows("VBRCFILE"));

        List<String> lines = rows("stdout");
        assertEquals(List.of(
                "ACCT-ID                 :" + id1,
                "ACCT-ACTIVE-STATUS      :?",
                "ACCT-CURR-BAL           :009876543218-",
                "ACCT-CREDIT-LIMIT       :123456789019+",
                "ACCT-CASH-CREDIT-LIMIT  :222222222221-",
                "ACCT-OPEN-DATE          :OPEN      ",
                "ACCT-EXPIRAION-DATE     :EXPIRE    ",
                "ACCT-REISSUE-DATE       :ABCD?EF!GH",
                "ACCT-CURR-CYC-CREDIT    :000000000008+",
                "ACCT-CURR-CYC-DEBIT     :000000000001+",
                "ACCT-GROUP-ID           :" + group,
                "-------------------------------------------------",
                "VBRC-REC1:" + vb1,
                "VBRC-REC2:" + vb2,
                record1.substring(0, 24) + credit + record1.substring(36, 78)
                        + cycleCredit + record1.substring(90)
        ), lines.subList(1, 16));
        assertEquals("ACCT-CURR-CYC-DEBIT     :000000000000-", lines.get(25));
        assertEquals(47, lines.size());
        assertEquals(String.join("\n", lines) + '\n', display);
    }

    @Test
    void copiesDateBytesWithoutValidationOrClearingTheOutputTail() {
        char[] out = "....................".toCharArray();
        Cbact01c.copyType2Date("2099?99!77", out);
        assertEquals("20999977............", new String(out));
        Cbact01c.copyType2Date("WXYZ?AB!CD", out);
        assertEquals("WXYZABCD............", new String(out));
    }

    @Test
    void opensAllOutputsEvenAtImmediateEof() throws Exception {
        List<String> markers = List.of("START OF EXECUTION OF PROGRAM CBACT01C",
                "END OF EXECUTION OF PROGRAM CBACT01C");
        assertEquals(String.join("\n", markers) + '\n', execute(""));
        assertEquals(OUTPUTS, inventory(work.resolve("outputs")));
        assertEquals(List.of(), rows("OUTFILE"));
        assertEquals(List.of(), rows("ARRYFILE"));
        assertEquals(List.of(), rows("VBRCFILE"));
        assertEquals(markers, rows("stdout"));
    }

    @Test
    void rejectsDuplicateKeysRatherThanSilentlyDroppingAnAccount() {
        String a = account("00000000001", "00000000000{", "00000000000{");
        assertTrue(assertThrows(IOException.class, () -> execute(a + a)).getMessage().contains("duplicate"));
    }

    @Test
    void rejectsIncompleteFixedWidthInput() {
        assertTrue(assertThrows(IOException.class, () -> execute("123")).getMessage().contains("incomplete"));
    }

    private static String account(String id, String balance, String debit) {
        return id + "?" + balance + "123456789019" + "22222222222J"
                + "OPEN      EXPIRE    ABCD?EF!GH" + "000000000008" + debit
                + " 1234567  " + "GR\u00ff       " + "\"\\\0\u00ff" + " ".repeat(174);
    }

    private static String packed(String hex) {
        return new String(HexFormat.of().parseHex(hex), ISO_8859_1);
    }

    private String execute(String input) throws IOException {
        Path inputs = Files.createDirectory(work.resolve("inputs"));
        Files.writeString(inputs.resolve("ACCTFILE"), input, ISO_8859_1);
        var stdout = new ByteArrayOutputStream();
        Cbact01c.run(inputs, work.resolve("outputs"), stdout);
        return stdout.toString(ISO_8859_1);
    }

    private List<String> rows(String dd) throws IOException {
        return readJsonl(work.resolve("outputs").resolve(dd + ".jsonl"));
    }

    private static List<String> assertFrozenRecords(Path golden, Path actual, String name, int count, int... widths)
            throws IOException {
        List<String> expected = readJsonl(golden.resolve(name));
        List<String> records = readJsonl(actual.resolve(name));
        assertEquals(count, expected.size(), name + " frozen record count");
        assertEquals(count, records.size(), name + " Java record count");
        for (int i = 0; i < count; i++) {
            if (widths.length > 0) {
                assertEquals(widths[i % widths.length], records.get(i).length(), name + " width at record " + (i + 1));
            }
            assertBytes(expected.get(i).getBytes(ISO_8859_1), records.get(i).getBytes(ISO_8859_1),
                    name + " record " + (i + 1));
        }
        return expected;
    }

    private static void assertBytes(byte[] expected, byte[] actual, String what) {
        assertEquals(-1, Arrays.mismatch(expected, actual), what + " first mismatching byte offset");
    }

    private static List<String> readJsonl(Path path) throws IOException {
        String text = Files.readString(path, US_ASCII);
        if (text.isEmpty()) {
            return List.of();
        }
        assertTrue(text.endsWith("\n"), path.getFileName() + " is missing its final LF");
        List<String> rows = new ArrayList<>();
        for (String line : text.substring(0, text.length() - 1).split("\n", -1)) {
            try (var parser = JSON.createParser(line)) {
                assertEquals(JsonToken.VALUE_STRING, parser.nextToken(), "Expected one JSON string");
                String record = parser.getText();
                assertTrue(record.chars().allMatch(c -> c <= 0xFF), "Non-byte character in payload");
                assertNull(parser.nextToken(), "Unexpected additional JSON token");
                rows.add(record);
            }
        }
        return rows;
    }

    private int runProcess(ProcessBuilder command, String logName) throws IOException, InterruptedException {
        var process = command.redirectOutput(work.resolve(logName + ".stdout").toFile())
                .redirectError(work.resolve(logName + ".stderr").toFile())
                .start();
        try {
            assertTrue(process.waitFor(30, SECONDS), logName + " timed out");
            return process.exitValue();
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static Set<String> inventory(Path root) throws IOException {
        try (var entries = Files.walk(root)) {
            return entries.filter(path -> !path.equals(root)).map(root::relativize).map(Path::toString)
                    .collect(Collectors.toSet());
        }
    }
}
