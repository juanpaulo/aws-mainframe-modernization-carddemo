package carddemo.cbtrn03c;

import com.fasterxml.jackson.core.JsonGenerator;

import java.io.IOException;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

final class Report {
    private static final int RECORD_WIDTH = 133;
    private static final int PAGE_SIZE = 20;
    private static final String RULE = "-".repeat(RECORD_WIDTH);
    private static final BigDecimal TOTAL_LIMIT = new BigDecimal("1000000000.00");
    private static final String COLUMN_HEADINGS = pad("Transaction ID", 17) + pad("Account ID", 12)
            + pad("Transaction Type", 19) + pad("Tran Category", 35) + pad("Tran Source", 14)
            + "         Amount";

    private final JsonGenerator output;
    private final Cbtrn03c.DateWindow dates;
    private final DecimalFormat magnitude = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ROOT));
    private boolean first = true;
    private int pagePosition;
    private BigDecimal pageTotal = BigDecimal.ZERO;
    private BigDecimal accountTotal = BigDecimal.ZERO;
    private BigDecimal grandTotal = BigDecimal.ZERO;

    Report(JsonGenerator output, Cbtrn03c.DateWindow dates) {
        this.output = output;
        this.dates = dates;
        magnitude.setMinimumIntegerDigits(0);
    }

    void writeTransaction(Cbtrn03c.Transaction transaction, String account, String type, String category)
            throws IOException {
        if (first) {
            writeHeaders();
            first = false;
        }
        if (pagePosition == 0) {
            writePageTotals();
            writeHeaders();
        }
        addAmount(transaction.amount());
        writeDetail(transaction, account, type, category);
    }

    void finish(BigDecimal lastAmount) throws IOException {
        // The failed READ leaves the last record in working storage, and EOF does not write an account subtotal.
        addAmount(lastAmount);
        writePageTotals();
        writeGrandTotals();
    }

    private void addAmount(BigDecimal amount) {
        pageTotal = addToTotal(pageTotal, amount);
        accountTotal = addToTotal(accountTotal, amount);
    }

    private static BigDecimal addToTotal(BigDecimal total, BigDecimal amount) {
        // ADD without ON SIZE ERROR drops high-order digits beyond S9(09)V99.
        return total.add(amount).remainder(TOTAL_LIMIT);
    }

    private void writePageTotals() throws IOException {
        writeTotal("Page Total ", pageTotal);
        grandTotal = addToTotal(grandTotal, pageTotal);
        pageTotal = BigDecimal.ZERO;
        writeReportRecord(RULE);
    }

    void writeAccountTotals() throws IOException {
        writeTotal("Account Total", accountTotal);
        accountTotal = BigDecimal.ZERO;
        writeReportRecord(RULE);
    }

    private void writeGrandTotals() throws IOException {
        writeTotal("Grand Total", grandTotal);
    }

    private void writeHeaders() throws IOException {
        writeReportRecord(pad("DALYREPT", 38) + pad("Daily Transaction Report", 41)
                + "Date Range: " + dates.start() + " to " + dates.end());
        writeReportRecord("");
        writeReportRecord(COLUMN_HEADINGS);
        writeReportRecord(RULE);
    }

    private void writeDetail(Cbtrn03c.Transaction transaction, String account, String type, String category)
            throws IOException {
        writeReportRecord(transaction.id() + " " + account + " " + transaction.type() + "-"
                + type.substring(0, 15) + " " + transaction.category() + "-" + category.substring(0, 29)
                + " " + transaction.source() + "    " + editAmount(transaction.amount(), false));
    }

    private void writeTotal(String label, BigDecimal amount) throws IOException {
        writeReportRecord(label + ".".repeat(97 - label.length()) + editAmount(amount, true));
    }

    private String editAmount(BigDecimal amount, boolean explicitPositive) {
        if (amount.signum() == 0) {
            return " ".repeat(15);
        }
        char sign = amount.signum() < 0 ? '-' : explicitPositive ? '+' : ' ';
        String digits = magnitude.format(amount.abs());
        return sign + " ".repeat(14 - digits.length()) + digits;
    }

    private void writeReportRecord(String line) throws IOException {
        output.writeString(pad(line, RECORD_WIDTH));
        output.writeRaw('\n');
        pagePosition = (pagePosition + 1) % PAGE_SIZE;
    }

    private static String pad(String value, int width) {
        return value + " ".repeat(width - value.length());
    }
}
