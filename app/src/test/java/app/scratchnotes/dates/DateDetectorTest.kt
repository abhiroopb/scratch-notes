package app.scratchnotes.dates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

class DateDetectorTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private val now = LocalDateTime.of(2026, 7, 15, 10, 0)

    private fun expected(date: LocalDate, time: LocalTime = LocalTime.MIDNIGHT): Long =
        LocalDateTime.of(date, time).atZone(zone).toInstant().toEpochMilli()

    private fun assertDetected(
        text: String,
        date: LocalDate,
        time: LocalTime = LocalTime.MIDNIGHT,
        allDay: Boolean = time == LocalTime.MIDNIGHT,
    ) {
        val result = DateDetector.detect(text, zone, now)!!
        assertEquals(expected(date, time), result.utcMillis)
        assertEquals(allDay, result.allDay)
    }

    @Test fun `today is detected as an all-day date`() {
        assertDetected("finish this today", LocalDate.of(2026, 7, 15))
    }

    @Test fun `tonight defaults to eight PM`() {
        assertDetected("finish this tonight", LocalDate.of(2026, 7, 15), LocalTime.of(20, 0), false)
    }

    @Test fun `tomorrow is detected as an all-day date`() {
        assertDetected("finish this tomorrow", LocalDate.of(2026, 7, 16))
    }

    @Test fun `full and abbreviated weekday names select the upcoming weekday`() {
        assertDetected("finish this friday", LocalDate.of(2026, 7, 17))
        assertDetected("finish this fri", LocalDate.of(2026, 7, 17))
    }

    @Test fun `next weekday skips a week while this weekday does not`() {
        assertDetected("next friday", LocalDate.of(2026, 7, 24))
        assertDetected("this friday", LocalDate.of(2026, 7, 17))
    }

    @Test fun `month day is accepted in both orders and with ordinals`() {
        val nextYear = LocalDate.of(2027, 7, 14)
        assertDetected("jul 14", nextYear)
        assertDetected("july 14th", nextYear)
        assertDetected("14 july", nextYear)
    }

    @Test fun `past month day rolls to next year`() {
        assertDetected("remind me jul 1", LocalDate.of(2027, 7, 1))
    }

    @Test fun `ISO and slash numeric dates are detected`() {
        val date = LocalDate.of(2026, 7, 20)
        assertDetected("2026-07-20", date)
        assertDetected("7/20", date)
        assertDetected("7/20/26", date)
        assertDetected("7/20/2026", date)
    }

    @Test fun `invalid numeric date is ignored`() {
        assertNull(DateDetector.detect("meet on 13/45", zone, now))
    }

    @Test fun `past numeric date without year rolls to next year`() {
        assertDetected("meet on 7/1", LocalDate.of(2027, 7, 1))
    }

    @Test fun `future and passed bare times imply today and tomorrow`() {
        assertDetected("at 3pm", LocalDate.of(2026, 7, 15), LocalTime.of(15, 0), false)
        assertDetected("at 9am", LocalDate.of(2026, 7, 16), LocalTime.of(9, 0), false)
    }

    @Test fun `twelve hour times support minutes and noon boundaries`() {
        assertDetected("3:30pm", LocalDate.of(2026, 7, 15), LocalTime.of(15, 30), false)
        assertDetected("12am", LocalDate.of(2026, 7, 16), LocalTime.MIDNIGHT, false)
        assertDetected("12pm", LocalDate.of(2026, 7, 15), LocalTime.NOON, false)
    }

    @Test fun `twenty four hour time is detected`() {
        assertDetected("at 15:30", LocalDate.of(2026, 7, 15), LocalTime.of(15, 30), false)
    }

    @Test fun `explicit time makes a dated result timed`() {
        assertDetected("tomorrow at 3pm", LocalDate.of(2026, 7, 16), LocalTime.of(15, 0), false)
        assertTrue(DateDetector.detect("tomorrow", zone, now)!!.allDay)
    }

    @Test fun `a time applies only to the adjacent date phrase`() {
        // 3pm belongs to friday; the earlier "today" must stay all-day.
        assertDetected("gym today, call bob friday at 3pm", LocalDate.of(2026, 7, 15))
    }

    @Test fun `a time immediately before a date is paired with it`() {
        assertDetected("3pm friday", LocalDate.of(2026, 7, 17), LocalTime.of(15, 0), false)
    }

    @Test fun `a time connected with on is paired with the date`() {
        assertDetected("at 3pm on friday", LocalDate.of(2026, 7, 17), LocalTime.of(15, 0), false)
    }

    @Test fun `a paired time does not also imply a bare-time today candidate`() {
        assertDetected("at 3pm tomorrow", LocalDate.of(2026, 7, 16), LocalTime.of(15, 0), false)
    }

    @Test fun `tonight keeps its default while other dates stay all-day`() {
        assertDetected("pack tonight, fly friday", LocalDate.of(2026, 7, 15), LocalTime.of(20, 0), false)
        assertDetected("fly friday, pack tonight", LocalDate.of(2026, 7, 17))
    }

    @Test fun `earliest positioned date candidate wins`() {
        assertDetected("tomorrow, or friday if needed", LocalDate.of(2026, 7, 16))
        assertDetected("friday, not tomorrow", LocalDate.of(2026, 7, 17))
    }

    @Test fun `blank and dateless text return null`() {
        assertNull(DateDetector.detect("   ", zone, now))
        assertNull(DateDetector.detect("buy milk", zone, now))
        assertNull(DateDetector.detect("yesterday", zone, now))
    }

    @Test fun `format uses deterministic relative labels when based on real current date`() {
        val systemZone = ZoneId.systemDefault()
        val today = LocalDate.now()
        val todayMillis = today.atTime(15, 0).atZone(systemZone).toInstant().toEpochMilli()
        val tomorrowMillis = today.plusDays(1).atStartOfDay(systemZone).toInstant().toEpochMilli()

        assertEquals("Today 3 PM", DateDetector.format(todayMillis, false, systemZone))
        assertEquals("Tomorrow", DateDetector.format(tomorrowMillis, true, systemZone))
    }

    @Test fun `format resolves Today against the supplied zone not the system zone`() {
        // Etc/GMT-14 is UTC+14 — almost always a different calendar date from
        // the machine's system zone, so this catches a system-zone `now`.
        val ahead = ZoneId.of("Etc/GMT-14")
        val millis = LocalDate.now(ahead).atStartOfDay(ahead).toInstant().toEpochMilli()
        assertEquals("Today", DateDetector.format(millis, true, ahead))
    }

    @Test fun `format omits hour minutes and includes nonzero minutes`() {
        val future = LocalDate.now().plusYears(2).withMonth(7).withDayOfMonth(20)
        val onHour = future.atTime(15, 0).atZone(zone).toInstant().toEpochMilli()
        val withMinutes = future.atTime(15, 5).atZone(zone).toInstant().toEpochMilli()

        assertTrue(DateDetector.format(onHour, false, zone).endsWith(" 3 PM"))
        assertTrue(DateDetector.format(withMinutes, false, zone).endsWith(" 3:05 PM"))
    }

    @Test fun `format uses weekday month and year only outside current year`() {
        val realToday = LocalDate.now()
        val firstChoice = LocalDate.of(realToday.year, 3, 15)
        val currentYearDate = if (firstChoice in realToday..realToday.plusDays(1)) {
            LocalDate.of(realToday.year, 9, 15)
        } else {
            firstChoice
        }
        val otherYearDate = currentYearDate.plusYears(2)
        val currentMillis = currentYearDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val otherMillis = otherYearDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val currentPrefix = "${currentYearDate.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())}, " +
            "${currentYearDate.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${currentYearDate.dayOfMonth}"
        val otherPrefix = "${otherYearDate.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())}, " +
            "${otherYearDate.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${otherYearDate.dayOfMonth}"

        assertEquals(currentPrefix, DateDetector.format(currentMillis, true, zone))
        assertEquals("$otherPrefix ${otherYearDate.year}", DateDetector.format(otherMillis, true, zone))
        assertFalse(DateDetector.format(currentMillis, true, zone).endsWith(currentYearDate.year.toString()))
    }
}
