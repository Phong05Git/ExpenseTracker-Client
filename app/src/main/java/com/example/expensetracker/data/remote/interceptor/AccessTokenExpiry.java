package com.example.expensetracker.data.remote.interceptor;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AccessTokenExpiry {
    private static final Pattern TIMESTAMP = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})(?:\\.(\\d{1,7}))?(Z|[+-]\\d{2}:\\d{2})");

    private AccessTokenExpiry() {}

    static boolean isAfter(String value, long thresholdMillis) {
        if (value == null) {
            return false;
        }
        Matcher timestamp = TIMESTAMP.matcher(value);
        if (!timestamp.matches()) {
            return false;
        }

        // The API serializes UTC DateTime with up to seven fractional digits.
        // Normalize to milliseconds for SimpleDateFormat on API 24 and 25.
        String fraction = timestamp.group(2);
        String millis = fraction == null ? "000" : (fraction + "000").substring(0, 3);
        String normalized = timestamp.group(1) + "." + millis + timestamp.group(3);
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.ROOT);
        format.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date expiry = format.parse(normalized, position);
        return expiry != null && position.getIndex() == normalized.length()
                && expiry.getTime() > thresholdMillis;
    }
}
