package app.scratchnotes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class NotesRepositoryCompanionTest {
    @Test fun `timed event stays live until end of its local day`() {
        val zone = ZoneId.of("Asia/Tokyo")
        val atUtc = LocalDate.of(2026, 7, 15).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val end = LocalDate.of(2026, 7, 16).atStartOfDay(zone).toInstant().toEpochMilli()

        // A 9 AM event is still "upcoming" later that afternoon…
        assertFalse(NotesRepository.eventExpired(atUtc, allDay = false, zone = zone.id, now = atUtc + 1))
        assertFalse(NotesRepository.eventExpired(atUtc, allDay = false, zone = zone.id, now = end - 1))
        // …and only expires once the day is over.
        assertTrue(NotesRepository.eventExpired(atUtc, allDay = false, zone = zone.id, now = end))
    }

    @Test fun `all-day event expires only at end of local day`() {
        val zone = ZoneId.of("Asia/Tokyo")
        val atUtc = LocalDate.of(2026, 7, 15).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = LocalDate.of(2026, 7, 16).atStartOfDay(zone).toInstant().toEpochMilli()

        assertFalse(NotesRepository.eventExpired(atUtc, true, zone.id, end - 1))
        assertTrue(NotesRepository.eventExpired(atUtc, true, zone.id, end))
    }

    @Test fun `same all-day instant can expire differently across zones`() {
        val atUtc = Instant.parse("2026-07-15T00:00:00Z").toEpochMilli()
        val now = Instant.parse("2026-07-15T10:00:00Z").toEpochMilli()

        assertFalse(NotesRepository.eventExpired(atUtc, true, "Asia/Tokyo", now))
        assertTrue(NotesRepository.eventExpired(atUtc, true, "America/Los_Angeles", now))
    }

    @Test fun `invalid event zone falls back without throwing`() {
        val atUtc = Instant.parse("2026-07-15T00:00:00Z").toEpochMilli()
        val now = Instant.parse("2026-07-17T00:00:00Z").toEpochMilli()

        assertTrue(NotesRepository.eventExpired(atUtc, true, "not-a-zone", now))
    }

    @Test fun `fallback title uses first non-empty trimmed line`() {
        assertEquals("First title", NotesRepository.fallbackTitle("\n  \n  First title  \nSecond"))
    }

    @Test fun `fallback title strips checkbox markers`() {
        assertEquals("Unchecked item", NotesRepository.fallbackTitle(" ☐  Unchecked item"))
        assertEquals("Checked item", NotesRepository.fallbackTitle("☑ Checked item"))
    }

    @Test fun `fallback title truncates to sixty characters`() {
        val body = "a".repeat(70)
        assertEquals("a".repeat(60), NotesRepository.fallbackTitle(body))
    }

    @Test fun `fallback title is untitled when body is blank`() {
        assertEquals("Untitled", NotesRepository.fallbackTitle(" \n\t\n"))
    }

    @Test fun `normalize tag removes hash lowercases and hyphenates whitespace`() {
        assertEquals("project-notes", NotesRepository.normalizeTag("  #Project   Notes  "))
    }

    @Test fun `normalize tag removes punctuation and emoji but preserves allowed unicode`() {
        assertEquals("café東京_2026-plan", NotesRepository.normalizeTag("#Café,東京_2026-plan! 🚀"))
    }

    @Test fun `normalize tag caps output at thirty characters`() {
        assertEquals("x".repeat(30), NotesRepository.normalizeTag("x".repeat(40)))
    }

    @Test fun `normalize tag returns null when nothing remains`() {
        assertNull(NotesRepository.normalizeTag(" #!? 🚀 "))
    }
}
