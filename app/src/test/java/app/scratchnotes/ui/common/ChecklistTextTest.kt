package app.scratchnotes.ui.common

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChecklistTextTest {

    @Test
    fun `typing dash space at start of empty text creates checklist marker`() {
        val old = value("-", 1)
        val new = value("- ", 2)

        assertEquals(value("☐ ", 2), ChecklistText.transform(old, new))
    }

    @Test
    fun `typing dash space at start of second line creates checklist marker`() {
        val old = value("first\n-", 7)
        val new = value("first\n- ", 8)

        assertEquals(value("first\n☐ ", 8), ChecklistText.transform(old, new))
    }

    @Test
    fun `typing dash space mid line does not transform`() {
        assertNull(ChecklistText.transform(value("text-", 5), value("text- ", 6)))
    }

    @Test
    fun `typing another character and space at line start does not transform`() {
        assertNull(ChecklistText.transform(value("x", 1), value("x ", 2)))
    }

    @Test
    fun `enter after unchecked item continues checklist`() {
        assertEquals(
            value("☐ item\n☐ ", 9),
            ChecklistText.transform(value("☐ item", 6), value("☐ item\n", 7)),
        )
    }

    @Test
    fun `enter after checked item continues with unchecked marker`() {
        assertEquals(
            value("☑ done\n☐ ", 9),
            ChecklistText.transform(value("☑ done", 6), value("☑ done\n", 7)),
        )
    }

    @Test
    fun `enter on empty checklist item exits list`() {
        assertEquals(
            value("", 0),
            ChecklistText.transform(value("☐ ", 2), value("☐ \n", 3)),
        )
    }

    @Test
    fun `enter on checklist item containing only whitespace exits list`() {
        assertEquals(
            value("", 0),
            ChecklistText.transform(value("☐  ", 3), value("☐  \n", 4)),
        )
    }

    @Test
    fun `pasting multiline text containing dash lines does not transform`() {
        val old = value("", 0)
        val new = value("first\n- second", 14)

        assertNull(ChecklistText.transform(old, new))
    }

    @Test
    fun `backspace over space after unchecked marker reverts to dash`() {
        val old = value("☐ x", 2)
        val new = value("☐x", 1)

        assertEquals(value("-x", 1), ChecklistText.transform(old, new))
    }

    @Test
    fun `backspace elsewhere does not transform`() {
        assertNull(ChecklistText.transform(value("☐ ax", 3), value("☐ x", 2)))
    }

    @Test
    fun `non collapsed selection does not transform`() {
        val old = value("-", 1)
        val new = TextFieldValue("- ", TextRange(0, 2))

        assertNull(ChecklistText.transform(old, new))
    }

    @Test
    fun `unchanged text does not transform`() {
        assertNull(ChecklistText.transform(value("same", 1), value("same", 2)))
    }

    @Test
    fun `tap on unchecked marker checks it and moves cursor to line end`() {
        assertEquals(
            value("☑ item", 6),
            ChecklistText.toggleOnTap(value("☐ item", 5), value("☐ item", 0)),
        )
    }

    @Test
    fun `tap just after checked marker unchecks it`() {
        assertEquals(
            value("☐ done", 6),
            ChecklistText.toggleOnTap(value("☑ done", 4), value("☑ done", 1)),
        )
    }

    @Test
    fun `tap beyond marker does not toggle`() {
        assertNull(ChecklistText.toggleOnTap(value("☐ item", 5), value("☐ item", 2)))
    }

    @Test
    fun `text change does not toggle`() {
        assertNull(ChecklistText.toggleOnTap(value("☐ item", 5), value("☐ items", 0)))
    }

    @Test
    fun `non collapsed selection does not toggle`() {
        assertNull(
            ChecklistText.toggleOnTap(
                value("☐ item", 5),
                TextFieldValue("☐ item", TextRange(0, 1)),
            ),
        )
    }

    @Test
    fun `unchanged selection does not toggle`() {
        assertNull(ChecklistText.toggleOnTap(value("☐ item", 0), value("☐ item", 0)))
    }

    @Test
    fun `marker without following space does not toggle`() {
        assertNull(ChecklistText.toggleOnTap(value("☐item", 4), value("☐item", 0)))
    }

    @Test
    fun `tap toggles only marker on second line and moves cursor to that line end`() {
        val text = "☐ first\n☐ second\nlast"

        assertEquals(
            value("☐ first\n☑ second\nlast", 16),
            ChecklistText.toggleOnTap(value(text, text.length), value(text, 8)),
        )
    }

    @Test
    fun `strike leaves unchecked line unchanged and unspanned`() {
        val transformed = ChecklistText.strike.filter(AnnotatedString("☐ todo"))

        assertEquals("☐ todo", transformed.text.text)
        assertTrue(transformed.text.spanStyles.isEmpty())
    }

    @Test
    fun `strike spans complete checked line`() {
        val transformed = ChecklistText.strike.filter(AnnotatedString("☑ done"))
        val span = transformed.text.spanStyles.single()

        assertEquals("☑ done", transformed.text.text)
        assertEquals(0, span.start)
        assertEquals(6, span.end)
        assertEquals(TextDecoration.LineThrough, span.item.textDecoration)
    }

    @Test
    fun `strike spans only checked lines with correct ranges in multiline text`() {
        val text = "☑ one\n☐ two\n☑ three"
        val transformed = ChecklistText.strike.filter(AnnotatedString(text))
        val spans = transformed.text.spanStyles

        assertEquals(text, transformed.text.text)
        assertEquals(2, spans.size)
        assertEquals(0, spans[0].start)
        assertEquals(5, spans[0].end)
        assertEquals(12, spans[1].start)
        assertEquals(19, spans[1].end)
        assertTrue(spans.all { it.item.textDecoration == TextDecoration.LineThrough })
    }

    @Test
    fun `strike handles empty text`() {
        val transformed = ChecklistText.strike.filter(AnnotatedString(""))

        assertEquals("", transformed.text.text)
        assertTrue(transformed.text.spanStyles.isEmpty())
    }

    @Test
    fun `fresh tap tracker reports no recent tap even at low uptime`() {
        assertFalse(ChecklistText.TapTracker().tappedRecently())
    }

    @Test
    fun `tap tracker reports a recorded tap as recent`() {
        val tracker = ChecklistText.TapTracker()

        tracker.recordTap()

        assertTrue(tracker.tappedRecently())
    }

    @Test
    fun `tap tracker expires recorded tap after five hundred milliseconds`() {
        val tracker = ChecklistText.TapTracker()
        tracker.recordTap()

        ShadowSystemClock.advanceBy(Duration.ofMillis(600))

        assertFalse(tracker.tappedRecently())
    }

    private fun value(text: String, cursor: Int) = TextFieldValue(text, TextRange(cursor))
}
