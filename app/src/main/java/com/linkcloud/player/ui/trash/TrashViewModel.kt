package com.linkcloud.player.ui.trash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.ApiException
import com.linkcloud.player.data.api.FileItem
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.library.Dates
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.data.library.LibraryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject
import kotlin.math.ceil

/** A file in the Trash and how long until the server deletes it. */
data class TrashItem(val card: LibraryCard, val daysLeft: Int) {
    val daysLeftLabel: String
        get() = when {
            daysLeft <= 0 -> "Deleted for good today"
            daysLeft == 1 -> "1 day left"
            else -> "$daysLeft days left"
        }
}

data class TrashUi(
    val loading: Boolean = true,
    val items: List<TrashItem> = emptyList(),
    val retentionDays: Int = 30,
    val error: String? = null,
    /** A restore / delete is running: the buttons wait. */
    val busy: Boolean = false,
)

@HiltViewModel
class TrashViewModel @Inject constructor(
    private val api: ApiClient,
    private val auth: AuthRepository,
    private val library: LibraryRepository,
) : ViewModel() {
    private val _ui = MutableStateFlow(TrashUi())
    val ui: StateFlow<TrashUi> = _ui.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    init {
        load()
    }

    fun load() {
        _ui.update { it.copy(loading = it.items.isEmpty(), error = null) }
        viewModelScope.launch {
            try {
                val trash = auth.authorized { api.getTrash() }
                _ui.value = TrashUi(loading = false, items = trash.files.map(::toItem), retentionDays = trash.retentionDays)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(loading = false, error = errorText(e)) }
            }
        }
    }

    fun restore(card: LibraryCard) = action("Restore failed") {
        library.restore(listOf(card.id)) // back in the library list at once
        drop(card.id)
        _messages.emit("Restored \"${card.displayTitle}\"")
    }

    fun deleteForever(card: LibraryCard) = action("Delete failed") {
        auth.authorized { api.deleteFile(card.id, permanent = true) }
        drop(card.id)
        _messages.emit("Deleted forever")
    }

    fun emptyTrash() = action("Couldn't empty the Trash") {
        auth.authorized { api.emptyTrash() }
        _ui.update { it.copy(items = emptyList()) }
        _messages.emit("Trash emptied")
    }

    private fun drop(id: Int) = _ui.update { ui -> ui.copy(items = ui.items.filter { it.card.id != id }) }

    private fun action(what: String, block: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit("$what: ${errorText(e)}")
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    private fun toItem(file: FileItem): TrashItem {
        val purgeAt = Dates.parse(file.purgeAt)
        val days = if (purgeAt == null) _ui.value.retentionDays
        else ceil((purgeAt - System.currentTimeMillis()) / 86_400_000.0).toInt().coerceAtLeast(0)
        return TrashItem(LibraryCard(file, api.thumbnailUrl(file)), days)
    }

    private fun errorText(e: Exception): String = when (e) {
        is ApiException -> e.message ?: "Server error"
        is IOException -> "Can't reach the server. Check your connection."
        else -> e.message ?: e.javaClass.simpleName
    }
}
