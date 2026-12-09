package app.scratchnotes

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class EditorFlowTest {

    // Grant notifications up front: the runtime permission dialog pauses MainActivity
    // at launch, which hides the compose hierarchy from the test rule.
    @get:Rule(order = 0)
    val permissionRule: androidx.test.rule.GrantPermissionRule =
        androidx.test.rule.GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    private val editor get() = composeTestRule.onNode(hasSetTextAction())

    @Before
    fun clearPersistentDraft() {
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        // The persisted draft restores asynchronously, so a single clearance can
        // race with the restore and leave stale text (which then breaks
        // line-start transforms like "- " → checkbox). Clear until it stays empty.
        composeTestRule.waitUntil(5_000) {
            editor.performTextClearance()
            composeTestRule.waitForIdle()
            val node = composeTestRule.onNode(hasSetTextAction()).fetchSemanticsNode()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text.isNullOrEmpty()
        }
    }

    @Test
    fun editorIsFocusedOnLaunch() {
        composeTestRule.onNodeWithText("Start typing…").assertExists()
        editor.assertIsFocused()
    }

    @Test
    fun typingUpdatesEditorText() {
        editor.performTextInput("typed in UI test")
        editor.assertTextContains("typed in UI test")
    }

    @Test
    fun dashSpaceAtLineStartCreatesChecklistItem() {
        editor.performTextInput("- ")
        editor.assertTextContains("☐ ")
    }

    @Test
    fun enterAfterChecklistItemContinuesChecklist() {
        // Type "- " first so the incremental dash-space transform fires, then the item.
        editor.performTextInput("- ")
        editor.performTextInput("item")
        editor.performTextInput("\n")
        editor.assertTextContains("☐ item\n☐ ")
    }

    @Test
    fun enterOnEmptyChecklistItemExitsChecklist() {
        editor.performTextInput("- ")
        editor.performTextInput("item")
        editor.performTextInput("\n")
        editor.performTextInput("\n")
        editor.assertTextContains("☐ item\n")
        // An empty checklist line is removed rather than producing a third checkbox.
        editor.assertTextContains("☐ item\n", substring = false)
    }

    @Test
    fun saveNavigatesToNotesAndShowsSavedBody() {
        val marker = uniqueMarker("save")
        editor.performTextInput(marker)
        composeTestRule.onNodeWithText("Save").performClick()

        composeTestRule.onNodeWithText("Search notes and tags…").assertExists()
        waitForText(marker)
    }

    @Test
    fun draftSurvivesActivityRecreation() {
        val marker = uniqueMarker("draft")
        editor.performTextInput(marker)

        // Editor autosave is debounced by 400 ms. Polling by time avoids making
        // Compose/Espresso idling wait on unrelated, long-lived Room flows.
        val autosaveDeadline = System.currentTimeMillis() + 700
        composeTestRule.waitUntil(5_000) { System.currentTimeMillis() >= autosaveDeadline }
        composeTestRule.activityRule.scenario.recreate()

        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText(marker, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        editor.assertTextContains(marker)
    }

    @Test
    fun pinnedDraftCanBeSaved() {
        val marker = uniqueMarker("pinned")
        editor.performTextInput(marker)
        composeTestRule.onNodeWithContentDescription("Pin").performClick()
        composeTestRule.onNodeWithText("Save").performClick()

        waitForText(marker)
        composeTestRule.onNodeWithContentDescription("Pinned").assertExists()
    }

    private fun waitForText(text: String) {
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodesWithText(text, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun uniqueMarker(label: String) = "uitest-$label-${System.nanoTime()}"
}
