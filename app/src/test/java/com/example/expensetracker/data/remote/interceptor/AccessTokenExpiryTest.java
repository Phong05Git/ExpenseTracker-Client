package com.example.expensetracker.data.remote.interceptor;

import org.junit.Test;

import java.time.Instant;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AccessTokenExpiryTest {
    private static final long NOW = Instant.parse("2026-11-26T00:00:00Z").toEpochMilli();
    private static final long REFRESH_THRESHOLD = NOW + 30_000;

    @Test
    public void comparesUtcOffsetsAndFractionalSecondsAtRefreshBoundary() {
        assertFalse(AccessTokenExpiry.isAfter("2026-11-25T23:59:59.9999999Z", NOW));
        assertTrue(AccessTokenExpiry.isAfter("2026-11-26T00:00:10Z", NOW));
        assertFalse(AccessTokenExpiry.isAfter("2026-11-26T00:00:10Z", REFRESH_THRESHOLD));
        assertFalse(AccessTokenExpiry.isAfter("2026-11-26T00:00:30Z", REFRESH_THRESHOLD));
        assertTrue(AccessTokenExpiry.isAfter("2026-11-26T07:00:30.0010001+07:00", REFRESH_THRESHOLD));
        assertTrue(AccessTokenExpiry.isAfter("2026-11-25T20:00:31-04:00", REFRESH_THRESHOLD));
    }

    @Test
    public void missingAndMalformedTimestampsNeverQualifyAsFresh() {
        assertFalse(AccessTokenExpiry.isAfter(null, NOW));
        assertFalse(AccessTokenExpiry.isAfter("", NOW));
        assertFalse(AccessTokenExpiry.isAfter("2026-11-31T00:00:00Z", NOW));
        assertFalse(AccessTokenExpiry.isAfter("2026-11-27T00:00:00", NOW));
        assertFalse(AccessTokenExpiry.isAfter("2026-11-27T00:00:00Z extra", NOW));
    }
}
