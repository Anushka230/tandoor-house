package com.tandoorhouse.dashboard.analytics;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** An inclusive date range taken from ?from=&to= (yyyy-MM-dd). Missing bounds mean "all time". */
public record Range(LocalDate from, LocalDate to, boolean all) {
    static final LocalDate MIN = LocalDate.of(1990, 1, 1), MAX = LocalDate.of(2999, 12, 31);

    public static Range of(String from, String to) {
        if ((from == null || from.isBlank()) && (to == null || to.isBlank())) return new Range(MIN, MAX, true);
        LocalDate f = from == null || from.isBlank() ? MIN : parse(from), t = to == null || to.isBlank() ? MAX : parse(to);
        if (t.isBefore(f)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The end date is before the start date");
        return new Range(f, t, false);
    }
    private static LocalDate parse(String s) { try { return LocalDate.parse(s.trim()); } catch (Exception e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dates must be yyyy-MM-dd"); } }

    /** The window of the same length immediately before this one; null for "all time". */
    public Range previous() {
        if (all || from.equals(MIN) || to.equals(MAX)) return null;
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        return new Range(from.minusDays(days), from.minusDays(1), false);
    }
    public String key() { return all ? "all" : from + "_" + to; }
    public java.sql.Date f() { return java.sql.Date.valueOf(from); }
    public java.sql.Date t() { return java.sql.Date.valueOf(to); }
}
