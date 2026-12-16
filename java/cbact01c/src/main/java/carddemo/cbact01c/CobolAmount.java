package carddemo.cbact01c;

import java.math.BigDecimal;

/**
 * PIC S9(10)V99, with the encoded sign retained separately because BigDecimal has no negative zero.
 */
record CobolAmount(BigDecimal value, boolean negative) {
    static final int DIGITS = 12;
    private static final int SCALE = 2;
    private static final String POSITIVE = "{ABCDEFGHI";
    private static final String NEGATIVE = "}JKLMNOPQR";

    static CobolAmount readZoned(String field) {
        char last = field.charAt(DIGITS - 1);
        int digit = NEGATIVE.indexOf(last);
        boolean negative = digit >= 0;
        if (!negative) {
            digit = POSITIVE.indexOf(last);
            if (digit < 0 && last >= '0' && last <= '9') {
                digit = last - '0';
            }
        }
        String prefix = field.substring(0, DIGITS - 1);
        if (digit < 0 || !prefix.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new IllegalArgumentException("Invalid signed zoned amount in ACCTFILE");
        }
        BigDecimal magnitude = new BigDecimal(prefix + digit).movePointLeft(SCALE);
        return new CobolAmount(negative ? magnitude.negate() : magnitude, negative);
    }

    static CobolAmount literal(String decimal) {
        BigDecimal value = new BigDecimal(decimal);
        return new CobolAmount(value, value.signum() < 0);
    }

    String display() {
        return digits() + (negative ? "-" : "+");
    }

    String zoned() {
        String digits = digits();
        return digits.substring(0, DIGITS - 1)
                + (negative ? NEGATIVE : POSITIVE).charAt(digits.charAt(DIGITS - 1) - '0');
    }

    String packed() {
        String digits = '0' + digits();
        var bytes = new StringBuilder(7);
        for (int i = 0; i < DIGITS; i += 2) {
            bytes.append((char) (((digits.charAt(i) - '0') << 4) | (digits.charAt(i + 1) - '0')));
        }
        return bytes.append((char) (((digits.charAt(DIGITS) - '0') << 4) | (negative ? 0xD : 0xC)))
                .toString();
    }

    private String digits() {
        String cents = value.abs().setScale(SCALE).unscaledValue().toString();
        return "0".repeat(DIGITS - cents.length()) + cents;
    }
}
