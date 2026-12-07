package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import com.example.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class PlayerUiState(
    val currentTrack: Track? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val bufferingProgress: Float? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null,
)

class AudioPlayerController(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var tickerJob: Job? = null

    fun setBuffering(track: Track, progress: Float? = null) {
        stopPlaybackInternal()
        _state.value = PlayerUiState(
            currentTrack = track,
            isPlaying = false,
            isBuffering = true,
            bufferingProgress = progress,
            durationMs = track.durationSeconds * 1000L,
        )
    }

    fun updateBufferingProgress(progress: Float?) {
        _state.update { it.copy(bufferingProgress = progress) }
    }

    fun playFromFile(track: Track, file: File) {
        playSource(track) { player ->
            player.setDataSource(file.absolutePath)
        }
    }

    fun playFromUrl(track: Track, url: String) {
        playSource(track) { player ->
            player.setDataSource(context, Uri.parse(url))
        }
    }

    private fun playSource(track: Track, configureSource: (MediaPlayer) -> Unit) {
        stopPlaybackInternal()
        _state.value = PlayerUiState(
            currentTrack = track,
            isPlaying = false,
            isBuffering = true,
            durationMs = track.durationSeconds * 1000L,
        )

        val player = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            setOnPreparedListener { mp ->
                mp.start()
                val realDuration = mp.duration.takeIf { it > 0 }?.toLong()
                    ?: (track.durationSeconds * 1000L)
                _state.update {
                    it.copy(
                        isPlaying = true,
                        isBuffering = false,
                        bufferingProgress = null,
                        durationMs = realDuration,
                        positionMs = 0L,
                        errorMessage = null,
                    )
                }
                startTicker()
            }
            setOnCompletionListener {
                tickerJob?.cancel()
                _state.update {
                    it.copy(
                        isPlaying = false,
                        positionMs = it.durationMs,
                    )
                }
            }
            setOnErrorListener { _, what, extra ->
                tickerJob?.cancel()
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = "Audio playback error ($what/$extra)",
                    )
                }
                true
            }
        }

        mediaPlayer = player
        try {
            configureSource(player)
            player.prepareAsync()
        } catch (e: Exception) {
            stopPlaybackInternal()
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = e.localizedMessage ?: "Unable to play this audio file.",
                )
            }
        }
    }

    fun togglePlayPause() {
        val player = mediaPlayer ?: return
        try {
            if (player.isPlaying) {
                player.pause()
                tickerJob?.cancel()
                _state.update { it.copy(isPlaying = false) }
            } else {
                player.start()
                _state.update { it.copy(isPlaying = true) }
                startTicker()
            }
        } catch (_: Exception) {
            // Ignore invalid MediaPlayer state transitions
        }
    }

    fun seekTo(positionMs: Long) {
        val player = mediaPlayer ?: return
        try {
            val clamped = positionMs.coerceIn(0L, _state.value.durationMs.coerceAtLeast(1L))
            player.seekTo(clamped.toInt())
            _state.update { it.copy(positionMs = clamped) }
        } catch (_: Exception) {
        }
    }

    fun setPlaybackError(message: String) {
        stopPlaybackInternal()
        _state.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                bufferingProgress = null,
                errorMessage = message,
            )
        }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val player = mediaPlayer
                if (player != null && runCatching { player.isPlaying }.getOrDefault(false)) {
                    val pos = runCatching { player.currentPosition.toLong() }.getOrDefault(0L)
                    _state.update { it.copy(positionMs = pos) }
                }
                delay(250L)
            }
        }
    }

    private fun stopPlaybackInternal() {
        tickerJob?.cancel()
        tickerJob = null
        mediaPlayer?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
                mp.reset()
                mp.release()
            }
        }
        mediaPlayer = null
    }

    fun release() {
        stopPlaybackInternal()
    }
}
