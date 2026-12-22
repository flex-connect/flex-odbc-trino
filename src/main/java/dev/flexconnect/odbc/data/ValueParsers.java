package dev.flexconnect.odbc.data;

import dev.flexconnect.odbc.model.TimestampValue;
import java.util.Locale;

/** Field parsers for the fixture CSV files. */
public final class ValueParsers {
    private ValueParsers() {
    }

    public static double parseF64(String value) {
        double parsed = Double.parseDouble(value);
        if (!Double.isFinite(parsed)) {
            throw new IllegalArgumentException("invalid number " + value);
        }
        return parsed;
    }

    public static boolean parseBool(String value) {
        switch (value.toLowerCase(Locale.ROOT)) {
            case "true":
            case "1":
                return true;
            case "false":
            case "0":
                return false;
            default:
                throw new IllegalArgumentException("invalid boolean " + value);
        }
    }

    /**
     * Parse {@code YYYY-MM-DDTHH:MM:SSZ} into components. The literal Z is
     * dropped: SQL_TYPE_TIMESTAMP has no time zone on the wire.
     */
    public static TimestampValue parseTimestamp(String value) {
        String text = value.trim();
        boolean validShape = text.length() == 20
            && text.charAt(4) == '-'
            && text.charAt(7) == '-'
            && text.charAt(10) == 'T'
            && text.charAt(13) == ':'
            && text.charAt(16) == ':'
            && text.charAt(19) == 'Z'
            && isDigits(text, 0, 4)
            && isDigits(text, 5, 2)
            && isDigits(text, 8, 2)
            && isDigits(text, 11, 2)
            && isDigits(text, 14, 2)
            && isDigits(text, 17, 2);
        boolean validRanges = false;
        if (validShape) {
            int year = number(text, 0, 4);
            int month = number(text, 5, 2);
            int day = number(text, 8, 2);
            int hour = number(text, 11, 2);
            int minute = number(text, 14, 2);
            int second = number(text, 17, 2);
            boolean validDate = day >= 1 && day <= daysInMonth(year, month);
            validRanges = validDate
                && hour <= 23
                && minute <= 59
                && second <= 59;
        }
        if (!validShape || !validRanges) {
            throw new IllegalArgumentException(
                "invalid timestamp " + value + "; expected YYYY-MM-DDTHH:MM:SSZ");
        }
        return new TimestampValue(
            number(text, 0, 4),
            number(text, 5, 2),
            number(text, 8, 2),
            number(text, 11, 2),
            number(text, 14, 2),
            number(text, 17, 2),
            0);
    }

    private static boolean isDigits(String value, int start, int length) {
        for (int index = start; index < start + length; index++) {
            if (!Character.isDigit(value.charAt(index))) {
                return false;
            }
        }
        return true;
    }

    private static int number(String value, int start, int length) {
        return Integer.parseInt(value.substring(start, start + length));
    }

    private static boolean isLeapYear(int year) {
        return year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    }

    private static int daysInMonth(int year, int month) {
        switch (month) {
            case 1:
            case 3:
            case 5:
            case 7:
            case 8:
            case 10:
            case 12:
                return 31;
            case 4:
            case 6:
            case 9:
            case 11:
                return 30;
            case 2:
                return isLeapYear(year) ? 29 : 28;
            default:
                return 0;
        }
    }
}
