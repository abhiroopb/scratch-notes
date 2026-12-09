package app.scratchnotes.ui.common

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import app.scratchnotes.ui.theme.Faint

/**
 * Markdown-style checklist behavior for plain-text editors:
 *  - typing "- " at the start of a line turns it into "☐ "
 *  - backspacing over the space right after an auto-inserted "☐ " reverts to "-"
 *  - Enter after a checklist line starts the next line with "☐ "
 *  - Enter on an empty checklist line removes the marker (exits the list)
 *  - tapping a "☐"/"☑" marker toggles it (requires a real tap — see [TapTracker])
 *  - completed ("☑") lines render with a strikethrough
 */
object ChecklistText {

    /**
     * Records recent tap-ups on the text field so a selection change can be
     * attributed to an actual finger tap rather than arrow keys, cursor-handle
     * drags, or programmatic selection moves.
     */
    class TapTracker {
        // -1 = never tapped, so a fresh tracker never reports a recent tap
        // (uptimeMillis starts near 0 after boot, which would fool a 0L default).
        private var lastTapUpAt = -1L
        fun recordTap() {
            lastTapUpAt = SystemClock.uptimeMillis()
        }

        fun tappedRecently(): Boolean =
            lastTapUpAt >= 0 && SystemClock.uptimeMillis() - lastTapUpAt < 500
    }

    /** Returns the transformed value, or null when no shorthand applies. */
    fun transform(old: TextFieldValue, new: TextFieldValue): TextFieldValue? {
        if (!new.selection.collapsed) return null
        val oldT = old.text
        val newT = new.text
        if (oldT == newT) return null
        val cursor = new.selection.start
        val inserted = insertedBeforeCursor(oldT, newT, cursor)

        // "- " completed at line start → checkbox. Diff-based, so it also works
        // when the IME commits several characters at once (glide, autocorrect).
        if (!inserted.isNullOrEmpty() && newT.getOrNull(cursor - 1) == ' ') {
            val lineStart = lineStartOf(newT, cursor - 1)
            if (cursor - lineStart == 2 && newT[lineStart] == '-') {
                val t = newT.substring(0, lineStart) + "☐ " + newT.substring(cursor)
                return TextFieldValue(t, TextRange(lineStart + 2))
            }
        }

        // Enter after a checklist line → continue the list (or exit when empty).
        // Requires the edit to be exactly one inserted newline, so pasting
        // multi-line text never sprouts unexpected checkboxes.
        if (inserted == "\n") {
            val prevLineStart = lineStartOf(newT, cursor - 1)
            val prevLine = newT.substring(prevLineStart, cursor - 1)
            if (prevLine.startsWith("☐ ") || prevLine.startsWith("☑ ")) {
                return if (prevLine.length <= 2 || prevLine.substring(2).isBlank()) {
                    // Empty item: drop the marker and the newline — exit the list.
                    val t = newT.substring(0, prevLineStart) + newT.substring(cursor)
                    TextFieldValue(t, TextRange(prevLineStart))
                } else {
                    val t = newT.substring(0, cursor) + "☐ " + newT.substring(cursor)
                    TextFieldValue(t, TextRange(cursor + 2))
                }
            }
        }

        // Backspace over the space after "☐ " → back to "-".
        if (deletedOneAt(oldT, newT, cursor)) {
            val lineStart = lineStartOf(newT, cursor)
            if (cursor == lineStart + 1 && newT.getOrNull(lineStart) == '☐' &&
                oldT.getOrNull(lineStart) == '☐' && oldT.getOrNull(lineStart + 1) == ' '
            ) {
                val t = newT.substring(0, lineStart) + "-" + newT.substring(lineStart + 1)
                return TextFieldValue(t, TextRange(lineStart + 1))
            }
        }
        return null
    }

    /**
     * Tap on a "☐"/"☑" marker (a selection-only change landing on the marker
     * character) toggles it. Callers must gate this behind
     * [TapTracker.tappedRecently] so keyboard navigation and cursor-handle
     * drags never toggle. Returns null when the change isn't such a tap.
     */
    fun toggleOnTap(old: TextFieldValue, new: TextFieldValue): TextFieldValue? {
        if (new.text != old.text) return null
        if (!new.selection.collapsed || new.selection == old.selection) return null
        val t = new.text
        val pos = new.selection.start
        val lineStart = lineStartOf(t, pos)
        if (pos > lineStart + 1) return null
        val marker = t.getOrNull(lineStart) ?: return null
        if (marker != '☐' && marker != '☑') return null
        if (t.getOrNull(lineStart + 1) != ' ') return null
        val toggled = if (marker == '☐') '☑' else '☐'
        val nt = t.substring(0, lineStart) + toggled + t.substring(lineStart + 1)
        val lineEnd = t.indexOf('\n', lineStart).let { if (it < 0) t.length else it }
        return TextFieldValue(nt, TextRange(lineEnd))
    }

    /** Renders completed ("☑ ") lines with a dim strikethrough. Text is unchanged. */
    val strike = VisualTransformation { text ->
        val s = text.text
        val spans = mutableListOf<AnnotatedString.Range<SpanStyle>>()
        var i = 0
        while (i <= s.length) {
            val end = s.indexOf('\n', i).let { if (it < 0) s.length else it }
            if (s.startsWith("☑ ", i)) {
                spans += AnnotatedString.Range(
                    SpanStyle(textDecoration = TextDecoration.LineThrough, color = Faint),
                    i, end,
                )
            }
            if (end == s.length) break
            i = end + 1
        }
        TransformedText(AnnotatedString(s, spans), OffsetMapping.Identity)
    }

    /** The text inserted immediately before the cursor, or null if the edit wasn't a pure insertion there. */
    private fun insertedBeforeCursor(oldT: String, newT: String, cursor: Int): String? {
        val d = newT.length - oldT.length
        if (d <= 0) return null
        val start = cursor - d
        if (start < 0 || cursor > newT.length) return null
        if (!newT.regionMatches(0, oldT, 0, start)) return null
        if (!newT.regionMatches(cursor, oldT, start, oldT.length - start)) return null
        return newT.substring(start, cursor)
    }

    /** True when the edit deleted exactly one character at the cursor position. */
    private fun deletedOneAt(oldT: String, newT: String, cursor: Int): Boolean {
        if (newT.length != oldT.length - 1) return false
        if (cursor > newT.length) return false
        return oldT.regionMatches(0, newT, 0, cursor) &&
            oldT.regionMatches(cursor + 1, newT, cursor, newT.length - cursor)
    }

    private fun lineStartOf(text: String, index: Int): Int {
        val i = text.lastIndexOf('\n', (index - 1).coerceAtLeast(0))
        return if (i < 0) 0 else i + 1
    }
}

/**
 * Observes (without consuming) pointer events on a text field, recording
 * genuine tap-ups in [tracker]. Drags past touch slop don't count as taps.
 */
fun Modifier.observeChecklistTaps(tracker: ChecklistText.TapTracker): Modifier =
    pointerInput(tracker) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var isTap = true
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                    isTap = false
                }
                if (!change.pressed) {
                    if (isTap) tracker.recordTap()
                    break
                }
            }
        }
    }
