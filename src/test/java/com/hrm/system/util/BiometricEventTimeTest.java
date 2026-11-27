package com.hrm.system.util;

import com.hrm.system.config.AppTimeZone;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BiometricEventTimeTest {

    private static final ZonedDateTime RECEIVED = ZonedDateTime.of(2026, 11, 27, 18, 14, 0, 0, AppTimeZone.PKT);

    @Test
    void usesTheScanTimeWhenTheEventArrivesLate() {
        ZonedDateTime scan = BiometricEventTime.resolve("2026-11-27T17:58:12+05:00", RECEIVED);
        assertEquals(ZonedDateTime.of(2026, 11, 27, 17, 58, 12, 0, AppTimeZone.PKT), scan);
    }

    @Test
    void convertsOtherOffsetsToPakistanTime() {
        ZonedDateTime scan = BiometricEventTime.resolve("2026-11-27T12:58:12Z", RECEIVED);
        assertEquals(ZonedDateTime.of(2026, 11, 27, 17, 58, 12, 0, AppTimeZone.PKT), scan);
    }

    @Test
    void treatsTimestampsWithoutOffsetAsPakistanTime() {
        assertEquals(17, BiometricEventTime.resolve("2026-11-27T17:58:12", RECEIVED).getHour());
        assertEquals(17, BiometricEventTime.resolve("2026-11-27 17:58:12", RECEIVED).getHour());
    }

    @Test
    void fallsBackToTheReceivedTimeWhenTheTimestampCannotBeRight() {
        assertEquals(RECEIVED, BiometricEventTime.resolve(null, RECEIVED));
        assertEquals(RECEIVED, BiometricEventTime.resolve("not a date", RECEIVED));
        assertEquals(RECEIVED, BiometricEventTime.resolve("2026-11-27T19:00:00+05:00", RECEIVED));
        assertEquals(RECEIVED, BiometricEventTime.resolve("2026-11-20T17:58:00+05:00", RECEIVED));
    }

    @Test
    void acceptsAClockThatIsSlightlyAhead() {
        assertEquals(18, BiometricEventTime.resolve("2026-11-27T18:17:00+05:00", RECEIVED).getHour());
    }
}
