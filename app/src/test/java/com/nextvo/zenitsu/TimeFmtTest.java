package com.nextvo.zenitsu;

import static org.junit.Assert.assertEquals;

import com.nextvo.zenitsu.util.TimeFmt;

import org.junit.Test;

/**
 * Pure-JVM tests for the timestamp formatter. Lagos is UTC+1 all year, so a UTC instant
 * at 08:05 must display as 09:05 regardless of the machine running the test.
 */
public class TimeFmtTest {
    @Test
    public void formatsUtcInstantInLagosTime() {
        assertEquals("09:05", TimeFmt.time("2026-12-15T08:05:00Z"));
    }

    @Test
    public void formatsDate() {
        assertEquals("15 Dec 2026", TimeFmt.date("2026-12-15T08:05:00Z"));
    }

    @Test
    public void unparseableValueBecomesADash() {
        assertEquals("—", TimeFmt.time("not a date"));
        assertEquals("—", TimeFmt.shortDateTime(null));
    }

    @Test
    public void durationReadsInMinutesAndSeconds() {
        assertEquals("0 s", TimeFmt.duration(0));
        assertEquals("45 s", TimeFmt.duration(45));
        assertEquals("2 min", TimeFmt.duration(120));
        assertEquals("2 min 14 s", TimeFmt.duration(134));
    }

    @Test
    public void computesSecondsBetweenTwoInstants() {
        assertEquals(90, TimeFmt.secondsBetween("2026-12-15T09:00:00Z", "2026-12-15T09:01:30Z"));
        assertEquals(0, TimeFmt.secondsBetween("bogus", "2026-12-15T09:01:30Z"));
    }

    @Test
    public void countdownFormatsMinutesAndSeconds() {
        assertEquals("15:00", TimeFmt.countdown(900, 0));
        assertEquals("14:59", TimeFmt.countdown(900, 1000));
        assertEquals("0:00", TimeFmt.countdown(900, 900_000));
    }
}
