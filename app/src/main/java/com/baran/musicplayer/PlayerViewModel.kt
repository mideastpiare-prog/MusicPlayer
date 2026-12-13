package com.baran.musicplayer

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Talks to [MusicService] through a MediaController; the music itself plays inside the service. */
class PlayerViewModel(app: Application) : AndroidViewModel(app) {

    var tracks by mutableStateOf<List<Track>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var currentId by mutableStateOf<String?>(null); private set
    var isPlaying by mutableStateOf(false); private set
    var positionMs by mutableLongStateOf(0L); private set
    var durationMs by mutableLongStateOf(0L); private set
    var shuffle by mutableStateOf(false); private set
    var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF); private set

    private var controller: MediaController? = null
    private var future: ListenableFuture<MediaController>? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = sync(player)
    }

    init {
        connect()
    }

    private fun connect() {
        val ctx = getApplication<Application>()
        val token = SessionToken(ctx, ComponentName(ctx, MusicService::class.java))
        val f = MediaController.Builder(ctx, token).buildAsync()
        future = f
        f.addListener({
            val c = try {
                f.get()
            } catch (e: Exception) {
                return@addListener
            }
            controller = c
            c.addListener(listener)
            sync(c)
        }, ContextCompat.getMainExecutor(ctx))
    }

    private fun sync(p: Player) {
        currentId = p.currentMediaItem?.mediaId
        isPlaying = p.isPlaying
        shuffle = p.shuffleModeEnabled
        repeatMode = p.repeatMode
        durationMs = p.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            ?: tracks.firstOrNull { it.mediaId == currentId }?.durationMs ?: 0L
        positionMs = p.currentPosition.coerceAtLeast(0L)
    }

    fun refreshPosition() {
        controller?.let { positionMs = it.currentPosition.coerceAtLeast(0L) }
    }

    fun loadLibrary() {
        if (loading) return
        loading = true
        viewModelScope.launch {
            try {
                tracks = withContext(Dispatchers.IO) { MusicLibrary.load(getApplication()) }
                controller?.let { sync(it) }
            } catch (e: Exception) {
                // keep the old list instead of crashing
            } finally {
                loading = false
            }
        }
    }

    private fun toItem(t: Track): MediaItem =
        MediaItem.Builder()
            .setMediaId(t.mediaId)
            .setUri(t.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist.ifBlank { null })
                    .setAlbumTitle(t.album.ifBlank { null })
                    .setArtworkUri(Uri.parse("content://media/external/audio/albumart/${t.albumId}"))
                    .build()
            )
            .build()

    /** Starts [list] from [index]; the whole list becomes the queue so next/previous work. */
    fun play(list: List<Track>, index: Int) {
        val c = controller ?: return
        if (index !in list.indices) return
        if (list[index].mediaId == currentId) {
            togglePlay()
            return
        }
        c.setMediaItems(list.map { toItem(it) }, index, 0L)
        c.prepare()
        c.play()
    }

    fun togglePlay() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else c.play()
    }

    fun next() { controller?.seekToNext() }
    fun previous() { controller?.seekToPrevious() }
    fun seekTo(ms: Long) {
        controller?.seekTo(ms)
        positionMs = ms
    }

    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }

    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    override fun onCleared() {
        // releasing the controller does not stop the music: the service keeps playing
        controller?.removeListener(listener)
        future?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onCleared()
    }
}
