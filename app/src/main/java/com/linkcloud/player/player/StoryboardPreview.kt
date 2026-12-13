package com.linkcloud.player.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.StoryboardManifest
import com.linkcloud.player.data.auth.AuthRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One preview picture: a tile inside a sprite sheet. */
class PreviewFrame(val sheet: ImageBitmap, val offset: IntOffset, val size: IntSize)

/**
 * Seek-bar previews (port of the Windows app's StoryboardPreview): the
 * server's storyboard is a grid of small frames every few seconds, in a
 * handful of JPEG sprite sheets. The index loads when the player opens;
 * a sheet loads the first time the user drags over its part of the video,
 * then stays (at most [MAX_SHEETS] in memory, as RGB_565 to halve it).
 *
 * Videos without a storyboard (not generated yet, or a failure) simply show
 * no picture, only the time.
 */
@MainThread
class StoryboardPreview(
    private val api: ApiClient,
    private val auth: AuthRepository,
    private val fileId: Int,
    private val scope: CoroutineScope,
) {
    private var manifest by mutableStateOf<StoryboardManifest?>(null)
    private val sheets = mutableStateMapOf<Int, ImageBitmap>()
    private val loadOrder = ArrayDeque<Int>()
    private val loading = mutableSetOf<Int>()
    private val failed = mutableSetOf<Int>()

    val available: Boolean get() = manifest != null

    fun load() {
        scope.launch {
            try {
                manifest = auth.authorized { api.storyboardManifest(fileId) }?.takeIf { it.isValid }
                if (manifest == null) AppLog.write("app.log", "no seek previews for this video")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.write("app.log", "seek previews unavailable: $e")
            }
        }
    }

    /**
     * The frame for [ms], or null while its sheet loads (it asks for it, and
     * the caller recomposes when it arrives) or when there is no storyboard.
     */
    fun frameAt(ms: Long): PreviewFrame? {
        val m = manifest ?: return null
        val index = m.indexAt(ms)
        val sheet = m.sheetOf(index)
        val bitmap = sheets[sheet]
        if (bitmap == null) {
            request(sheet)
            return null
        }
        return PreviewFrame(bitmap, IntOffset(m.tileX(index), m.tileY(index)), IntSize(m.tileWidth, m.tileHeight))
    }

    /** Tile size, for laying out the preview box before the picture arrives. */
    val tileSize: IntSize? get() = manifest?.let { IntSize(it.tileWidth, it.tileHeight) }

    private fun request(sheet: Int) {
        if (sheet in loading || sheet in failed || sheets.containsKey(sheet)) return
        loading += sheet
        // Launched, not run here: this is called while drawing the seek bar.
        scope.launch {
            try {
                val bytes = auth.authorized { api.storyboardSheet(fileId, sheet) }
                val bitmap = withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(
                        bytes,
                        0,
                        bytes.size,
                        BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 },
                    )
                } ?: throw IllegalStateException("unreadable image")
                sheets[sheet] = bitmap.asImageBitmap()
                loadOrder.addLast(sheet)
                while (loadOrder.size > MAX_SHEETS) sheets.remove(loadOrder.removeFirst())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += sheet // don't ask again on every frame of the drag
                AppLog.write("app.log", "seek preview sheet $sheet failed: $e")
            } finally {
                loading -= sheet
            }
        }
    }

    private companion object {
        const val MAX_SHEETS = 4
    }
}
