package app.scratchnotes.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class RelativeTimeTest {
    private val now = 2_000_000_000_000L

    @Test fun `less than one minute is just now`() {
        assertEquals("just now", relativeTime(now, now))
        assertEquals("just now", relativeTime(now - 59_999, now))
    }

    @Test fun `minutes begin at one minute and end before one hour`() {
        assertEquals("1m ago", relativeTime(now - 60_000, now))
        assertEquals("59m ago", relativeTime(now - 3_599_999, now))
    }

    @Test fun `hours begin at one hour and end before one day`() {
        assertEquals("1h ago", relativeTime(now - 3_600_000, now))
        assertEquals("23h ago", relativeTime(now - 86_399_999, now))
    }

    @Test fun `days begin at one day and end before seven days`() {
        assertEquals("1d ago", relativeTime(now - 86_400_000, now))
        assertEquals("6d ago", relativeTime(now - 604_799_999, now))
    }

    @Test fun `future timestamps read just now`() {
        assertEquals("just now", relativeTime(now + 3_600_000, now))
        assertEquals("just now", relativeTime(now + 30L * 86_400_000, now))
    }

    @Test fun `older dates include the year only when it differs from now's year`() {
        val zone = java.time.ZoneId.systemDefault()
        fun millis(y: Int, m: Int, d: Int) =
            java.time.LocalDate.of(y, m, d).atStartOfDay(zone).toInstant().toEpochMilli()
        val nowMillis = millis(2026, 6, 15)
        assertEquals("Jan 10", relativeTime(millis(2026, 1, 10), nowMillis))
        assertEquals("Dec 31, 2024", relativeTime(millis(2024, 12, 31), nowMillis))
    }
}
