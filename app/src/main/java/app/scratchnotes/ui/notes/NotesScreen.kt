// FlowRowOverflow is deprecated but its replacement (ContextualFlowRow) is also
// deprecated upstream; keep the working overflow until Compose ships a stable API.
@file:Suppress("DEPRECATION")

package app.scratchnotes.ui.notes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowOverflow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.scratchnotes.ScratchApp
import app.scratchnotes.data.Note
import app.scratchnotes.data.NotesRepository
import app.scratchnotes.data.TagWithCount
import app.scratchnotes.ui.common.NoteCard
import app.scratchnotes.ui.theme.Accent
import app.scratchnotes.ui.theme.Card
import app.scratchnotes.ui.theme.ChipBg
import app.scratchnotes.ui.theme.Faint
import app.scratchnotes.ui.theme.Ink
import app.scratchnotes.ui.theme.OnAccent
import app.scratchnotes.ui.theme.Panel
import app.scratchnotes.ui.theme.Paper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class NotesViewModel(app: ScratchApp, tagId: Long?) : ViewModel() {
    private val repo = app.repo
    val query = MutableStateFlow("")

    /** Tag chip filter (by name); independent of the tagId route. */
    val selectedTag = MutableStateFlow<String?>(null)

    /** Notes selected via long-press; non-empty means selection mode. */
    val selectedIds = MutableStateFlow<Set<Long>>(emptySet())

    /** noteId → tag names, for chips on cards and chip filtering. */
    val noteTags: StateFlow<Map<Long, List<String>>> = repo.observeNoteTagNames()
        .map { rows -> rows.groupBy({ it.noteId }, { it.name }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** All tags ordered by usage (most used first). */
    val tags: StateFlow<List<TagWithCount>> = repo.observeTagsWithCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Scheduled notes whose day hasn't passed — the bell badge count. */
    val upcomingCount: StateFlow<Int> = repo.observeActive()
        .map { list ->
            val now = System.currentTimeMillis()
            list.count { n ->
                n.eventAtUtc != null && !NotesRepository.eventExpired(n.eventAtUtc, n.eventAllDay, n.eventZone, now)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    init {
        viewModelScope.launch { repo.clearExpiredEvents() }
    }

    private val base = query.flatMapLatest { q ->
        when {
            tagId != null -> repo.observeByTag(tagId)
            q.isBlank() -> repo.observeActive()
            else -> repo.search(q.trim())
        }
    }

    val notes: StateFlow<List<Note>> = combine(base, selectedTag, noteTags) { list, sel, map ->
        if (sel == null) list else list.filter { map[it.id]?.contains(sel) == true }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // ---- Selection mode ----

    fun toggleSelected(id: Long) {
        selectedIds.value = selectedIds.value.let { if (id in it) it - id else it + id }
    }

    fun clearSelection() {
        selectedIds.value = emptySet()
    }

    fun selectAll() {
        selectedIds.value = notes.value.map { it.id }.toSet()
    }

    fun archiveSelected() {
        val ids = selectedIds.value
        selectedIds.value = emptySet()
        viewModelScope.launch { repo.archiveMany(ids) }
    }

    /** Single-note fast archive (swipe gesture). */
    fun archiveOne(id: Long) {
        selectedIds.value = selectedIds.value - id
        viewModelScope.launch { repo.archiveMany(setOf(id)) }
    }

    fun trashSelected() {
        val ids = selectedIds.value
        selectedIds.value = emptySet()
        viewModelScope.launch { repo.trashMany(ids) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotesScreen(
    tagId: Long?,
    tagName: String?,
    onBack: () -> Unit,
    onOpenNote: (Long) -> Unit,
    onOpenTags: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    onNewNote: (() -> Unit)? = null,
    onOpenUpcoming: (() -> Unit)? = null,
    onOpenArchived: (() -> Unit)? = null,
    onOpenTrash: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val vm: NotesViewModel = viewModel(key = "notes-$tagId", factory = remember {
        viewModelFactory { initializer { NotesViewModel(ScratchApp.from(context), tagId) } }
    })
    val notes by vm.notes.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val noteTags by vm.noteTags.collectAsStateWithLifecycle()
    val selectedTag by vm.selectedTag.collectAsStateWithLifecycle()
    val selectedIds by vm.selectedIds.collectAsStateWithLifecycle()
    val upcomingCount by vm.upcomingCount.collectAsStateWithLifecycle()

    val filtering = query.isNotBlank() || tagId != null || selectedTag != null
    val selecting = selectedIds.isNotEmpty()
    // Home shows the hamburger drawer; tag-filtered pages keep the back arrow.
    val isHome = tagId == null && onOpenArchived != null

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // Back gesture exits selection mode before leaving the screen.
    BackHandler(enabled = selecting) { vm.clearSelection() }

    val body: @Composable () -> Unit = {
        Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                if (selecting) {
                    // Selection header: count on the left, bulk actions on the right.
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { vm.clearSelection() }) {
                            Icon(Icons.Outlined.Close, "Cancel selection", tint = Faint)
                        }
                        Text(
                            "${selectedIds.size} selected",
                            style = MaterialTheme.typography.titleLarge,
                            color = Paper,
                        )
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { vm.selectAll() }) {
                            Icon(Icons.Outlined.SelectAll, "Select all", tint = Faint)
                        }
                        IconButton(onClick = { vm.archiveSelected() }) {
                            Icon(Icons.Outlined.Archive, "Archive selected", tint = Paper)
                        }
                        IconButton(onClick = { vm.trashSelected() }) {
                            Icon(Icons.Outlined.Delete, "Delete selected", tint = Accent)
                        }
                    }
                } else {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (isHome) {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Outlined.Menu, "Menu", tint = Faint)
                            }
                        } else {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = Faint)
                            }
                        }
                        Text(
                            tagName?.let { "#$it" } ?: "Notes",
                            style = MaterialTheme.typography.titleLarge,
                            color = Paper,
                        )
                        Spacer(Modifier.weight(1f))
                        if (onNewNote != null) {
                            IconButton(onClick = onNewNote) {
                                Icon(Icons.Outlined.Add, "New note", tint = Paper)
                            }
                        }
                        if (onOpenUpcoming != null) {
                            IconButton(onClick = onOpenUpcoming) {
                                BadgedBox(badge = {
                                    if (upcomingCount > 0) {
                                        Badge(containerColor = Accent, contentColor = OnAccent) {
                                            Text("$upcomingCount")
                                        }
                                    }
                                }) {
                                    Icon(Icons.Outlined.Notifications, "Upcoming", tint = Faint)
                                }
                            }
                        }
                    }
                }

                if (tagId == null) {
                    // Search box.
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                            .background(Card, MaterialTheme.shapes.medium)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        BasicTextField(
                            value = query,
                            onValueChange = { vm.query.value = it },
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Paper),
                            cursorBrush = SolidColor(Paper),
                            singleLine = true,
                            decorationBox = { inner ->
                                if (query.isEmpty()) {
                                    Text("Search notes and tags…", style = MaterialTheme.typography.bodyMedium, color = Faint)
                                }
                                inner()
                            },
                        )
                    }

                    // Tag chips — most used first, max two lines, overflow opens the full list.
                    if (tags.isNotEmpty()) {
                        FlowRow(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            maxLines = 2,
                            overflow = FlowRowOverflow.expandIndicator {
                                TagFilterChip("•••", selected = false, onClick = onOpenTags)
                            },
                        ) {
                            TagFilterChip("All", selected = selectedTag == null) {
                                vm.selectedTag.value = null
                            }
                            tags.forEach { t ->
                                TagFilterChip("#${t.name}", selected = selectedTag == t.name) {
                                    vm.selectedTag.value = if (selectedTag == t.name) null else t.name
                                }
                            }
                        }
                    }
                }

                if (notes.isEmpty()) {
                    Text(
                        if (filtering) "No matches" else "No notes yet",
                        Modifier.padding(24.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Faint,
                    )
                }

                LazyColumn(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 20.dp, end = 20.dp, top = 16.dp, bottom = 32.dp
                    ),
                ) {
                    items(notes, key = { it.id }) { note ->
                        // Swipe left to archive a single active note; disabled in
                        // selection mode and for already-archived search results.
                        val canSwipe = !selecting && note.archivedAt == null
                        val dismissState = rememberSwipeToDismissBoxState(
                            confirmValueChange = { value ->
                                if (value == SwipeToDismissBoxValue.EndToStart) {
                                    vm.archiveOne(note.id)
                                }
                                false // list updates reactively; never dismiss in place
                            },
                        )
                        SwipeToDismissBox(
                            state = dismissState,
                            enableDismissFromStartToEnd = false,
                            enableDismissFromEndToStart = canSwipe,
                            backgroundContent = {
                                Row(
                                    Modifier
                                        .fillMaxSize()
                                        .background(ChipBg, MaterialTheme.shapes.medium)
                                        .padding(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Outlined.Archive, "Archive", tint = Paper)
                                }
                            },
                        ) {
                            NoteCard(
                                note = note,
                                tags = noteTags[note.id].orEmpty(),
                                selected = note.id in selectedIds,
                                onClick = {
                                    if (selecting) vm.toggleSelected(note.id) else onOpenNote(note.id)
                                },
                                onLongClick = { vm.toggleSelected(note.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (isHome) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(drawerContainerColor = Panel) {
                    Text(
                        "Scratch",
                        Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                        style = MaterialTheme.typography.titleLarge,
                        color = Paper,
                    )
                    DrawerItem("Home", Icons.Outlined.Home, selected = true) {
                        scope.launch { drawerState.close() }
                    }
                    DrawerItem("Archived", Icons.Outlined.Archive) {
                        scope.launch { drawerState.close() }
                        onOpenArchived?.invoke()
                    }
                    DrawerItem("Trash", Icons.Outlined.Delete) {
                        scope.launch { drawerState.close() }
                        onOpenTrash?.invoke()
                    }
                    DrawerItem("Settings", Icons.Outlined.Settings) {
                        scope.launch { drawerState.close() }
                        onOpenSettings?.invoke()
                    }
                }
            },
            content = body,
        )
    } else {
        body()
    }
}

@Composable
private fun DrawerItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    NavigationDrawerItem(
        label = { Text(label, color = Paper) },
        icon = { Icon(icon, null, tint = if (selected) Paper else Faint) },
        selected = selected,
        onClick = onClick,
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = ChipBg,
            unselectedContainerColor = Panel,
        ),
        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
    )
}

@Composable
private fun TagFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        Modifier
            .background(if (selected) Paper else ChipBg, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall,
        color = if (selected) Ink else Paper,
    )
}
