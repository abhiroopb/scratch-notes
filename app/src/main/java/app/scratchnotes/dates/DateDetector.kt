package app.scratchnotes.dates

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

data class DetectedDate(
    val utcMillis: Long,
    val allDay: Boolean,
    val display: String,
)

/**
 * Deterministic, on-device natural-language date detection for common phrases:
 * today / tonight / tomorrow, weekday names, "jul 14", "14 july", 7/14,
 * 2026-07-14, plus optional times ("3pm", "at 3", "15:30"). Returns the first
 * future match. No network, no ML model.
 */
object DateDetector {

    private val monthNames = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
        "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
    )

    private val timeRegex = Regex(
        """\b(?:at\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b|\b(\d{1,2}):(\d{2})\b""",
        RegexOption.IGNORE_CASE
    )
    private val relativeRegex = Regex("""\b(today|tonight|tomorrow)\b""", RegexOption.IGNORE_CASE)
    private val weekdayRegex = Regex(
        """\b(?:(next|this)\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun)\b""",
        RegexOption.IGNORE_CASE
    )
    private val monthDayRegex = Regex(
        """\b(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t|tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\s+(\d{1,2})(?:st|nd|rd|th)?\b|\b(\d{1,2})(?:st|nd|rd|th)?\s+(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t|tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val numericDateRegex = Regex("""\b(\d{4})-(\d{2})-(\d{2})\b|\b(\d{1,2})/(\d{1,2})(?:/(\d{2,4}))?\b""")

    fun detect(text: String, zone: ZoneId = ZoneId.systemDefault(), now: LocalDateTime = LocalDateTime.now()): DetectedDate? {
        if (text.isBlank()) return null
        val candidate = detectCandidates(text, now)
            .sortedWith(compareBy<DateCandidate> { it.position }.thenBy { it.order })
            .firstOrNull {
                !it.local.isBefore(now.minusMinutes(1)) || (it.allDay && it.local.toLocalDate() == now.toLocalDate())
            } ?: return null
        val date = candidate.local.toLocalDate()
        val time = if (candidate.allDay) null else candidate.local.toLocalTime()
        val allDay = candidate.allDay
        val local = candidate.local
        val millis = local.atZone(zone).toInstant().toEpochMilli()
        return DetectedDate(utcMillis = millis, allDay = allDay, display = format(date, time, now))
    }

    fun format(millis: Long, allDay: Boolean, zone: ZoneId = ZoneId.systemDefault()): String {
        val zdt = java.time.Instant.ofEpochMilli(millis).atZone(zone)
        return format(zdt.toLocalDate(), if (allDay) null else zdt.toLocalTime(), LocalDateTime.now(zone))
    }

    private fun format(date: LocalDate, time: LocalTime?, now: LocalDateTime): String {
        val today = now.toLocalDate()
        val dayPart = when (date) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> {
                val dow = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                val month = date.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                if (date.year == today.year) "$dow, $month ${date.dayOfMonth}"
                else "$dow, $month ${date.dayOfMonth} ${date.year}"
            }
        }
        if (time == null) return dayPart
        val h = if (time.hour % 12 == 0) 12 else time.hour % 12
        val ampm = if (time.hour < 12) "AM" else "PM"
        val m = if (time.minute == 0) "" else ":%02d".format(time.minute)
        return "$dayPart $h$m $ampm"
    }

    private data class DateCandidate(
        val position: Int,
        val order: Int,
        val local: LocalDateTime,
        val allDay: Boolean,
    )

    private data class TimeMatch(val range: IntRange, val time: LocalTime)

    private fun detectCandidates(text: String, now: LocalDateTime): List<DateCandidate> {
        val today = now.toLocalDate()
        val times = timeRegex.findAll(text)
            .mapNotNull { m -> parseTime(m)?.let { TimeMatch(m.range, it) } }
            .toList()
        val pairedTimeRanges = mutableSetOf<IntRange>()
        val candidates = mutableListOf<DateCandidate>()
        var order = 0

        // A time only applies to a date phrase it is textually adjacent to
        // ("friday at 3pm", "3pm tomorrow"), so one note mentioning several
        // dates never smears a single time across all of them.
        fun pairedTime(dateRange: IntRange): LocalTime? {
            val t = times.firstOrNull { isAdjacent(text, it.range, dateRange) } ?: return null
            pairedTimeRanges += t.range
            return t.time
        }

        fun add(range: IntRange, date: LocalDate, fallback: LocalTime? = null) {
            val time = pairedTime(range) ?: fallback
            candidates += DateCandidate(range.first, order++, LocalDateTime.of(date, time ?: LocalTime.MIDNIGHT), time == null)
        }

        relativeRegex.findAll(text).forEach {
            val word = it.value.lowercase(Locale.ROOT)
            val date = if (word == "tomorrow") today.plusDays(1) else today
            add(it.range, date, if (word == "tonight") LocalTime.of(20, 0) else null)
        }

        numericDateRegex.findAll(text).forEach { m ->
            val date = try {
                if (m.groupValues[1].isNotEmpty()) {
                    LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                } else {
                    val mm = m.groupValues[4].toInt()
                    val dd = m.groupValues[5].toInt()
                    if (mm !in 1..12 || dd !in 1..31) return@forEach
                    val yy = m.groupValues[6].takeIf { it.isNotEmpty() }?.toInt()
                        ?.let { if (it < 100) 2000 + it else it }
                    var d = LocalDate.of(yy ?: today.year, mm, dd)
                    if (yy == null && d.isBefore(today)) d = d.plusYears(1)
                    d
                }
            } catch (e: Exception) { null }
            date?.let { add(m.range, it) }
        }

        monthDayRegex.findAll(text).forEach { m ->
            val monthStr = (m.groupValues[1].ifEmpty { m.groupValues[4] }).take(3).lowercase(Locale.ROOT)
            val dayStr = m.groupValues[2].ifEmpty { m.groupValues[3] }
            val month = monthNames[monthStr] ?: return@forEach
            val day = dayStr.toIntOrNull() ?: return@forEach
            val date = try {
                var d = LocalDate.of(today.year, month, day)
                if (d.isBefore(today)) d = d.plusYears(1)
                d
            } catch (e: Exception) { null }
            date?.let { add(m.range, it) }
        }

        weekdayRegex.findAll(text).forEach { m ->
            val target = parseWeekday(m.groupValues[2]) ?: return@forEach
            val qualifier = m.groupValues[1].lowercase(Locale.ROOT)
            var d = today
            do { d = d.plusDays(1) } while (d.dayOfWeek != target)
            if (qualifier == "next") d = d.plusDays(7)
            add(m.range, d)
        }

        // A bare time ("at 3pm") implies today (or tomorrow if passed) — but
        // only when it wasn't already paired with an explicit date phrase.
        times.forEach { t ->
            if (t.range in pairedTimeRanges) return@forEach
            val date = if (LocalDateTime.of(today, t.time).isAfter(now)) today else today.plusDays(1)
            candidates += DateCandidate(t.range.first, order++, LocalDateTime.of(date, t.time), false)
        }

        return candidates
    }

    /** Text allowed between a date phrase and its time: whitespace/commas plus an optional at/on/@. */
    private val connectorRegex = Regex("""[\s,]*(?:at|on|@)?[\s,]*""", RegexOption.IGNORE_CASE)

    private fun isAdjacent(text: String, timeRange: IntRange, dateRange: IntRange): Boolean {
        val between = when {
            timeRange.first > dateRange.last -> text.substring(dateRange.last + 1, timeRange.first)
            timeRange.last < dateRange.first -> text.substring(timeRange.last + 1, dateRange.first)
            else -> return false
        }
        return connectorRegex.matches(between)
    }

    private fun parseTime(m: MatchResult): LocalTime? {
        return try {
            if (m.groupValues[1].isNotEmpty()) {
                var h = m.groupValues[1].toInt()
                val min = m.groupValues[2].toIntOrNull() ?: 0
                val pm = m.groupValues[3].lowercase(Locale.ROOT) == "pm"
                if (h !in 1..12) return null
                if (pm && h != 12) h += 12
                if (!pm && h == 12) h = 0
                LocalTime.of(h, min)
            } else {
                val h = m.groupValues[4].toInt()
                val min = m.groupValues[5].toInt()
                if (h !in 0..23 || min !in 0..59) return null
                LocalTime.of(h, min)
            }
        } catch (e: Exception) { null }
    }

    private fun parseWeekday(s: String): DayOfWeek? = when (s.take(3).lowercase(Locale.ROOT)) {
        "mon" -> DayOfWeek.MONDAY
        "tue" -> DayOfWeek.TUESDAY
        "wed" -> DayOfWeek.WEDNESDAY
        "thu" -> DayOfWeek.THURSDAY
        "fri" -> DayOfWeek.FRIDAY
        "sat" -> DayOfWeek.SATURDAY
        "sun" -> DayOfWeek.SUNDAY
        else -> null
    }
}
