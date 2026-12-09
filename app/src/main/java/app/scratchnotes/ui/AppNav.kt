package app.scratchnotes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.scratchnotes.ScratchApp
import app.scratchnotes.ui.archive.ArchivedScreen
import app.scratchnotes.ui.editor.EditorScreen
import app.scratchnotes.ui.notes.NoteDetailScreen
import app.scratchnotes.ui.notes.NotesScreen
import app.scratchnotes.ui.settings.SettingsScreen
import app.scratchnotes.ui.tags.TagsScreen
import app.scratchnotes.ui.trash.TrashScreen
import app.scratchnotes.ui.upcoming.UpcomingScreen

@Composable
fun AppNav() {
    val nav = rememberNavController()
    val context = LocalContext.current

    // Notification taps → open the note the reminder was about.
    LaunchedEffect(Unit) {
        for (id in ScratchApp.from(context).openNoteQueue) {
            nav.navigate("note/$id") { launchSingleTop = true }
        }
    }

    NavHost(navController = nav, startDestination = "editor") {
        composable("editor") {
            EditorScreen(
                onOpenNotes = { nav.navigate("notes") { launchSingleTop = true } },
                onSaved = { nav.navigate("notes") { launchSingleTop = true } },
            )
        }
        composable("notes") {
            NotesScreen(
                tagId = null,
                tagName = null,
                onBack = { nav.popBackStack() },
                onOpenNote = { id -> nav.navigate("note/$id") },
                onOpenTags = { nav.navigate("tags") },
                onOpenSettings = { nav.navigate("settings") },
                onNewNote = { nav.popBackStack("editor", inclusive = false) },
                onOpenUpcoming = { nav.navigate("upcoming") },
                onOpenArchived = { nav.navigate("archived") },
                onOpenTrash = { nav.navigate("trash") },
            )
        }
        composable("archived") {
            ArchivedScreen(
                onBack = { nav.popBackStack() },
                onOpenNote = { id -> nav.navigate("note/$id") },
            )
        }
        composable("upcoming") {
            UpcomingScreen(
                onBack = { nav.popBackStack() },
                onOpenNote = { id -> nav.navigate("note/$id") },
            )
        }
        composable(
            "notes/tag/{tagId}/{tagName}",
            arguments = listOf(
                navArgument("tagId") { type = NavType.LongType },
                navArgument("tagName") { type = NavType.StringType },
            )
        ) { entry ->
            NotesScreen(
                tagId = entry.arguments!!.getLong("tagId"),
                tagName = entry.arguments!!.getString("tagName"),
                onBack = { nav.popBackStack() },
                onOpenNote = { id -> nav.navigate("note/$id") },
                onOpenTags = { nav.navigate("tags") },
            )
        }
        composable(
            "note/{id}",
            arguments = listOf(navArgument("id") { type = NavType.LongType })
        ) { entry ->
            NoteDetailScreen(
                noteId = entry.arguments!!.getLong("id"),
                onBack = { nav.popBackStack() },
                onOpenTag = { id, name -> nav.navigate("notes/tag/$id/$name") },
            )
        }
        composable("tags") {
            TagsScreen(
                onBack = { nav.popBackStack() },
                onOpenTag = { id, name -> nav.navigate("notes/tag/$id/$name") },
            )
        }
        composable("settings") {
            SettingsScreen(
                onBack = { nav.popBackStack() },
                onOpenTrash = { nav.navigate("trash") },
            )
        }
        composable("trash") {
            TrashScreen(onBack = { nav.popBackStack() })
        }
    }
}
