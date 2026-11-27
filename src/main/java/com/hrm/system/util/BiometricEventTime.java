package com.hrm.system.util;

import com.hrm.system.config.AppTimeZone;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Works out when a fingerprint scan actually happened. The device sends its own timestamp with
 * every event, and that is the time attendance must use: the moment the server receives the event
 * can be minutes or hours later if the device retries or was offline.
 */
public final class BiometricEventTime {

    /** Device clocks drift a little, so a timestamp slightly in the future is still accepted. */
    static final Duration MAX_AHEAD = Duration.ofMinutes(5);
    /** A device that was offline replays its backlog. Anything older than this is not trusted. */
    static final Duration MAX_AGE = Duration.ofHours(48);

    private static final DateTimeFormatter PLAIN_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private BiometricEventTime() {}

    /**
     * Returns the scan time in Pakistan time, or {@code receivedAt} when the device sent no usable
     * timestamp or one that cannot be right.
     */
    public static ZonedDateTime resolve(String deviceTimestamp, ZonedDateTime receivedAt) {
        ZonedDateTime scan = parse(deviceTimestamp);
        if (scan == null
                || scan.isAfter(receivedAt.plus(MAX_AHEAD))
                || scan.isBefore(receivedAt.minus(MAX_AGE))) {
            return receivedAt.withZoneSameInstant(AppTimeZone.PKT);
        }
        return scan;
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
