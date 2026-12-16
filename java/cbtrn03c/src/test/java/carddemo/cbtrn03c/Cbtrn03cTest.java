package carddemo.cbtrn03c;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Cbtrn03cTest {
    private static final JsonFactory JSON = new JsonFactory();
    private static final String REPORT = "TRANREPT.jsonl";
    private static final String START = "2031-04-03";
    private static final String END = "2031-05-12";
    private static final String CARD_A = "0000000000000406";
    private static final String CARD_B = "0000000000000713";
    private static final String ACCOUNT = "00000111222";
    private static final String TYPE = "Visa \"type\" \\é!suffix";
    private static final String CATEGORY = "Category \\\\ \"é\" and more text than fits";
    private static final String RULE = "-".repeat(133);

    @TempDir
    Path temp;

    @Test
    void completeSampleMatchesFrozenCobol() throws Exception {
        Path root = Path.of("../..").toRealPath();
        Path work = temp.resolve("sample");
        ProcessBuilder prepare = new ProcessBuilder(root.resolve("scripts/local/run_cbtrn03c.sh").toString(),
                "--prepare-only", work.toString()).directory(root.toFile()).inheritIO();
        prepare.environment().put("COBC", temp.resolve("not-a-cobol-compiler").toString());
        Process process = prepare.start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "harness preparation timed out");
            assertEquals(0, process.exitValue(), "harness preparation failed");
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
        assertEquals(List.of("inputs", "inputs/CARDXREF", "inputs/DATEPARM", "inputs/TRANCATG",
                "inputs/TRANFILE", "inputs/TRANTYPE"), inventory(work));

        Path outputs = work.resolve("outputs");
        Cbtrn03c.main(new String[]{work.resolve("inputs").toString(), outputs.toString()});

        Path frozen = root.resolve("golden/CBTRN03C");
        List<String> expectedInventory = inventory(frozen);
        assertEquals(List.of(REPORT), expectedInventory);
        assertEquals(expectedInventory, inventory(outputs), "complete output inventory");
        for (String file : expectedInventory) {
            List<byte[]> expected = readReport(frozen.resolve(file));
            List<byte[]> actual = readReport(outputs.resolve(file));
            assertEquals(451, expected.size(), "frozen record count");
            assertEquals(expected.size(), actual.size(), file + " record count");
            for (int i = 0; i < expected.size(); i++) {
                int mismatch = Arrays.mismatch(expected.get(i), actual.get(i));
                assertEquals(-1, mismatch, file + " first byte mismatch in record " + (i + 1)
                        + " (byte offset is zero-based)");
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"14, true", "15, false"})
    void accountBreaksCountTowardModuloPageBreakAndKeepDuplicates(int firstCardDetails, boolean pageBreak)
            throws IOException {
        var records = new ArrayList<String>();
        for (int i = firstCardDetails; i >= 1; i--) {
            // Repeat the first record exactly and leave the other IDs in descending order.
            records.add(transaction(i == firstCardDetails - 1 ? firstCardDetails : i,
                    CARD_A, "0000000010{", START));
        }
        records.add(transaction(42, CARD_B, "0000000020}", END));
        List<String> report = runSynthetic(dateCard(), records);

        assertEquals(pageBreak ? List.of(0, 22) : List.of(0), matching(report, "DALYREPT"));
        assertEquals(List.of(4 + firstCardDetails), matching(report, "Account Total"));
        assertEquals(List.of("+" + " ".repeat(9) + firstCardDetails + ".00"), amounts(report, "Account Total"));
        assertEquals(pageBreak ? List.of(20, 27) : List.of(22), matching(report, "Page Total"));
        assertEquals(pageBreak
                        ? List.of("+         14.00", "-          4.00")
                        : List.of("+         11.00"),
                amounts(report, "Page Total"));
        assertEquals(List.of(pageBreak ? "+         10.00" : "+         11.00"), amounts(report, "Grand Total"));
        assertEquals(RULE, report.get(5 + firstCardDetails));
        assertEquals(pad("", 133), report.get(1));
        assertEquals(START + " to " + END, report.getFirst().substring(91, 115));
        List<String> details = report.stream().filter(line -> line.startsWith("0000")).toList();
        assertEquals(records.stream().map(row -> row.substring(0, 16)).toList(),
                details.stream().map(line -> line.substring(0, 16)).toList());
        assertEquals(details.get(0), details.get(1));
        assertEquals(ACCOUNT, details.getLast().substring(17, 28));
        assertEquals("T1-Visa \"type\" \\é! 0042-Category \\\\ \"é\" and more text",
                details.getLast().substring(29, 82));
    }

    @Test
    void signedEditingShowsFractionsAndSuppressesZero() throws IOException {
        List<String> report = runSynthetic(dateCard(), List.of(
                transaction(1, CARD_A, "0000000000}", START),
                transaction(2, CARD_A, "0000000000E", START),
                transaction(3, CARD_A, "0000000000N", START),
                transaction(4, CARD_A, "00000000123", END),
                transaction(5, CARD_A, "0000000012L", END),
                transaction(6, CARD_A, "0000000000{", END)));
        assertEquals(List.of("               ", "            .05", "-           .05",
                        "           1.23", "-          1.23", "               "),
                amounts(report, "0000"));
        assertEquals(List.of("               "), amounts(report, "Page Total"));
        assertEquals(List.of("               "), amounts(report, "Grand Total"));
    }

    @Test
    void totalDropsHighDigitsAfterCobolAdd() throws IOException {
        List<String> report = runSynthetic(dateCard(), List.of(
                transaction(1, CARD_A, "9999999999I", START),
                transaction(2, CARD_A, "0000000000A", END),
                transaction(3, CARD_A, "0000000000A", END)));
        assertEquals(List.of(" 999,999,999.99", "            .01", "            .01"), amounts(report, "0000"));
        assertEquals(List.of("+           .02"), amounts(report, "Page Total"));
        assertEquals(List.of("+           .02"), amounts(report, "Grand Total"));
    }

    @Test
    void outOfWindowStopsCobolLoopWithoutFlushingTotals() throws IOException {
        List<String> report = runSynthetic(dateCard() + pad("2040-01-01 2040-01-02", 80), List.of(
                transaction(1, CARD_A, "0000000010{", END),
                transaction(2, CARD_B, "0000000020{", "2031-05-13"),
                transaction(3, CARD_B, "0000000030{", START)));
        assertEquals(5, report.size(), "four headings and one detail, with no totals");
        assertEquals(START + " to " + END, report.getFirst().substring(91, 115));
        assertEquals(List.of("           1.00"), amounts(report, "0000"));
    }

    @Test
    void emptyDateCardProducesEmptyReport() throws IOException {
        assertEquals(List.of(), runSynthetic("", List.of(transaction(1, CARD_A, "0000000010{", START))));
    }

    @Test
    void emptyTransactionFileProducesEmptyReport() throws IOException {
        assertEquals(List.of(), runSynthetic(dateCard(), List.of()));
    }

    @Test
    void missingCategoryFailsWithoutWritingADetail() throws IOException {
        String row = transaction(1, CARD_A, "0000000010{", START);
        IOException failure = assertThrows(IOException.class,
                () -> runSynthetic(dateCard(), List.of(row.substring(0, 18) + "9999" + row.substring(22))));
        assertEquals("TRANCATG: record not found (file status 23)", failure.getMessage());
        assertEquals(0, Files.size(temp.resolve("outputs").resolve(REPORT)));
    }

    @Test
    void partialFixedTransactionIsNotTreatedAsEof() {
        String detail = transaction(1, CARD_A, "0000000010{", START);
        EOFException failure = assertThrows(EOFException.class,
                () -> runSynthetic(dateCard(), List.of(detail, detail.substring(0, 349))));
        assertEquals("TRANFILE: partial 350-byte record", failure.getMessage());
    }

    private List<String> runSynthetic(String dates, List<String> records) throws IOException {
        Path inputs = Files.createDirectory(temp.resolve("inputs"));
        Files.writeString(inputs.resolve("DATEPARM"), dates, ISO_8859_1);
        Files.writeString(inputs.resolve("TRANFILE"), String.join("", records), ISO_8859_1);
        Files.writeString(inputs.resolve("CARDXREF"),
                pad(CARD_A + "000000001" + ACCOUNT, 50) + pad(CARD_B + "000000002" + ACCOUNT, 50), ISO_8859_1);
        Files.writeString(inputs.resolve("TRANTYPE"), pad("T1" + TYPE, 60), ISO_8859_1);
        Files.writeString(inputs.resolve("TRANCATG"), pad("T10042" + CATEGORY, 60), ISO_8859_1);
        Path outputs = temp.resolve("outputs");
        Cbtrn03c.main(new String[]{inputs.toString(), outputs.toString()});
        return readReport(outputs.resolve(REPORT)).stream().map(bytes -> new String(bytes, ISO_8859_1)).toList();
    }

    private static String transaction(int id, String card, String amount, String processedDate) {
        return pad(String.format(Locale.ROOT, "%016d", id) + "T10042" + pad("SOURCE", 10), 132)
                + amount + " ".repeat(119) + card + " ".repeat(26) + pad(processedDate, 46);
    }

    private static String dateCard() {
        return pad(START + " " + END, 80);
    }

    private static String pad(String value, int width) {
        return value + " ".repeat(width - value.length());
    }

    private static List<Integer> matching(List<String> report, String prefix) {
        return IntStream.range(0, report.size()).filter(i -> report.get(i).startsWith(prefix)).boxed().toList();
    }

    private static List<String> amounts(List<String> report, String prefix) {
        return matching(report, prefix).stream().map(i -> report.get(i).substring(97, 112)).toList();
    }

    private static List<String> inventory(Path directory) throws IOException {
        try (var entries = Files.walk(directory)) {
            return entries.filter(path -> !path.equals(directory))
                    .map(directory::relativize).map(Path::toString).sorted().toList();
        }
    }

    private static List<byte[]> readReport(Path path) throws IOException {
        List<byte[]> records = new ArrayList<>();
        for (String line : Files.readAllLines(path, US_ASCII)) {
            try (var parser = JSON.createParser(line)) {
                assertEquals(JsonToken.VALUE_STRING, parser.nextToken(), "one JSON string per record");
                String record = parser.getText();
                assertNull(parser.nextToken(), "unexpected JSON token after record");
                assertTrue(ISO_8859_1.newEncoder().canEncode(record), "record is not ISO-8859-1");
                byte[] bytes = record.getBytes(ISO_8859_1);
                assertEquals(133, bytes.length, "fixed record width");
                records.add(bytes);
            }
        }
        return records;
    }
}
