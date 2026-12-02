package com.tandoorhouse.dashboard.analytics;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class RangeTest {
    @Test void emptyMeansAllTime() { assertTrue(Range.of(null, "").all()); assertNull(Range.of(null, null).previous()); }
    @Test void previousPeriodHasTheSameLength() {
        Range r = Range.of("2026-11-01", "2026-11-30"), p = r.previous();
        assertEquals("2026-10-02", p.from().toString()); assertEquals("2026-10-31", p.to().toString());
    }
    @Test void badInputIsRejected() {
        assertThrows(ResponseStatusException.class, () -> Range.of("2026-13-01", "2026-12-01"));
        assertThrows(ResponseStatusException.class, () -> Range.of("2026-12-05", "2026-12-01"));
        assertThrows(ResponseStatusException.class, () -> Range.of("'; DROP TABLE th_orders;--", null));
    }
}
