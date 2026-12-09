package app.scratchnotes.ui.tags

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.scratchnotes.ScratchApp
import app.scratchnotes.data.TagWithCount
import app.scratchnotes.ui.theme.Card
import app.scratchnotes.ui.theme.Faint
import app.scratchnotes.ui.theme.Paper
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

class TagsViewModel(app: ScratchApp) : ViewModel() {
    val tags: StateFlow<List<TagWithCount>> = app.repo.observeTagsWithCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
}

@Composable
fun TagsScreen(
    onBack: () -> Unit,
    onOpenTag: (Long, String) -> Unit,
) {
    val context = LocalContext.current
    val vm: TagsViewModel = viewModel(factory = remember {
        viewModelFactory { initializer { TagsViewModel(ScratchApp.from(context)) } }
    })
    val tags by vm.tags.collectAsStateWithLifecycle()

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = Faint)
                }
                Text("Tags", style = MaterialTheme.typography.titleLarge, color = Paper)
            }

            if (tags.isEmpty()) {
                Text(
                    "No tags yet — tags appear after you save notes.",
                    Modifier.padding(24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Faint,
                )
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            ) {
                items(tags, key = { it.id }) { tag ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Card, MaterialTheme.shapes.medium)
                            .clickable { onOpenTag(tag.id, tag.name) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("#${tag.name}", style = MaterialTheme.typography.titleMedium, color = Paper)
                        Spacer(Modifier.weight(1f))
                        Text("${tag.count}", style = MaterialTheme.typography.bodySmall, color = Faint)
                    }
                }
            }
        }
    }
}
