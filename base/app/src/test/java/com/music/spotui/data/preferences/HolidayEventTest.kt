package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class HolidayEventTest {
    @Test
    fun dec1MidnightActivatesStrictlyInUsersLocalTimezoneWorldwide() {
        // UTC instant 2026-11-30T15:00:00Z -> Dec 1 00:00 in Asia/Tokyo (active), Nov 30 10:00 in New York (inactive)
        val utcNov30Afternoon = Instant.parse("2026-11-30T15:00:00Z")
        val tokyoLocal = LocalDateTime.ofInstant(utcNov30Afternoon, ZoneId.of("Asia/Tokyo"))
        val newYorkLocal = LocalDateTime.ofInstant(utcNov30Afternoon, ZoneId.of("America/New_York"))
        val bucharestLocal = LocalDateTime.ofInstant(utcNov30Afternoon, ZoneId.of("Europe/Bucharest"))

        assertEquals(HolidayKind.WINTER, HolidaySchedule.holidayForLocalTime(tokyoLocal))
        assertEquals(HolidayKind.NONE, HolidaySchedule.holidayForLocalTime(newYorkLocal))
        assertEquals(HolidayKind.NONE, HolidaySchedule.holidayForLocalTime(bucharestLocal))

        // At 2026-12-01T04:59:59Z, New York is 23:59:59 Nov 30 -> NONE; 1s later at 05:00:00Z -> WINTER.
        val beforeNyMidnight = LocalDateTime.ofInstant(Instant.parse("2026-12-01T04:59:59Z"), ZoneId.of("America/New_York"))
        val atNyMidnight = LocalDateTime.ofInstant(Instant.parse("2026-12-01T05:00:00Z"), ZoneId.of("America/New_York"))
        assertEquals(HolidayKind.NONE, HolidaySchedule.holidayForLocalTime(beforeNyMidnight))
        assertEquals(HolidayKind.WINTER, HolidaySchedule.holidayForLocalTime(atNyMidnight))
    }

    @Test
    fun winterAndHalloweenDateBoundariesWorkAcrossYearWrap() {
        assertEquals(HolidayKind.NONE, HolidaySchedule.holidayForLocalTime(LocalDateTime.of(2026, 11, 30, 23, 59, 59)))
        assertEquals(HolidayKind.WINTER, HolidaySchedule.holidayForLocalTime(LocalDateTime.of(2026, 12, 1, 0, 0, 0)))
        assertEquals(HolidayKind.WINTER, HolidaySchedule.holidayForLocalTime(LocalDateTime.of(2026, 12, 31, 23, 59, 59)))
        assertEquals(HolidayKind.WINTER, HolidaySchedule.holidayForLocalTime(LocalDateTime.of(2027, 1, 1, 0, 0, 0)))
        assertEquals(HolidayKind.WINTER, HolidaySchedule.holidayForLocalTime(LocalDateTime.of(2027, 1, 7, 23, 59, 59)))
        assertEquals(HolidayKind.NONE, HolidaySchedule.holidayForLocalTime(LocalDateTime.of(2027, 1, 8, 0, 0, 0)))

        assertEquals(HolidayKind.NONE, HolidaySchedule.holidayForLocalTime(LocalDateTime.of(2026, 10, 23, 23, 59, 59)))
        assertEquals(HolidayKind.HALLOWEEN, HolidaySchedule.holidayForLocalTime(LocalDateTime.of(2026, 10, 24, 0, 0, 0)))
        assertEquals(HolidayKind.HALLOWEEN, HolidaySchedule.holidayForLocalTime(LocalDateTime.of(2026, 11, 1, 23, 59, 59)))
        assertEquals(HolidayKind.NONE, HolidaySchedule.holidayForLocalTime(LocalDateTime.of(2026, 11, 2, 0, 0, 0)))
    }

    @Test
    fun boundaryTimersMatchLocalMidnightAndDstTransitions() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val beforeDec1 = LocalDateTime.of(2026, 11, 30, 23, 59, 30).atZone(tokyo)
        assertEquals(30_000L, HolidaySchedule.millisUntilNextBoundary(beforeDec1))

        val beforeJan8 = LocalDateTime.of(2027, 1, 7, 23, 59, 0).atZone(tokyo)
        assertEquals(60_000L, HolidaySchedule.millisUntilNextBoundary(beforeJan8))

        // New York falls back 1h at 02:00 on Sunday Nov 1, 2026 -> 25h day until Nov 2 00:00.
        val ny = ZoneId.of("America/New_York")
        val nyNov1PreDst = LocalDateTime.of(2026, 11, 1, 0, 0, 0).atZone(ny)
        assertEquals(25L * 3_600_000L, HolidaySchedule.millisUntilNextBoundary(nyNov1PreDst))
    }

    @Test
    fun manualHolidayModesOverrideLocalScheduleForTesting() {
        val midJuly = LocalDateTime.of(2026, 7, 15, 12, 0)
        val dec3 = LocalDateTime.of(2026, 12, 3, 12, 0)

        assertEquals(HolidayKind.NONE, HolidayEventPref.resolve(HolidayMode.AUTO, midJuly))
        assertEquals(HolidayKind.WINTER, HolidayEventPref.resolve(HolidayMode.AUTO, dec3))
        assertEquals(HolidayKind.WINTER, HolidayEventPref.resolve(HolidayMode.WINTER, midJuly))
        assertEquals(HolidayKind.HALLOWEEN, HolidayEventPref.resolve(HolidayMode.HALLOWEEN, dec3))
        assertEquals(HolidayKind.NONE, HolidayEventPref.resolve(HolidayMode.OFF, dec3))
    }
}
