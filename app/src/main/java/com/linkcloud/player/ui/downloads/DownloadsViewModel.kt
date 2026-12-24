package com.linkcloud.player.ui.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.download.Download
import com.linkcloud.player.data.download.DownloadRepository
import com.linkcloud.player.data.download.DownloadStatus
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.data.library.LibraryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** @param card the library's own (name, progress), or made from the download when the library doesn't have it. */
data class DownloadRow(val download: Download, val card: LibraryCard)

data class DownloadsUi(
    val loaded: Boolean = false,
    /** Not finished, in queue order. */
    val active: List<DownloadRow> = emptyList(),
    /** Newest first. */
    val finished: List<DownloadRow> = emptyList(),
    val running: Boolean = false,
    val wifiOnly: Boolean = true,
) {
    val finishedBytes: Long get() = finished.sumOf { it.download.received }
}

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val downloads: DownloadRepository,
    library: LibraryRepository,
    api: ApiClient,
) : ViewModel() {
    val ui: StateFlow<DownloadsUi> = combine(downloads.state, library.state, downloads.wifiOnly) { state, lib, wifiOnly ->
        val cards = lib.cards.associateBy { it.id }
        val rows = state.items.map { DownloadRow(it, cards[it.id] ?: LibraryCard(it.file, api.thumbnailUrl(it.file))) }
        val (finished, active) = rows.partition { it.download.status == DownloadStatus.Completed }
        DownloadsUi(state.loaded, active, finished.sortedByDescending { it.download.addedAt }, state.running, wifiOnly)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsUi())

    fun pause(id: Int) = downloads.pause(id)
    fun resume(id: Int) = downloads.resume(id)
    fun remove(id: Int) = downloads.remove(id)
    fun setWifiOnly(on: Boolean) = downloads.setWifiOnly(on)
}
