package vn.soramc.soranap.util;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class VnTimeParser {

    public static final ZoneId DEFAULT_VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final long MAX_RELATIVE_SECONDS = 365L * 86_400L; // 1 year cap to prevent overflow

    private static final DateTimeFormatter VN_DISPLAY_FMT = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");
    private static final Pattern DURATION_PATTERN = Pattern.compile(
            "^([0-9]+)(s|giay|m|p|phut|h|gio|d|ngay)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TIME_ONLY_PATTERN = Pattern.compile("^([0-9]{1,2}):([0-9]{2})$");
    private static final Pattern DATE_ONLY_PATTERN = Pattern.compile("^([0-9]{1,2})/([0-9]{1,2})(?:/([0-9]{4}))?$");
    private static final Pattern DATE_TIME_DASH_PATTERN = Pattern.compile(
            "^([0-9]{1,2})/([0-9]{1,2})(?:/([0-9]{4}))?[-_]([0-9]{1,2}):([0-9]{2})$"
    );

    private VnTimeParser() {
    }

    public static ZoneId resolveZone(String zoneIdStr) {
        if (zoneIdStr == null || zoneIdStr.isBlank()) {
            return DEFAULT_VN_ZONE;
        }
        try {
            return ZoneId.of(zoneIdStr.trim());
        } catch (Exception ex) {
            return DEFAULT_VN_ZONE;
        }
    }

    /**
     * Parses repeat interval in seconds. Accepts pure integer (e.g. "60") or duration ("60s", "2m", "2p").
     */
    public static OptionalLong parseIntervalSeconds(String raw) {
        if (raw == null || raw.isBlank()) {
            return OptionalLong.empty();
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.matches("^[0-9]+$")) {
            try {
                long sec = Long.parseLong(s);
                return sec > 0L && sec <= MAX_RELATIVE_SECONDS ? OptionalLong.of(sec) : OptionalLong.empty();
            } catch (NumberFormatException ex) {
                return OptionalLong.empty();
            }
        }
        return parseRelativeDurationSeconds(s);
    }

    /**
     * Parses relative durations like 30s, 30m, 30p, 2h, 1d.
     */
    public static OptionalLong parseRelativeDurationSeconds(String raw) {
        if (raw == null || raw.isBlank()) {
            return OptionalLong.empty();
        }
        Matcher m = DURATION_PATTERN.matcher(raw.trim().toLowerCase(Locale.ROOT));
        if (!m.matches()) {
            return OptionalLong.empty();
        }
        try {
            long val = Long.parseLong(m.group(1));
            if (val <= 0L) {
                return OptionalLong.empty();
            }
            long factor = switch (m.group(2)) {
                case "s", "giay" -> 1L;
                case "m", "p", "phut" -> 60L;
                case "h", "gio" -> 3600L;
                case "d", "ngay" -> 86400L;
                default -> 0L;
            };
            if (factor <= 0L) {
                return OptionalLong.empty();
            }
            long seconds = Math.multiplyExact(val, factor);
            if (seconds <= 0L || seconds > MAX_RELATIVE_SECONDS) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(seconds);
        } catch (NumberFormatException | ArithmeticException ex) {
            return OptionalLong.empty();
        }
    }

    /**
     * Parses single-token end time:
     * - "forever" / "vinhvien" / "unlimited" / "0" -> 0L
     * - Relative duration: "30m", "2h", "1d", "60s"
     * - VN clock time: "23:59" (today VN time, or tomorrow if already passed)
     * - VN date-time: "25/12-23:59" or "25/12/2026-23:59"
     */
    public static OptionalLong parseEndEpochMillis(String raw, ZoneId zone) {
        if (raw == null || raw.isBlank()) {
            return OptionalLong.empty();
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.equals("0") || s.equals("forever") || s.equals("vinhvien") || s.equals("unlimited")) {
            return OptionalLong.of(0L);
        }

        OptionalLong relSec = parseRelativeDurationSeconds(s);
        if (relSec.isPresent()) {
            try {
                long deltaMs = Math.multiplyExact(relSec.getAsLong(), 1000L);
                return OptionalLong.of(Math.addExact(System.currentTimeMillis(), deltaMs));
            } catch (ArithmeticException ex) {
                return OptionalLong.empty();
            }
        }

        ZonedDateTime nowVn = ZonedDateTime.now(zone);

        Matcher timeMatcher = TIME_ONLY_PATTERN.matcher(s);
        if (timeMatcher.matches()) {
            try {
                int hour = Integer.parseInt(timeMatcher.group(1));
                int minute = Integer.parseInt(timeMatcher.group(2));
                LocalTime targetTime = LocalTime.of(hour, minute);
                ZonedDateTime target = ZonedDateTime.of(nowVn.toLocalDate(), targetTime, zone);
                if (!target.isAfter(nowVn)) {
                    target = target.plusDays(1);
                }
                return OptionalLong.of(target.toInstant().toEpochMilli());
            } catch (Exception ignored) {
                return OptionalLong.empty();
            }
        }

        Matcher dtMatcher = DATE_TIME_DASH_PATTERN.matcher(s);
        if (dtMatcher.matches()) {
            return buildDateTimeEpoch(
                    dtMatcher.group(1),
                    dtMatcher.group(2),
                    dtMatcher.group(3),
                    dtMatcher.group(4),
                    dtMatcher.group(5),
                    nowVn,
                    zone
            );
        }

        return OptionalLong.empty();
    }

    /**
     * Parses two-token VN date + time, e.g. "25/12" and "23:59".
     */
    public static OptionalLong parseTwoTokenDateTime(String dateToken, String timeToken, ZoneId zone) {
        if (dateToken == null || timeToken == null) {
            return OptionalLong.empty();
        }
        Matcher d = DATE_ONLY_PATTERN.matcher(dateToken.trim());
        Matcher t = TIME_ONLY_PATTERN.matcher(timeToken.trim());
        if (!d.matches() || !t.matches()) {
            return OptionalLong.empty();
        }
        ZonedDateTime nowVn = ZonedDateTime.now(zone);
        return buildDateTimeEpoch(d.group(1), d.group(2), d.group(3), t.group(1), t.group(2), nowVn, zone);
    }

    private static OptionalLong buildDateTimeEpoch(
            String dayStr, String monthStr, String yearStr,
            String hourStr, String minuteStr,
            ZonedDateTime nowVn, ZoneId zone
    ) {
        try {
            int day = Integer.parseInt(dayStr);
            int month = Integer.parseInt(monthStr);
            int year = yearStr != null ? Integer.parseInt(yearStr) : nowVn.getYear();
            int hour = Integer.parseInt(hourStr);
            int minute = Integer.parseInt(minuteStr);

            LocalDate date = LocalDate.of(year, month, day);
            LocalTime time = LocalTime.of(hour, minute);
            ZonedDateTime target = ZonedDateTime.of(LocalDateTime.of(date, time), zone);

            if (yearStr == null && !target.isAfter(nowVn)) {
                target = target.plusYears(1);
            }
            if (!target.isAfter(nowVn)) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(target.toInstant().toEpochMilli());
        } catch (Exception ignored) {
            return OptionalLong.empty();
        }
    }

    public static String formatVnDateTime(long epochMillis, ZoneId zone) {
        if (epochMillis <= 0L) {
            return "Đến khi tắt";
        }
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), zone).format(VN_DISPLAY_FMT);
    }
}
