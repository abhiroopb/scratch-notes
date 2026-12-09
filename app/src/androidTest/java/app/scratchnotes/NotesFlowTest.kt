package app.scratchnotes

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class NotesFlowTest {

    // Grant notifications up front: the runtime permission dialog pauses MainActivity
    // at launch, which hides the compose hierarchy from the test rule.
    @get:Rule(order = 0)
    val permissionRule: androidx.test.rule.GrantPermissionRule =
        androidx.test.rule.GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun clearPersistentDraft() {
        waitForEditor()
        composeTestRule.onNode(hasSetTextAction()).performTextClearance()
    }

    @Test
    fun hamburgerOpensNotes() {
        composeTestRule.onNodeWithContentDescription("Notes").performClick()
        composeTestRule.onNodeWithText("Search notes and tags…").assertExists()
    }

    @Test
    fun searchShowsMatchingNoteAndHidesOtherNote() {
        val markerA = uniqueMarker("search-a")
        val markerB = uniqueMarker("search-b")
        saveCurrentEditor(markerA)
        composeTestRule.onNodeWithContentDescription("New note").performClick()
        waitForEditor()
        saveCurrentEditor(markerB)

        val search = composeTestRule.onNode(hasSetTextAction())
        search.performTextInput(markerA)
        waitForText(markerA)
        // The list is backed by a Flow query, so filtering is asynchronous —
        // wait for note B to drop out instead of asserting immediately.
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText(markerB, substring = true)
                .fetchSemanticsNodes().isEmpty()
        }
        composeTestRule.onNodeWithText(markerB, substring = true).assertDoesNotExist()
    }

    @Test
    fun detailEditIsAutosavedAndShownInList() {
        val marker = uniqueMarker("edit")
        val suffix = " updated"
        saveCurrentEditor(marker)
        openCard(marker)

        val body = composeTestRule.onNode(hasSetTextAction())
        body.performTextInput(suffix)
        val autosaveDeadline = System.currentTimeMillis() + 700
        composeTestRule.waitUntil(5_000) { System.currentTimeMillis() >= autosaveDeadline }
        composeTestRule.onNodeWithContentDescription("Back").performClick()

        waitForText(marker + suffix)
    }

    @Test
    fun newNoteReturnsToEmptyEditor() {
        composeTestRule.onNodeWithContentDescription("Notes").performClick()
        composeTestRule.onNodeWithContentDescription("New note").performClick()

        waitForEditor()
        composeTestRule.onNodeWithText("Start typing…").assertExists()
    }

    @Test
    fun settingsOpensFromDrawerAndBackReturnsToNotes() {
        composeTestRule.onNodeWithContentDescription("Notes").performClick()
        composeTestRule.onNodeWithContentDescription("Menu").performClick()
        waitForText("Settings")
        composeTestRule.onNodeWithText("Settings").performClick()
        waitForText("GEMINI")

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.onNodeWithText("Search notes and tags…").assertExists()
    }

    @Test
    fun trashedNoteDisappearsFromNotesAndAppearsInTrash() {
        val marker = uniqueMarker("trash")
        saveCurrentEditor(marker)
        openCard(marker)

        // The auto-generated (fallback) title is the first body line — the marker —
        // so the Trash screen, which renders titles, will show it directly.
        composeTestRule.onNodeWithContentDescription("Move to trash").performClick()
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText(marker, substring = true)
                .fetchSemanticsNodes().isEmpty()
        }

        composeTestRule.onNodeWithContentDescription("Menu").performClick()
        waitForText("Trash")
        composeTestRule.onNodeWithText("Trash").performClick()
        waitForText(marker)
    }

    @Test
    fun longPressArchivesNoteAndItAppearsInArchived() {
        val marker = uniqueMarker("archive")
        saveCurrentEditor(marker)

        // Long-press enters selection mode, then the header archive action fires.
        composeTestRule.onNode(
            hasText(marker, substring = true) and hasClickAction()
        ).performTouchInput { longClick() }
        waitForText("1 selected")
        composeTestRule.onNodeWithContentDescription("Archive selected").performClick()
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText(marker, substring = true)
                .fetchSemanticsNodes().isEmpty()
        }

        composeTestRule.onNodeWithContentDescription("Menu").performClick()
        waitForText("Archived")
        composeTestRule.onNodeWithText("Archived").performClick()
        waitForText(marker)

        // Unarchive via the multi-select header brings it back home.
        composeTestRule.onNode(
            hasText(marker, substring = true) and hasClickAction()
        ).performTouchInput { longClick() }
        waitForText("1 selected")
        composeTestRule.onNodeWithContentDescription("Unarchive selected").performClick()
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText(marker, substring = true)
                .fetchSemanticsNodes().isEmpty()
        }
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        waitForText(marker)
    }

    private fun saveCurrentEditor(body: String) {
        composeTestRule.onNode(hasSetTextAction()).performTextInput(body)
        composeTestRule.onNodeWithText("Save").performClick()
        // Placeholder can land in the unmerged tree while the search field holds
        // focus, so wait on the unmerged tree instead of a strict assertExists.
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText("Search notes and tags…", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        waitForText(body)
    }

    private fun openCard(marker: String) {
        composeTestRule.onNode(
            hasText(marker, substring = true) and hasClickAction()
        ).performClick()
        waitForText(marker)
    }

    private fun waitForEditor() {
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText(text, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun uniqueMarker(label: String) = "uitest-$label-${System.nanoTime()}"
}
