package com.music.spotui.data.preferences

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month
import java.time.ZonedDateTime

/** Seasonal holiday themes rendered automatically by local clock or selected manually for testing. */
enum class HolidayKind {
    NONE,
    WINTER,
    HALLOWEEN,
}

/** User preference in Settings -> Display controlling how seasonal holiday visuals activate. */
enum class HolidayMode(val prefValue: String) {
    AUTO("auto"),
    WINTER("winter"),
    HALLOWEEN("halloween"),
    OFF("off"),
    ;

    companion object {
        fun fromPref(value: String?): HolidayMode =
            entries.firstOrNull { it.prefValue == value } ?: AUTO
    }
}

private const val PREF = "settings_prefs"
private const val KEY_HOLIDAY_MODE = "holiday_mode"

private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

/**
 * Computes seasonal holiday schedule strictly in the user's device-local calendar & timezone:
 * - Halloween: Oct 24 00:00:00 -> Nov 1 23:59:59.999 local time
 * - Winter Holidays: Dec 1 00:00:00 -> Jan 7 23:59:59.999 local time
 */
object HolidaySchedule {
    fun holidayForLocalTime(now: LocalDateTime = LocalDateTime.now()): HolidayKind {
        val month = now.month
        val day = now.dayOfMonth
        return when {
            month == Month.DECEMBER || (month == Month.JANUARY && day <= 7) -> HolidayKind.WINTER
            (month == Month.OCTOBER && day >= 24) || (month == Month.NOVEMBER && day == 1) -> HolidayKind.HALLOWEEN
            else -> HolidayKind.NONE
        }
    }

    /**
     * Exact milliseconds from [now] until the next seasonal start/end midnight boundary in `now.zone`
     * (handles DST transitions and Dec 31 -> Jan 1 year boundaries).
     */
    fun millisUntilNextBoundary(now: ZonedDateTime = ZonedDateTime.now()): Long {
        val zone = now.zone
        val year = now.year
        val boundaries = listOf(
            LocalDate.of(year, Month.JANUARY, 8).atStartOfDay(zone),
            LocalDate.of(year, Month.OCTOBER, 24).atStartOfDay(zone),
            LocalDate.of(year, Month.NOVEMBER, 2).atStartOfDay(zone),
            LocalDate.of(year, Month.DECEMBER, 1).atStartOfDay(zone),
            LocalDate.of(year + 1, Month.JANUARY, 8).atStartOfDay(zone),
            LocalDate.of(year + 1, Month.OCTOBER, 24).atStartOfDay(zone),
        )
        var bestMs = Long.MAX_VALUE
        for (target in boundaries) {
            if (target.isAfter(now)) {
                val ms = Duration.between(now, target).toMillis()
                if (ms in 1L until bestMs) bestMs = ms
            }
        }
        return if (bestMs == Long.MAX_VALUE) 86_400_000L else bestMs.coerceAtLeast(250L)
    }
}

/** Persistent Display setting allowing automatic local-date holidays or manual preview toggles. */
object HolidayEventPref {
    var mode by mutableStateOf(
        HolidayMode.fromPref(
            runCatching { prefs(com.music.spotui.di.Graph.app).getString(KEY_HOLIDAY_MODE, HolidayMode.AUTO.prefValue) }.getOrNull(),
        ),
    )
        private set

    fun set(c: Context, value: HolidayMode) {
        mode = value
        prefs(c).edit().putString(KEY_HOLIDAY_MODE, value.prefValue).apply()
        ActiveHolidayState.refresh()
    }

    fun resolve(now: LocalDateTime = LocalDateTime.now()): HolidayKind = resolve(mode, now)

    fun resolve(mode: HolidayMode, now: LocalDateTime = LocalDateTime.now()): HolidayKind = when (mode) {
        HolidayMode.AUTO -> HolidaySchedule.holidayForLocalTime(now)
        HolidayMode.WINTER -> HolidayKind.WINTER
        HolidayMode.HALLOWEEN -> HolidayKind.HALLOWEEN
        HolidayMode.OFF -> HolidayKind.NONE
    }
}

/**
 * Shared Compose snapshot holder updated by a single root boundary scheduler/lifecycle listener
 * so avatar hats and overlays observe seasonal changes with zero extra timers per widget.
 */
object ActiveHolidayState {
    var current by mutableStateOf(HolidayEventPref.resolve())
        internal set

    fun refresh(now: LocalDateTime = LocalDateTime.now()) {
        current = HolidayEventPref.resolve(now)
    }
}
