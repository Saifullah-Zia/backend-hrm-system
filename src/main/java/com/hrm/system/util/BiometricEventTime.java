package com.hrm.system.util;

import com.hrm.system.config.AppTimeZone;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Works out when a fingerprint scan happened, using HRM's own Pakistan time.
 *
 * The device sends its own timestamp, but its clock can be wrong (in November 2026 it was about
 * 15 hours behind, so 6:00 PM check-ins were saved as 3:00 AM). The server's clock is always
 * right, so HRM's time is used. The device timestamp is only used when it agrees with HRM's
 * time to within a few minutes, which keeps the exact second of the scan.
 */
public final class BiometricEventTime {

    /** How far the device clock may differ from HRM's clock and still be trusted. */
    public static final Duration MAX_DIFFERENCE = Duration.ofMinutes(10);

    private static final DateTimeFormatter PLAIN_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private BiometricEventTime() {}

    /** Returns the scan time in Pakistan time: HRM's time, or the device's when the two agree. */
    public static ZonedDateTime resolve(String deviceTimestamp, ZonedDateTime receivedAt) {
        ZonedDateTime scan = parse(deviceTimestamp);
        if (scan == null || differenceMinutes(deviceTimestamp, receivedAt) > MAX_DIFFERENCE.toMinutes()) {
            return receivedAt.withZoneSameInstant(AppTimeZone.PKT);
        }
        return scan;
    }

    /**
     * How many minutes the device clock is ahead (positive) or behind (negative) HRM's clock,
     * or null when the device sent no readable time.
     */
    public static Long offsetMinutes(String deviceTimestamp, ZonedDateTime receivedAt) {
        ZonedDateTime scan = parse(deviceTimestamp);
        return scan == null ? null : Duration.between(receivedAt, scan).toMinutes();
    }

    private static long differenceMinutes(String deviceTimestamp, ZonedDateTime receivedAt) {
        Long offset = offsetMinutes(deviceTimestamp, receivedAt);
        return offset == null ? Long.MAX_VALUE : Math.abs(offset);
    }

    private static ZonedDateTime parse(String timestamp) {
        if (timestamp == null || timestamp.isBlank()) return null;
        String value = timestamp.trim();
        try {
            // Hikvision normally sends an offset, e.g. 2026-11-27T17:58:12+05:00
            return OffsetDateTime.parse(value).atZoneSameInstant(AppTimeZone.PKT);
        } catch (Exception ignored) {
            // fall through to formats without an offset
        }
        try {
            // No offset: the device is in the office, so its clock is on Pakistan time.
            return LocalDateTime.parse(value).atZone(AppTimeZone.PKT);
        } catch (Exception ignored) {
            // fall through
        }
        try {
            return LocalDateTime.parse(value, PLAIN_FORMAT).atZone(AppTimeZone.PKT);
        } catch (Exception ignored) {
            return null;
        }
    }
}
