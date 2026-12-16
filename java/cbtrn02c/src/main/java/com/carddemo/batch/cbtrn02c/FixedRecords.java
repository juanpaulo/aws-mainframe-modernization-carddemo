package com.carddemo.batch.cbtrn02c;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HexFormat;
import java.util.NavigableMap;
import java.util.TreeMap;

final class FixedRecords {
    private static final HexFormat HEX = HexFormat.of();

    private FixedRecords() {
    }

    static String field(byte[] row, int offset, int width) {
        return new String(row, offset, width, StandardCharsets.ISO_8859_1);
    }

    static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.ISO_8859_1);
    }

    static InputStream open(Path dd) throws IOException {
        return new BufferedInputStream(Files.newInputStream(dd));
    }

    static byte[] readNext(InputStream input, Path dd, int width) throws IOException {
        byte[] row = input.readNBytes(width);
        if (row.length == 0) {
            return null;
        }
        if (row.length != width) {
            throw new IOException(dd.getFileName() + " partial fixed record: " + row.length + " / " + width);
        }
        return row;
    }

    static NavigableMap<String, byte[]> loadIndex(Path dd, int width, int keyWidth) throws IOException {
        var byKey = new TreeMap<String, byte[]>();
        try (var input = open(dd)) {
            byte[] row;
            while ((row = readNext(input, dd, width)) != null) {
                // Latin-1 code-unit order is unsigned byte order for the flat index keys.
                if (byKey.putIfAbsent(field(row, 0, keyWidth), row) != null) {
                    throw new IOException(dd.getFileName() + " duplicate input primary key");
                }
            }
        }
        return byKey;
    }

    static void export(Path file, Iterable<byte[]> rows) throws IOException {
        try (var writer = Files.newBufferedWriter(file, StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW)) {
            for (byte[] row : rows) {
                writer.write('"');
                for (byte value : row) {
                    int ch = Byte.toUnsignedInt(value);
                    if (ch == '"' || ch == '\\') {
                        writer.write('\\');
                        writer.write(ch);
                    } else if (ch < 32 || ch > 126) {
                        writer.write("\\u00");
                        writer.write(HEX.toHexDigits(value));
                    } else {
                        writer.write(ch);
                    }
                }
                writer.write("\"\n");
            }
        }
    }
}
