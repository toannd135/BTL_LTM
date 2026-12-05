package ftpclient.ui;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Month;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class Formats {

    static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final String[] UNITS = {"B", "KB", "MB", "GB", "TB"};
    private static final int BYTES_PER_UNIT = 1024;

    private Formats() {}

    static String humanSize(long bytes) {
        if (bytes < BYTES_PER_UNIT) {
            return bytes + " B";
        }
        double value = bytes;
        int unit = 0;
        while (value >= BYTES_PER_UNIT && unit < UNITS.length - 1) {
            value /= BYTES_PER_UNIT;
            unit++;
        }
        return String.format(Locale.ROOT, value >= 100 ? "%.0f %s" : "%.1f %s", value, UNITS[unit]);
    }

    static String remoteDate(String raw) {
        try {
            String[] fields = raw.trim().split("\\s+");
            Month month = Month.from(DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH).parse(fields[0]));
            int day = Integer.parseInt(fields[1]);
            if (fields[2].contains(":")) {
                LocalDate today = LocalDate.now();
                LocalDate date = LocalDate.of(today.getYear(), month, day);
                if (date.isAfter(today.plusDays(1))) {
                    date = date.minusYears(1);
                }
                return DATE_TIME.format(LocalDateTime.of(date, LocalTime.parse(fields[2])));
            }
            return DATE.format(LocalDate.of(Integer.parseInt(fields[2]), month, day));
        } catch (RuntimeException e) {
            return raw;
        }
    }
}
