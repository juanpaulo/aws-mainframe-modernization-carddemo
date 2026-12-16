package com.carddemo.batch.cbact04c;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Cbact04cTest {
    private static final Set<String> OUTPUTS = Set.of(
            "sample", "sample/ACCTFILE.jsonl", "sample/TRANSACT.jsonl",
            "after-posting", "after-posting/ACCTFILE.jsonl", "after-posting/TRANSACT.jsonl");
    private static final String ID1 = "00000000001";
    private static final String ID2 = "00000000002";
    private static final String ID3 = "00000000003";
    private static final String ID4 = "00000000004";
    private static final String CARD1 = "7000000000000009";
    private static final String CARD2 = "7000000000000008";
    private static final String CARD3 = "7000000000000007";
    private static final String GROUP = "PREFERRED ";
    private static final String DEFAULT = "DEFAULT   ";
    private static final String ZERO_ACCOUNT_AMOUNT = "00000000000{";
    private static final String PARM_DATE = "1999123123";
    private static final String RUN_CLOCK = "2024-02-29T13:14:15.6789Z";
    private static final String TIMESTAMP = "2024-02-29-13.14.15.670000";

    @TempDir
    Path work;

    @Test
    void bothPreparedCasesMatchTheEntireFrozenOutputTreeByteForByte() throws Exception {
        Path root = Path.of(System.getProperty("carddemo.root")).normalize();
        Path prepared = work.resolve("prepared");
        ProcessBuilder prepare = new ProcessBuilder(
                root.resolve("scripts/local/run_cbact04c.sh").toString(),
                "--prepare-only", prepared.toString()).inheritIO();
        prepare.environment().put("COBC", "/does-not-exist");
        assertEquals(0, prepare.start().waitFor(), "prepare-only exit");
        assertEquals(Set.of("inputs"), inventory(prepared).stream()
                .filter(name -> !name.contains("/")).collect(Collectors.toSet()));

        Path actual = work.resolve("outputs");
        Cbact04c.main(new String[]{prepared.resolve("inputs").toString(), actual.toString()});

        Path golden = root.resolve("golden/CBACT04C");
        assertEquals(OUTPUTS, inventory(golden), "frozen inventory");
        assertEquals(OUTPUTS, inventory(actual), "Java inventory");
        for (String name : OUTPUTS) {
            if (name.endsWith(".jsonl")) {
                assertEquals(-1L, Files.mismatch(golden.resolve(name), actual.resolve(name)),
                        name + ": first differing byte (-1 means identical)");
            }
        }
    }

    @Test
    void groupRatesFallbackAndSignedTruncationWithAccountChangeButNoEofRewrite() throws Exception {
        String a = account(ID1, "00000000055N", GROUP, false);
        String b = account(ID2, "00000000045I", GROUP, false);
        String c = account(ID3, "00000000008{", "MISSING   ", false);
        String untouched = account(ID4, "00000000002C", GROUP, false);
        Path inputs = prepareSynthetic(
                c + untouched + a + b,
                category(ID3, "010005", "0000000050I")
                        + category(ID1, "030002", "0000000101R")
                        + category(ID2, "010003", "0000000500{")
                        + category(ID1, "070001", "0000001001I"),
                xref(CARD3, ID3) + xref(CARD1, ID1) + xref(CARD2, ID2),
                disclosure(DEFAULT, "070001", "02400{")
                        + disclosure(GROUP, "070001", "01200{")
                        + disclosure(DEFAULT, "030002", "01200{")
                        + disclosure(GROUP, "010003", "00000{")
                        + disclosure(DEFAULT, "010003", "02400{")
                        + disclosure(DEFAULT, "010005", "01200}"));

        Path outputs = runSynthetic(inputs);
        List<String> transactions = List.of(
                json(transaction(1, ID1, CARD1, "0000000010J")),
                json(transaction(2, ID1, CARD1, "0000000100A")),
                json(transaction(3, ID3, CARD3, "0000000005}")));
        List<String> accounts = List.of(
                json(account(ID1, "00000000034E", GROUP, true)),
                json(account(ID2, "00000000045I", GROUP, true)), json(c), json(untouched));
        for (String name : List.of("sample", "after-posting")) {
            assertEquals(transactions, Files.readAllLines(outputs.resolve(name + "/TRANSACT.jsonl")));
            assertEquals(accounts, Files.readAllLines(outputs.resolve(name + "/ACCTFILE.jsonl")));
        }
    }

    @Test
    void receivingPicturesDropOverflowAndCanonicalizeTruncatedZero() throws Exception {
        String last = account(ID2, "00000000059R", GROUP, false);
        Path inputs = prepareSynthetic(
                account(ID1, "99999999999I", GROUP, false) + last,
                category(ID2, "010004", "0000000010{")
                        + category(ID1, "010003", "9000000000{")
                        + category(ID1, "010001", "0000000000J")
                        + category(ID1, "010002", "9999999999I"),
                xref(CARD1, ID1) + xref(CARD2, ID2),
                disclosure(GROUP, "010001", "01200{")
                        + disclosure(GROUP, "010002", "99999I")
                        + disclosure(GROUP, "010003", "12000{")
                        + disclosure(GROUP, "010004", "99999R"));

        Path output = runSynthetic(inputs).resolve("sample");
        assertEquals(List.of(
                        json(transaction(1, ID1, CARD1, "0000000000{")),
                        json(transaction(2, ID1, CARD1, "3333249999A")),
                        json(transaction(3, ID1, CARD1, "9000000000{")),
                        json(transaction(4, ID2, CARD2, "0000000083L"))),
                Files.readAllLines(output.resolve("TRANSACT.jsonl")));
        assertEquals(List.of(json(account(ID1, "02333249999{", GROUP, true)), json(last)),
                Files.readAllLines(output.resolve("ACCTFILE.jsonl")));
    }

    @Test
    void emptyCategoryIndexLeavesAccountsUnchangedAndWritesAnEmptyTransactionFile() throws Exception {
        String a = account(ID1, "00000000055N", GROUP, false);
        Path inputs = prepareSynthetic(a, "", "", "");
        Path output = runSynthetic(inputs).resolve("sample");
        assertEquals(0L, Files.size(output.resolve("TRANSACT.jsonl")));
        assertEquals(List.of(json(a)), Files.readAllLines(output.resolve("ACCTFILE.jsonl")));
    }

    @Test
    void missingDefaultDisclosureFailsRatherThanSilentlyUsingAZeroRate() throws Exception {
        Path inputs = prepareSynthetic(
                account(ID1, "00000000055N", GROUP, false),
                category(ID1, "010001", "0000000010{"),
                xref(CARD1, ID1), disclosure(DEFAULT, "010002", "01200{"));
        IOException failure = assertThrows(IOException.class, () -> runSynthetic(inputs));
        assertEquals("Missing DEFAULT disclosure record", failure.getMessage());
    }

    private Path prepareSynthetic(String accounts, String categories, String cards, String rates)
            throws IOException {
        Path inputs = work.resolve("inputs");
        for (String name : List.of("sample", "after-posting")) {
            Path dir = Files.createDirectories(inputs.resolve(name));
            Files.writeString(dir.resolve("ACCTFILE"), accounts, ISO_8859_1);
            Files.writeString(dir.resolve("TCATBALF"), categories, ISO_8859_1);
            Files.writeString(dir.resolve("XREFFILE"), cards, ISO_8859_1);
            Files.writeString(dir.resolve("DISCGRP"), rates, ISO_8859_1);
        }
        return inputs;
    }

    private Path runSynthetic(Path inputs) throws IOException {
        Path outputs = work.resolve("outputs");
        Cbact04c.main(new String[]{inputs.toString(), outputs.toString(), PARM_DATE, RUN_CLOCK});
        return outputs;
    }

    private static Set<String> inventory(Path root) throws IOException {
        try (var entries = Files.walk(root)) {
            return entries.filter(path -> !path.equals(root))
                    .map(root::relativize).map(Path::toString).collect(Collectors.toSet());
        }
    }

    private static String account(String id, String balance, String group, boolean cleared) {
        return pad(id + "Y" + balance + "00000012345{" + "00000000020{"
                + "2000-01-022030-01-012020-02-29"
                + (cleared ? ZERO_ACCOUNT_AMOUNT + ZERO_ACCOUNT_AMOUNT : "00000000123A00000000456K")
                + "0123456789" + group + "filler\177é", 300);
    }

    private static String category(String id, String typeAndCategory, String balance) {
        return pad(id + typeAndCategory + balance, 50);
    }

    private static String xref(String card, String id) {
        return pad(card + "123456789" + id, 50);
    }

    private static String disclosure(String group, String typeAndCategory, String rate) {
        return pad(group + typeAndCategory + rate, 50);
    }

    private static String transaction(int number, String id, String card, String amount) {
        return pad(PARM_DATE + "00000" + number + "01" + "0005" + pad("System", 10)
                + pad("Int. for a/c " + id, 100) + amount + pad("000000000", 119)
                + card + TIMESTAMP + TIMESTAMP, 350);
    }

    private static String pad(String value, int length) {
        return value + " ".repeat(length - value.length());
    }

    private static String json(String row) {
        return "\"" + row.replace("\177", "\\u007f").replace("é", "\\u00e9") + "\"";
    }
}
