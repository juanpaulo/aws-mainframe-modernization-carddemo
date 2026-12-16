package com.carddemo.batch.cbact04c;

import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class Cbact04c {
    private static final String JCL_PARM_DATE = "2022071800";
    private static final Instant REFERENCE_CLOCK = Instant.parse("2022-07-18T00:00:00Z");
    private static final List<String> CASES = List.of("sample", "after-posting");

    private static final FixedRecords.IndexLayout CATEGORY_BALANCES =
            new FixedRecords.IndexLayout("TCATBALF", 50, 17); // CVTRA01Y
    private static final FixedRecords.IndexLayout CARD_XREF =
            new FixedRecords.IndexLayout("XREFFILE", 50, 16); // CVACT03Y
    private static final FixedRecords.IndexLayout DISCLOSURES =
            new FixedRecords.IndexLayout("DISCGRP", 50, 16); // CVTRA02Y
    private static final FixedRecords.IndexLayout ACCOUNTS =
            new FixedRecords.IndexLayout("ACCTFILE", 300, 11); // CVACT01Y
    private static final int ACCOUNT_ID_WIDTH = 11;
    private static final int XREF_ACCOUNT_OFFSET = 25;
    private static final int XREF_CARD_WIDTH = 16;
    private static final int ACCOUNT_GROUP_OFFSET = 112;
    private static final int ACCOUNT_GROUP_WIDTH = 10;
    private static final int ACCOUNT_BALANCE_OFFSET = 12;
    private static final int ACCOUNT_CYCLES_OFFSET = 78;
    private static final int ACCOUNT_AMOUNT_WIDTH = 12;
    private static final int INTEREST_AMOUNT_WIDTH = 11;
    private static final int DISCLOSURE_RATE_WIDTH = 6;
    private static final int TRANSACTION_WIDTH = 350; // CVTRA05Y
    private static final String DEFAULT_DISCLOSURE = "DEFAULT   ";
    private static final BigDecimal MONTHLY_PERCENT_DIVISOR = BigDecimal.valueOf(1200);
    private static final DateTimeFormatter DB2_TIMESTAMP =
            DateTimeFormatter.ofPattern("uuuu-MM-dd-HH.mm.ss.SS", Locale.ROOT)
                    .withZone(ZoneOffset.UTC);

    private Cbact04c() {}

    public static void main(String[] args) throws IOException {
        if (args.length != 2 && args.length != 4) {
            throw new IllegalArgumentException(
                    "Usage: cbact04c <inputs> <new-output-dir> [<parm-date> <utc-instant>]");
        }
        Path inputs = Path.of(args[0]);
        Path outputs = Path.of(args[1]);
        String parmDate = args.length == 4 ? args[2] : JCL_PARM_DATE;
        Instant runClock = args.length == 4 ? Instant.parse(args[3]) : REFERENCE_CLOCK;
        if (parmDate.length() != 10 || parmDate.chars().anyMatch(c -> c > 255)) {
            throw new IllegalArgumentException("PARM-DATE must be exactly ten Latin-1 bytes");
        }
        String timestamp = formatTimestamp(runClock);
        if (timestamp.length() != 26) {
            throw new IllegalArgumentException("Run clock does not fit a 26-byte DB2 timestamp");
        }
        Files.createDirectory(outputs);
        for (String name : CASES) {
            runCase(inputs.resolve(name), outputs.resolve(name), parmDate, timestamp);
        }
    }

    private static void runCase(Path inputs, Path outputs, String parmDate, String timestamp)
            throws IOException {
        var categories = CATEGORY_BALANCES.load(inputs);
        var cardsByAccount = loadCardAlternateIndex(inputs);
        var disclosures = DISCLOSURES.load(inputs);
        var accounts = ACCOUNTS.load(inputs);
        Files.createDirectory(outputs);

        String currentId = null;
        String currentAccount = null;
        String currentCard = null;
        BigDecimal total = BigDecimal.ZERO;
        int suffix = 0;
        try (var transactions = Files.newBufferedWriter(outputs.resolve("TRANSACT.jsonl"),
                StandardCharsets.US_ASCII)) {
            for (String category : categories.values()) {
                String accountId = category.substring(0, ACCOUNT_ID_WIDTH);
                if (!accountId.equals(currentId)) {
                    if (currentId != null) {
                        accounts.put(currentId, updateAccount(currentAccount, total));
                    }
                    currentId = accountId;
                    currentAccount = requireRecord(accounts, accountId, "ACCTFILE account");
                    currentCard = requireRecord(cardsByAccount, accountId, "XREFFILE alternate account");
                    total = BigDecimal.ZERO;
                }
                BigDecimal rate = getInterestRate(disclosures, currentAccount, category);
                if (rate.signum() != 0) {
                    BigDecimal interest = computeInterest(category, rate);
                    total = FixedRecords.storeAmount(total.add(interest), INTEREST_AMOUNT_WIDTH - 2);
                    suffix = (suffix + 1) % 1_000_000;
                    writeTransaction(transactions, parmDate, suffix, currentId, currentCard,
                            interest, timestamp);
                }
            }
            // COBOL's EOF branch cannot reach 1050, so only an account change rewrites the master.
        }
        try (var afterImage = Files.newBufferedWriter(outputs.resolve("ACCTFILE.jsonl"),
                StandardCharsets.US_ASCII)) {
            for (String account : accounts.values()) {
                FixedRecords.writeRecord(afterImage, account, ACCOUNTS.width());
            }
        }
    }

    private static Map<String, String> loadCardAlternateIndex(Path inputs) throws IOException {
        Map<String, String> cards = new HashMap<>();
        for (String row : CARD_XREF.load(inputs).values()) {
            String account = row.substring(XREF_ACCOUNT_OFFSET, XREF_ACCOUNT_OFFSET + ACCOUNT_ID_WIDTH);
            FixedRecords.insert(cards, account, row.substring(0, XREF_CARD_WIDTH), "XREFFILE alternate");
        }
        return cards;
    }

    private static String requireRecord(Map<String, String> index, String key, String name)
            throws IOException {
        String record = index.get(key);
        if (record == null) {
            throw new IOException("Missing " + name + " record");
        }
        return record;
    }

    private static String updateAccount(String account, BigDecimal interest) {
        BigDecimal balance = FixedRecords.readAmount(account, ACCOUNT_BALANCE_OFFSET, ACCOUNT_AMOUNT_WIDTH);
        String newBalance = FixedRecords.writeAmount(
                FixedRecords.storeAmount(balance.add(interest), ACCOUNT_AMOUNT_WIDTH - 2),
                ACCOUNT_AMOUNT_WIDTH);
        String zero = FixedRecords.writeAmount(BigDecimal.ZERO, ACCOUNT_AMOUNT_WIDTH);
        return new StringBuilder(account)
                .replace(ACCOUNT_BALANCE_OFFSET, ACCOUNT_BALANCE_OFFSET + ACCOUNT_AMOUNT_WIDTH, newBalance)
                .replace(ACCOUNT_CYCLES_OFFSET, ACCOUNT_CYCLES_OFFSET + 2 * ACCOUNT_AMOUNT_WIDTH, zero + zero)
                .toString();
    }

    private static BigDecimal getInterestRate(Map<String, String> disclosures, String account,
                                              String category) throws IOException {
        String group = account.substring(ACCOUNT_GROUP_OFFSET, ACCOUNT_GROUP_OFFSET + ACCOUNT_GROUP_WIDTH);
        String typeAndCategory = category.substring(ACCOUNT_ID_WIDTH, CATEGORY_BALANCES.keyWidth());
        String disclosure = disclosures.get(group + typeAndCategory);
        if (disclosure == null) {
            disclosure = requireRecord(disclosures, DEFAULT_DISCLOSURE + typeAndCategory, "DEFAULT disclosure");
        }
        return FixedRecords.readAmount(disclosure, DISCLOSURES.keyWidth(), DISCLOSURE_RATE_WIDTH);
    }

    private static BigDecimal computeInterest(String category, BigDecimal rate) {
        BigDecimal balance = FixedRecords.readAmount(category, CATEGORY_BALANCES.keyWidth(),
                INTEREST_AMOUNT_WIDTH);
        return FixedRecords.storeAmount(
                balance.multiply(rate).divide(MONTHLY_PERCENT_DIVISOR, 2, RoundingMode.DOWN),
                INTEREST_AMOUNT_WIDTH - 2);
    }

    private static void writeTransaction(BufferedWriter out, String parmDate, int suffix,
                                         String accountId, String card, BigDecimal interest,
                                         String timestamp) throws IOException {
        String record = parmDate + String.format(Locale.ROOT, "%06d", suffix)
                + "010005" + "System    "
                + "Int. for a/c " + accountId + " ".repeat(76)
                + FixedRecords.writeAmount(interest, INTEREST_AMOUNT_WIDTH)
                + "000000000" + " ".repeat(110)
                + card + timestamp + timestamp + " ".repeat(20);
        FixedRecords.writeRecord(out, record, TRANSACTION_WIDTH);
    }

    private static String formatTimestamp(Instant runClock) {
        return DB2_TIMESTAMP.format(runClock) + "0000";
    }
}
