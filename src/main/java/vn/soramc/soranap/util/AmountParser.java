package vn.soramc.soranap.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AmountParser {

    private static final Pattern AMOUNT_PATTERN = Pattern.compile(
            "^([0-9]+(?:[.,][0-9]+)?)(k|m|tr|trieu|d|đ|vnd)?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final ThreadLocal<DecimalFormat> VND_FORMAT = ThreadLocal.withInitial(() -> {
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.US);
        symbols.setGroupingSeparator(',');
        return new DecimalFormat("#,###", symbols);
    });

    private AmountParser() {
    }

    /**
     * Parses Vietnamese recharge formats such as:
     * 50k, 50K, 50.5k, 1m, 1.5tr, 50000, 50.000, 50,000, 50000vnd.
     */
    public static OptionalLong parseVnd(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) {
            return OptionalLong.empty();
        }

        String cleaned = rawInput.trim()
                .toLowerCase(Locale.ROOT)
                .replace(" ", "")
                .replace("_", "");

        // If no suffix and contains grouping separators like 50.000 or 50,000
        if (cleaned.matches("^[0-9]{1,3}([.,][0-9]{3})+(d|đ|vnd)?$")) {
            String digitsOnly = cleaned.replaceAll("[^0-9]", "");
            try {
                long value = Long.parseLong(digitsOnly);
                return value > 0 ? OptionalLong.of(value) : OptionalLong.empty();
            } catch (NumberFormatException ex) {
                return OptionalLong.empty();
            }
        }

        Matcher matcher = AMOUNT_PATTERN.matcher(cleaned);
        if (!matcher.matches()) {
            return OptionalLong.empty();
        }

        String numberPart = matcher.group(1).replace(',', '.');
        String suffix = matcher.group(2);

        try {
            BigDecimal base = new BigDecimal(numberPart);
            BigDecimal multiplier = BigDecimal.ONE;

            if (suffix != null) {
                switch (suffix) {
                    case "k" -> multiplier = BigDecimal.valueOf(1_000L);
                    case "m", "tr", "trieu" -> multiplier = BigDecimal.valueOf(1_000_000L);
                    default -> multiplier = BigDecimal.ONE;
                }
            }

            BigDecimal result = base.multiply(multiplier).setScale(0, RoundingMode.CEILING);
            if (result.compareTo(BigDecimal.ZERO) <= 0 || result.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(result.longValueExact());
        } catch (ArithmeticException | NumberFormatException ex) {
            return OptionalLong.empty();
        }
    }

    public static String formatVnd(long vnd) {
        return VND_FORMAT.get().format(vnd) + "đ";
    }

    public static String formatShort(long vnd) {
        if (vnd >= 1_000_000L && vnd % 100_000L == 0) {
            if (vnd % 1_000_000L == 0) {
                return (vnd / 1_000_000L) + "m";
            }
            return String.format(Locale.US, "%.1fm", vnd / 1_000_000.0);
        }
        if (vnd >= 1_000L && vnd % 100L == 0) {
            if (vnd % 1_000L == 0) {
                return (vnd / 1_000L) + "k";
            }
            return String.format(Locale.US, "%.1fk", vnd / 1_000.0);
        }
        return VND_FORMAT.get().format(vnd) + "đ";
    }
}
