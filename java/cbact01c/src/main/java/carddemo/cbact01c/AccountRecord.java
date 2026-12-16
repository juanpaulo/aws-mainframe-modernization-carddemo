package carddemo.cbact01c;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.SequencedCollection;
import java.util.TreeMap;

import static java.nio.charset.StandardCharsets.ISO_8859_1;

record AccountRecord(String id, String status, CobolAmount balance, CobolAmount creditLimit,
                     CobolAmount cashLimit, String openDate, String expiryDate, String reissueDate,
                     CobolAmount cycleCredit, CobolAmount cycleDebit, String zip, String groupId,
                     String filler) {
    private static final int WIDTH = 300;

    static SequencedCollection<AccountRecord> readIndexed(Path path) throws IOException {
        var index = new TreeMap<String, AccountRecord>();
        try (var input = Files.newInputStream(path)) {
            for (byte[] bytes; (bytes = input.readNBytes(WIDTH)).length != 0;) {
                if (bytes.length != WIDTH) {
                    throw new IOException("ACCTFILE has an incomplete 300-byte record");
                }
                var account = decode(new String(bytes, ISO_8859_1));
                if (index.putIfAbsent(account.id(), account) != null) {
                    throw new IOException("ACCTFILE has a duplicate primary key");
                }
            }
        }
        return index.sequencedValues();
    }

    private static AccountRecord decode(String row) {
        String id = row.substring(0, 11);
        if (!id.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new IllegalArgumentException("ACCTFILE primary key is not PIC 9(11)");
        }
        return new AccountRecord(id, row.substring(11, 12),
                zoned(row, 12), zoned(row, 24), zoned(row, 36),
                row.substring(48, 58), row.substring(58, 68), row.substring(68, 78),
                zoned(row, 78), zoned(row, 90),
                row.substring(102, 112), row.substring(112, 122), row.substring(122));
    }

    private static CobolAmount zoned(String row, int offset) {
        return CobolAmount.readZoned(row.substring(offset, offset + CobolAmount.DIGITS));
    }

    String groupDisplay() {
        // GnuCOBOL scalar DISPLAY normalizes bare positive digits to overpunch before this group DISPLAY.
        return id + status + balance.zoned() + creditLimit.zoned() + cashLimit.zoned()
                + openDate + expiryDate + reissueDate + cycleCredit.zoned() + cycleDebit.zoned()
                + zip + groupId + filler;
    }
}
