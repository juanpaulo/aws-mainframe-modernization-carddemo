package carddemo.cbtrn03c;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.json.JsonWriteFeature;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static carddemo.cbtrn03c.FixedRecords.field;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

public final class Cbtrn03c {
    private static final JsonFactory JSON = JsonFactory.builder()
            .enable(JsonWriteFeature.ESCAPE_NON_ASCII)
            .build();

    private Cbtrn03c() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("Usage: Cbtrn03c <inputs-dir> <outputs-dir>");
        }
        Path inputs = Path.of(args[0]);
        Path output = Files.createDirectories(Path.of(args[1])).resolve("TRANREPT.jsonl");
        run(inputs, output);
    }

    private static void run(Path inputs, Path output) throws IOException {
        try (FixedRecords transactions = new FixedRecords(inputs.resolve("TRANFILE"), 350);
             var bytes = Files.newOutputStream(output, CREATE_NEW, WRITE);
             JsonGenerator json = JSON.createGenerator(bytes);
             FixedRecords dateCards = new FixedRecords(inputs.resolve("DATEPARM"), 80)) {
            json.setRootValueSeparator(null);
            LookupTables lookups = LookupTables.open(inputs);
            DateWindow dates = DateWindow.read(dateCards);
            if (dates != null) {
                writeTransactions(transactions, dates, lookups, new Report(json, dates));
            }
        }
    }

    private static void writeTransactions(FixedRecords transactions, DateWindow dates,
                                          LookupTables lookups, Report report) throws IOException {
        String currentCard = " ".repeat(16);
        String account = "0".repeat(11);
        BigDecimal lastAmount = null;
        for (byte[] row; (row = transactions.read()) != null; ) {
            // NEXT SENTENCE transfers past END-PERFORM, not to the next transaction.
            if (!dates.contains(field(row, 304, 10))) {
                return;
            }

            Transaction transaction = Transaction.parse(row);
            if (!transaction.card().equals(currentCard)) {
                if (lastAmount != null) {
                    report.writeAccountTotals();
                }
                currentCard = transaction.card();
                account = lookups.account(currentCard);
            }
            String type = lookups.type(transaction.type());
            String category = lookups.category(transaction.type() + transaction.category());
            report.writeTransaction(transaction, account, type, category);
            lastAmount = transaction.amount();
        }
        if (lastAmount != null) {
            report.finish(lastAmount);
        }
    }

    record DateWindow(String start, String end) {
        static DateWindow read(FixedRecords dateCards) throws IOException {
            byte[] row = dateCards.read();
            return row == null ? null : new DateWindow(field(row, 0, 10), field(row, 11, 10));
        }

        boolean contains(String processedDate) {
            return processedDate.compareTo(start) >= 0 && processedDate.compareTo(end) <= 0;
        }
    }

    record Transaction(String id, String type, String category, String source, BigDecimal amount, String card) {
        static Transaction parse(byte[] row) throws IOException {
            return new Transaction(field(row, 0, 16), field(row, 16, 2), field(row, 18, 4),
                    field(row, 22, 10), FixedRecords.zonedAmount(field(row, 132, 11)),
                    field(row, 262, 16));
        }
    }

    private record LookupTables(Map<String, String> accounts, Map<String, String> types,
                                Map<String, String> categories) {
        static LookupTables open(Path inputs) throws IOException {
            return new LookupTables(
                    FixedRecords.index(inputs.resolve("CARDXREF"), 50, 16, 25, 11),
                    FixedRecords.index(inputs.resolve("TRANTYPE"), 60, 2, 2, 50),
                    FixedRecords.index(inputs.resolve("TRANCATG"), 60, 6, 6, 50));
        }

        String account(String card) throws IOException {
            return lookup(accounts, card, "CARDXREF");
        }

        String type(String type) throws IOException {
            return lookup(types, type, "TRANTYPE");
        }

        String category(String key) throws IOException {
            return lookup(categories, key, "TRANCATG");
        }

        private static String lookup(Map<String, String> index, String key, String dd) throws IOException {
            String value = index.get(key);
            if (value == null) {
                throw new IOException(dd + ": record not found (file status 23)");
            }
            return value;
        }
    }
}
