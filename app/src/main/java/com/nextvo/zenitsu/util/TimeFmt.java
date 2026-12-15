package com.nextvo.zenitsu.util;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Formats the backend's ISO-8601 timestamps for display, in Lagos time.
 *
 * Lagos is UTC+1 with no daylight saving, so the zone is fixed rather than read from the
 * phone — a phone set to another timezone still shows the times the owner's business runs
 * on. A timestamp that cannot be parsed is returned as an empty string rather than "null"
 * or an exception.
 */
public final class TimeFmt {
    private static final TimeZone LAGOS = TimeZone.getTimeZone("Africa/Lagos");

    private TimeFmt() {}

    private static Date parse(String iso) {
        if (iso == null || iso.trim().isEmpty()) return null;
        String value = iso.trim();
        String[] patterns = {
            "yyyy-MM-dd'T'HH:mm:ss.SSSX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd",
        };
        for (String pattern : patterns) {
            try {
                SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.US);
                format.setTimeZone(TimeZone.getTimeZone("UTC"));
                Date parsed = format.parse(value);
                if (parsed != null) return parsed;
            } catch (ParseException ignored) {
                // Try the next shape.
            }
        }
        return null;
    }

    private static String format(Date date, String pattern) {
        SimpleDateFormat out = new SimpleDateFormat(pattern, Locale.US);
        out.setTimeZone(LAGOS);
        return out.format(date);
    }

    /** "15 Dec, 09:05" — or a dash when unknown. */
    public static String shortDateTime(String iso) {
        Date date = parse(iso);
        if (date == null) return "—";
        return format(date, "d MMM, HH:mm");
    }

    /** "09:05" */
    public static String time(String iso) {
        Date date = parse(iso);
        return date == null ? "—" : format(date, "HH:mm");
    }

    /** "15 Dec 2026" */
    public static String date(String iso) {
        Date date = parse(iso);
        return date == null ? "—" : format(date, "d MMM yyyy");
    }

    /** "Today 09:05" / "Yesterday 21:10" / "12 Dec 09:05". */
    public static String friendly(String iso) {
        Date date = parse(iso);
        if (date == null) return "—";
        String day = format(date, "yyyy-MM-dd");
        String nowDay = format(new Date(), "yyyy-MM-dd");
        if (day.equals(nowDay)) return "Today " + format(date, "HH:mm");
        Date yesterday = new Date(System.currentTimeMillis() - 24L * 60 * 60 * 1000);
        if (day.equals(format(yesterday, "yyyy-MM-dd"))) return "Yesterday " + format(date, "HH:mm");
        return format(date, "d MMM, HH:mm");
    }

    /**
     * A countdown label for a call time cap: "14:32" remaining of a 900s budget, or
     * "Started 3 min ago" for a session. Returns mm:ss for seconds remaining.
     */
    public static String countdown(int totalSeconds, long elapsedMillis) {
        long remaining = Math.max(0, totalSeconds - elapsedMillis / 1000L);
        long minutes = remaining / 60;
        long seconds = remaining % 60;
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    /** Seconds between two ISO timestamps, 0 when either is unparseable. */
    public static long secondsBetween(String startIso, String endIso) {
        Date start = parse(startIso);
        Date end = parse(endIso);
        if (start == null || end == null) return 0;
        return Math.max(0, (end.getTime() - start.getTime()) / 1000L);
    }

    /** "2 min 14 s" / "45 s" for a call's length. */
    public static String duration(long seconds) {
        if (seconds <= 0) return "0 s";
        if (seconds < 60) return seconds + " s";
        long minutes = seconds / 60;
        long rest = seconds % 60;
        return rest == 0 ? minutes + " min" : minutes + " min " + rest + " s";
    }
}
