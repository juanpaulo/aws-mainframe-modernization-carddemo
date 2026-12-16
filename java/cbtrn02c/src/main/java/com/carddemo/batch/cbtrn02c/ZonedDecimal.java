package com.carddemo.batch.cbtrn02c;

import java.math.BigDecimal;
import java.math.BigInteger;

final class ZonedDecimal {
    private static final String POSITIVE = "{ABCDEFGHI";
    private static final String NEGATIVE = "}JKLMNOPQR";
    private static final int SCALE = 2;

    private ZonedDecimal() {
    }

    static BigDecimal read(byte[] row, int offset, int width) {
        String prefix = FixedRecords.field(row, offset, width - 1);
        if (!prefix.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new IllegalArgumentException("Invalid zoned decimal digits at byte " + (offset + 1));
        }
        char tail = (char) row[offset + width - 1];
        int digit = POSITIVE.indexOf(tail);
        boolean negative = false;
        if (digit < 0) {
            digit = NEGATIVE.indexOf(tail);
            negative = digit >= 0;
        }
        if (digit < 0 && tail >= '0' && tail <= '9') {
            digit = tail - '0';
        }
        if (digit < 0) {
            throw new IllegalArgumentException("Invalid zoned decimal sign digit at byte " + (offset + width));
        }
        return new BigDecimal(new BigInteger((negative ? "-" : "") + prefix + digit), SCALE);
    }

    static void normalizeSign(byte[] row, int offset, int width) {
        int last = offset + width - 1;
        int digit = row[last] - '0';
        if (digit >= 0 && digit <= 9) {
            row[last] = (byte) POSITIVE.charAt(digit);
        }
    }

    static BigDecimal fit(BigDecimal amount, int digits) {
        // DISPLAY arithmetic without ON SIZE ERROR keeps the low-order digits of the receiving PIC.
        BigInteger cents = amount.movePointRight(SCALE).toBigIntegerExact();
        return new BigDecimal(cents.remainder(BigInteger.TEN.pow(digits)), SCALE);
    }

    static void add(byte[] row, int offset, int width, BigDecimal amount) {
        write(row, offset, width, read(row, offset, width).add(amount));
    }

    static void write(byte[] row, int offset, int width, BigDecimal amount) {
        String value = fit(amount, width).unscaledValue().abs().toString();
        String digits = "0".repeat(width - value.length()) + value;
        String sign = amount.signum() < 0 ? NEGATIVE : POSITIVE;
        byte[] encoded = FixedRecords.bytes(digits.substring(0, width - 1)
                + sign.charAt(digits.charAt(width - 1) - '0'));
        System.arraycopy(encoded, 0, row, offset, width);
    }
}
