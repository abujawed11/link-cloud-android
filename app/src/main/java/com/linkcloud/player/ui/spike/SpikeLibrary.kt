package com.linkcloud.player.ui.spike

// Phase 0 test screen: plain list of the server's files, to open each one in
// the player. Replaced by the real library (Home rows, posters) in Phase 1.

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.ApiException
import com.linkcloud.player.data.api.FileItem
import com.linkcloud.player.ui.PlayerRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SpikeLibraryViewModel @Inject constructor(private val api: ApiClient) : ViewModel() {
    var files by mutableStateOf<List<FileItem>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var needsSignIn by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
    var hardwareDecoding by mutableStateOf(true)

    val visible: List<FileItem>
        get() = files.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }

    init {
        load()
    }

    fun load() {
        if (loading) return
        loading = true
        error = null
        viewModelScope.launch {
            try {
                files = api.getFiles(includeState = true).filter { it.isPlayable }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
                needsSignIn = api.baseUrl == null || (e as? ApiException)?.statusCode == 401
            } finally {
                loading = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpikeLibraryScreen(
    onPlay: (PlayerRoute) -> Unit,
    onSignInAgain: () -> Unit,
    vm: SpikeLibraryViewModel = hiltViewModel(),
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Library (test)") },
                actions = {
                    Text("HW decode", style = MaterialTheme.typography.labelMedium)
                    Switch(
                        checked = vm.hardwareDecoding,
                        onCheckedChange = { vm.hardwareDecoding = it },
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    IconButton(onClick = vm::load) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = vm.query,
                onValueChange = { vm.query = it },
                placeholder = { Text("Search") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            when {
                vm.loading && vm.files.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                vm.error != null -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(vm.error!!, color = MaterialTheme.colorScheme.error)
                    if (vm.needsSignIn) Button(onClick = onSignInAgain) { Text("Sign in again") }
                    else Button(onClick = vm::load) { Text("Retry") }
                }
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(vm.visible, key = { it.id }) { file ->
                        FileRow(file) {
                            val resume = file.state?.positionMs?.takeIf { it >= 30_000 } ?: 0L
                            onPlay(PlayerRoute(file.id, file.title, resume, vm.hardwareDecoding))
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun FileRow(file: FileItem, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(file.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val meta = listOfNotNull(
                formatSize(file.sizeBytes),
                file.durationMs?.takeIf { it > 0 }?.let(::formatTime),
                file.originalName.substringAfterLast('.', "").uppercase().takeIf { it.isNotEmpty() && it.length <= 5 },
                file.state?.positionMs?.takeIf { it >= 30_000 }?.let { "resume ${formatTime(it)}" },
            )
            Text(
                meta.joinToString("  ·  "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
