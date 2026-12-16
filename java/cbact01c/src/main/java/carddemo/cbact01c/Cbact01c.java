package carddemo.cbact01c;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonFactoryBuilder;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.json.JsonWriteFeature;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.fasterxml.jackson.core.JsonEncoding.UTF8;
import static java.nio.charset.StandardCharsets.ISO_8859_1;

public final class Cbact01c {
    private static final CobolAmount OUT_DEBIT = CobolAmount.literal("2525.00");
    private static final CobolAmount ARRAY_DEBIT_1 = CobolAmount.literal("1005.00");
    private static final CobolAmount ARRAY_DEBIT_2 = CobolAmount.literal("1525.00");
    private static final CobolAmount ARRAY_BALANCE_3 = CobolAmount.literal("-1025.00");
    private static final CobolAmount ARRAY_DEBIT_3 = CobolAmount.literal("-2500.00");
    private static final CobolAmount ZERO = CobolAmount.literal("0.00");

    private static final JsonFactory JSON = new JsonFactoryBuilder()
            .enable(JsonWriteFeature.ESCAPE_NON_ASCII)
            .rootValueSeparator("")
            .build();

    private Cbact01c() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("Usage: Cbact01c <inputs-directory> <outputs-directory>");
        }
        run(Path.of(args[0]), Path.of(args[1]), System.out);
        if (System.out.checkError()) {
            throw new IOException("Could not write CBACT01C stdout");
        }
    }

    static void run(Path inputs, Path outputs, OutputStream stdout) throws IOException {
        var accounts = AccountRecord.readIndexed(inputs.resolve("ACCTFILE"));
        Files.createDirectories(outputs);
        var workingStorage = new RecordBuffers();
        try (var out = openOutput(outputs, "OUTFILE");
             var array = openOutput(outputs, "ARRYFILE");
             var variable = openOutput(outputs, "VBRCFILE");
             var log = openOutput(outputs, "stdout")) {
            display(stdout, log, "START OF EXECUTION OF PROGRAM CBACT01C");
            for (var account : accounts) {
                displayAccount(account, stdout, log);
                writeRecord(out, workingStorage.populateOutRecord(account));
                writeRecord(array, populateArrayRecord(account));

                String vb1 = account.id() + account.status();
                String vb2 = populateVb2Record(account);
                display(stdout, log, "VBRC-REC1:" + vb1);
                display(stdout, log, "VBRC-REC2:" + vb2);
                writeRecord(variable, vb1);
                writeRecord(variable, vb2);
                display(stdout, log, account.groupDisplay());
            }
            display(stdout, log, "END OF EXECUTION OF PROGRAM CBACT01C");
        }
        stdout.flush();
    }

    private static void displayAccount(AccountRecord a, OutputStream stdout, JsonGenerator log)
            throws IOException {
        display(stdout, log, "ACCT-ID                 :" + a.id());
        display(stdout, log, "ACCT-ACTIVE-STATUS      :" + a.status());
        display(stdout, log, "ACCT-CURR-BAL           :" + a.balance().display());
        display(stdout, log, "ACCT-CREDIT-LIMIT       :" + a.creditLimit().display());
        display(stdout, log, "ACCT-CASH-CREDIT-LIMIT  :" + a.cashLimit().display());
        display(stdout, log, "ACCT-OPEN-DATE          :" + a.openDate());
        display(stdout, log, "ACCT-EXPIRAION-DATE     :" + a.expiryDate());
        display(stdout, log, "ACCT-REISSUE-DATE       :" + a.reissueDate());
        display(stdout, log, "ACCT-CURR-CYC-CREDIT    :" + a.cycleCredit().display());
        display(stdout, log, "ACCT-CURR-CYC-DEBIT     :" + a.cycleDebit().display());
        display(stdout, log, "ACCT-GROUP-ID           :" + a.groupId());
        display(stdout, log, "-------------------------------------------------");
    }

    private static String populateArrayRecord(AccountRecord a) {
        String balance = a.balance().zoned();
        // INITIALIZE fills otherwise untouched zoned cells with ASCII zeroes, not overpunched zeroes.
        String emptyPair = "0".repeat(CobolAmount.DIGITS) + ZERO.packed();
        return a.id() + balance + ARRAY_DEBIT_1.packed() + balance + ARRAY_DEBIT_2.packed()
                + ARRAY_BALANCE_3.zoned() + ARRAY_DEBIT_3.packed() + emptyPair + emptyPair + "    ";
    }

    private static String populateVb2Record(AccountRecord a) {
        return a.id() + a.balance().zoned() + a.creditLimit().zoned() + a.reissueDate().substring(0, 4);
    }

    static void copyType2Date(String inputDate, char[] outputDate) {
        inputDate.getChars(0, 4, outputDate, 0);
        inputDate.getChars(5, 7, outputDate, 4);
        inputDate.getChars(8, 10, outputDate, 6);
    }

    private static JsonGenerator openOutput(Path outputs, String dd) throws IOException {
        return JSON.createGenerator(outputs.resolve(dd + ".jsonl").toFile(), UTF8);
    }

    private static void writeRecord(JsonGenerator output, String payload) throws IOException {
        output.writeString(payload);
        output.writeRaw('\n');
    }

    private static void display(OutputStream stdout, JsonGenerator log, String line) throws IOException {
        stdout.write(line.getBytes(ISO_8859_1));
        stdout.write('\n');
        for (String physicalLine : line.split("\n", -1)) {
            writeRecord(log, physicalLine);
        }
    }

    private static final class RecordBuffers {
        private final char[] dateOutput = " ".repeat(20).toCharArray();
        private String outDebit = "\0".repeat(7);

        private String populateOutRecord(AccountRecord a) {
            copyType2Date(a.reissueDate(), dateOutput);
            // A nonzero source debit leaves the FD field untouched, even across WRITE operations.
            if (a.cycleDebit().value().signum() == 0) {
                outDebit = OUT_DEBIT.packed();
            }
            return a.id() + a.status() + a.balance().zoned() + a.creditLimit().zoned()
                    + a.cashLimit().zoned() + a.openDate() + a.expiryDate() + new String(dateOutput, 0, 10)
                    + a.cycleCredit().zoned() + outDebit + a.groupId();
        }
    }
}
