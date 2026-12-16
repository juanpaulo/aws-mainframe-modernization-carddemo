package com.carddemo.batch.cbact04c;

import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

final class FixedRecords {
    private static final String POSITIVE = "{ABCDEFGHI";
    private static final String NEGATIVE = "}JKLMNOPQR";
    private static final HexFormat HEX = HexFormat.of();

    private FixedRecords() {}

    record IndexLayout(String dd, int width, int keyWidth) {
        NavigableMap<String, String> load(Path inputs) throws IOException {
            // Latin-1 preserves each byte and orders keys by unsigned byte value.
            String bytes = Files.readString(inputs.resolve(dd), StandardCharsets.ISO_8859_1);
            if (bytes.length() % width != 0) {
                throw new IOException(dd + " has an incomplete " + width + "-byte record");
            }
            NavigableMap<String, String> index = new TreeMap<>();
            for (int offset = 0; offset < bytes.length(); offset += width) {
                String row = bytes.substring(offset, offset + width);
                insert(index, row.substring(0, keyWidth), row, dd + " primary");
            }
            return index;
        }
    }

    static void insert(Map<String, String> index, String key, String row, String name)
            throws IOException {
        if (index.putIfAbsent(key, row) != null) {
            throw new IOException("Duplicate " + name + " key");
        }
    }

    static BigDecimal readAmount(String row, int start, int width) {
        int last = start + width - 1;
        for (int i = start; i < last; i++) {
            if (!digit(row.charAt(i))) {
                throw new IllegalArgumentException("Invalid IBM zoned decimal digit");
            }
        }
        char tail = row.charAt(last);
        int negative = NEGATIVE.indexOf(tail);
        int magnitude = negative >= 0 ? negative
                : digit(tail) ? tail - '0' : POSITIVE.indexOf(tail);
        if (magnitude < 0) {
            throw new IllegalArgumentException("Invalid IBM zoned decimal sign digit");
        }
        String digits = row.substring(start, last) + (char) ('0' + magnitude);
        BigDecimal value = new BigDecimal(digits).movePointLeft(2);
        return negative >= 0 ? value.negate() : value;
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    static BigDecimal storeAmount(BigDecimal value, int integerDigits) {
        // Without ROUNDED or ON SIZE ERROR, the receiving PIC drops excess low and high digits.
        return value.setScale(2, RoundingMode.DOWN)
                .remainder(BigDecimal.TEN.pow(integerDigits));
    }

    static String writeAmount(BigDecimal value, int width) {
        String digits = value.setScale(2).abs().unscaledValue().toString();
        String signs = value.signum() < 0 ? NEGATIVE : POSITIVE;
        int last = digits.length() - 1;
        return "0".repeat(width - digits.length())
                + digits.substring(0, last) + signs.charAt(digits.charAt(last) - '0');
    }

    static void writeRecord(BufferedWriter out, String record, int width) throws IOException {
        if (record.length() != width) {
            throw new IOException("Output record does not fit its " + width + "-byte layout");
        }
        out.write('"');
        for (int i = 0; i < record.length(); i++) {
            char c = record.charAt(i);
            switch (c) {
                case '"' -> out.write("\\\"");
                case '\\' -> out.write("\\\\");
                case '\b' -> out.write("\\b");
                case '\f' -> out.write("\\f");
                case '\n' -> out.write("\\n");
                case '\r' -> out.write("\\r");
                case '\t' -> out.write("\\t");
                default -> {
                    if (c >= ' ' && c <= '~') {
                        out.write(c);
                    } else {
                        out.write("\\u");
                        out.write(HEX.toHexDigits(c));
                    }
                }
            }
        }
        out.write("\"\n");
    }
}
