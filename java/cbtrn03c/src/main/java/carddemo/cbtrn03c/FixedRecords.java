package carddemo.cbtrn03c;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

final class FixedRecords implements AutoCloseable {
    private final Path path;
    private final int width;
    private final InputStream input;

    FixedRecords(Path path, int width) throws IOException {
        this.path = path;
        this.width = width;
        input = new BufferedInputStream(Files.newInputStream(path));
    }

    byte[] read() throws IOException {
        byte[] row = input.readNBytes(width);
        if (row.length == 0) {
            return null;
        }
        if (row.length != width) {
            throw new EOFException(path.getFileName() + ": partial " + width + "-byte record");
        }
        return row;
    }

    @Override
    public void close() throws IOException {
        input.close();
    }

    static Map<String, String> index(Path path, int width, int keyWidth, int valueOffset,
                                     int valueWidth) throws IOException {
        Map<String, String> rows = new HashMap<>();
        try (FixedRecords records = new FixedRecords(path, width)) {
            for (byte[] row; (row = records.read()) != null; ) {
                if (rows.putIfAbsent(field(row, 0, keyWidth), field(row, valueOffset, valueWidth)) != null) {
                    throw new IOException(path.getFileName() + ": duplicate primary key");
                }
            }
        }
        return rows;
    }

    static String field(byte[] row, int offset, int width) {
        return new String(row, offset, width, StandardCharsets.ISO_8859_1);
    }

    static BigDecimal zonedAmount(String zoned) throws IOException {
        int lastOffset = zoned.length() - 1;
        char last = zoned.charAt(lastOffset);
        int digit = "{ABCDEFGHI".indexOf(last);
        boolean negative = false;
        if (digit < 0) {
            digit = "}JKLMNOPQR".indexOf(last);
            negative = digit >= 0;
        }
        if (digit < 0 && last >= '0' && last <= '9') {
            digit = last - '0';
        }
        String prefix = zoned.substring(0, lastOffset);
        if (digit < 0 || !prefix.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new IOException("TRANFILE: invalid IBM zoned amount");
        }
        return new BigDecimal((negative ? "-" : "") + prefix + digit).movePointLeft(2);
    }
}
