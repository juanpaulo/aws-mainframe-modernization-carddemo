package com.carddemo.batch.cbtrn02c;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

final class PostingJob {
    private static final int TRAN_WIDTH = 350;
    private static final int TRAN_ID_WIDTH = 16;
    private static final int TRAN_TYPE_CATEGORY = 16;
    private static final int TYPE_CATEGORY_WIDTH = 6;
    private static final int TRAN_AMOUNT = 132;
    private static final int TRAN_CARD = 262;
    private static final int CARD_WIDTH = 16;
    private static final int TRAN_ORIGINAL_TS = 278;
    private static final int TRAN_PROCESSED_TS = 304;
    private static final int TRAN_FILLER = 330;
    private static final int REJECT_WIDTH = 430;

    private static final int XREF_WIDTH = 50;
    private static final int XREF_ACCOUNT = 25;

    private static final int ACCOUNT_WIDTH = 300;
    private static final int ACCOUNT_ID_WIDTH = 11;
    private static final int ACCOUNT_BALANCE = 12;
    private static final int ACCOUNT_LIMIT = 24;
    private static final int ACCOUNT_EXPIRY = 58;
    private static final int DATE_WIDTH = 10;
    private static final int ACCOUNT_CYCLE_CREDIT = 78;
    private static final int ACCOUNT_CYCLE_DEBIT = 90;
    private static final int ACCOUNT_AMOUNT_WIDTH = 12;

    private static final int CATEGORY_WIDTH = 50;
    private static final int CATEGORY_KEY_WIDTH = ACCOUNT_ID_WIDTH + TYPE_CATEGORY_WIDTH;
    private static final int NARROW_AMOUNT_WIDTH = 11;
    private static final int CATEGORY_FILLER = CATEGORY_KEY_WIDTH + NARROW_AMOUNT_WIDTH;

    private final Path daily;
    private final byte[] timestamp;
    private final Map<String, byte[]> links;
    private final NavigableMap<String, byte[]> accounts;
    private final NavigableMap<String, byte[]> categories;
    private final NavigableMap<String, byte[]> posted = new TreeMap<>();
    private final List<byte[]> rejected = new ArrayList<>();
    private final byte[] categoryFiller = new byte[CATEGORY_WIDTH - CATEGORY_FILLER];

    PostingJob(Path inputs, String processedTimestamp) throws IOException {
        daily = inputs.resolve("DALYTRAN");
        timestamp = FixedRecords.bytes(processedTimestamp);
        if (timestamp.length != TRAN_FILLER - TRAN_PROCESSED_TS) {
            throw new IllegalArgumentException("Processed timestamp does not fit PIC X(26)");
        }
        links = FixedRecords.loadIndex(inputs.resolve("XREFFILE"), XREF_WIDTH, CARD_WIDTH);
        accounts = FixedRecords.loadIndex(inputs.resolve("ACCTFILE"), ACCOUNT_WIDTH, ACCOUNT_ID_WIDTH);
        categories = FixedRecords.loadIndex(inputs.resolve("TCATBALF"), CATEGORY_WIDTH, CATEGORY_KEY_WIDTH);
        Arrays.fill(categoryFiller, (byte) ' ');
    }

    Counts postDailyTransactions() throws IOException {
        long examined = 0;
        try (var input = FixedRecords.open(daily)) {
            byte[] row;
            while ((row = FixedRecords.readNext(input, daily, TRAN_WIDTH)) != null) {
                examined++;
                validateAndPost(row);
            }
        }
        return new Counts(examined, rejected.size());
    }

    private void validateAndPost(byte[] row) throws IOException {
        byte[] link = links.get(FixedRecords.field(row, TRAN_CARD, CARD_WIDTH));
        if (link == null) {
            writeReject(row, "0100INVALID CARD NUMBER FOUND");
            return;
        }
        String accountId = FixedRecords.field(link, XREF_ACCOUNT, ACCOUNT_ID_WIDTH);
        byte[] account = accounts.get(accountId);
        if (account == null) {
            writeReject(row, "0101ACCOUNT RECORD NOT FOUND");
            return;
        }
        BigDecimal amount = ZonedDecimal.read(row, TRAN_AMOUNT, NARROW_AMOUNT_WIDTH);
        BigDecimal credit = ZonedDecimal.read(account, ACCOUNT_CYCLE_CREDIT, ACCOUNT_AMOUNT_WIDTH);
        BigDecimal debit = ZonedDecimal.read(account, ACCOUNT_CYCLE_DEBIT, ACCOUNT_AMOUNT_WIDTH);
        BigDecimal testBalance = ZonedDecimal.fit(credit.subtract(debit).add(amount), NARROW_AMOUNT_WIDTH);
        BigDecimal limit = ZonedDecimal.read(account, ACCOUNT_LIMIT, ACCOUNT_AMOUNT_WIDTH);
        String expiry = FixedRecords.field(account, ACCOUNT_EXPIRY, DATE_WIDTH);
        String originalDate = FixedRecords.field(row, TRAN_ORIGINAL_TS, DATE_WIDTH);
        // Expiry runs after the limit check and overwrites its reason when both fail.
        if (expiry.compareTo(originalDate) < 0) {
            writeReject(row, "0103TRANSACTION RECEIVED AFTER ACCT EXPIRATION");
        } else if (limit.compareTo(testBalance) < 0) {
            writeReject(row, "0102OVERLIMIT TRANSACTION");
        } else {
            postTransaction(row, amount, accountId, account);
        }
    }

    private void postTransaction(byte[] row, BigDecimal amount, String accountId, byte[] account)
            throws IOException {
        // The two copybooks match through original timestamp, but the output's filler is never moved.
        byte[] output = Arrays.copyOf(row, TRAN_WIDTH);
        ZonedDecimal.normalizeSign(output, TRAN_AMOUNT, NARROW_AMOUNT_WIDTH);
        System.arraycopy(timestamp, 0, output, TRAN_PROCESSED_TS, timestamp.length);
        Arrays.fill(output, TRAN_FILLER, TRAN_WIDTH, (byte) ' ');

        updateCategory(accountId + FixedRecords.field(row, TRAN_TYPE_CATEGORY, TYPE_CATEGORY_WIDTH), amount);
        updateAccount(account, amount);
        writePosted(output);
    }

    private void updateCategory(String key, BigDecimal amount) {
        byte[] category = categories.get(key);
        if (category == null) {
            // COBOL INITIALIZE skips FILLER, so a failed read leaves the previous category filler intact.
            category = new byte[CATEGORY_WIDTH];
            System.arraycopy(FixedRecords.bytes(key), 0, category, 0, CATEGORY_KEY_WIDTH);
            System.arraycopy(categoryFiller, 0, category, CATEGORY_FILLER, categoryFiller.length);
            ZonedDecimal.write(category, CATEGORY_KEY_WIDTH, NARROW_AMOUNT_WIDTH, amount);
            categories.put(key, category);
        } else {
            System.arraycopy(category, CATEGORY_FILLER, categoryFiller, 0, categoryFiller.length);
            ZonedDecimal.add(category, CATEGORY_KEY_WIDTH, NARROW_AMOUNT_WIDTH, amount);
        }
    }

    private static void updateAccount(byte[] account, BigDecimal amount) {
        ZonedDecimal.add(account, ACCOUNT_BALANCE, ACCOUNT_AMOUNT_WIDTH, amount);
        ZonedDecimal.add(account, amount.signum() < 0 ? ACCOUNT_CYCLE_DEBIT : ACCOUNT_CYCLE_CREDIT,
                ACCOUNT_AMOUNT_WIDTH, amount);
    }

    private void writePosted(byte[] row) throws IOException {
        String key = FixedRecords.field(row, 0, TRAN_ID_WIDTH);
        if (posted.putIfAbsent(key, row) != null) {
            throw new IOException("TRANFILE duplicate transaction ID (file status 22)");
        }
    }

    private void writeReject(byte[] row, String reason) {
        byte[] output = Arrays.copyOf(row, REJECT_WIDTH);
        Arrays.fill(output, TRAN_WIDTH, REJECT_WIDTH, (byte) ' ');
        byte[] trailer = FixedRecords.bytes(reason);
        System.arraycopy(trailer, 0, output, TRAN_WIDTH, trailer.length);
        rejected.add(output);
    }

    void export(Path output) throws IOException {
        Files.createDirectories(output);
        try (var files = Files.list(output)) {
            if (files.findAny().isPresent()) {
                throw new IOException("Output directory must be new or empty");
            }
        }
        FixedRecords.export(output.resolve("TRANFILE.jsonl"), posted.values());
        FixedRecords.export(output.resolve("DALYREJS.jsonl"), rejected);
        FixedRecords.export(output.resolve("ACCTFILE.jsonl"), accounts.values());
        FixedRecords.export(output.resolve("TCATBALF.jsonl"), categories.values());
    }

    record Counts(long examined, long rejected) {
    }
}
