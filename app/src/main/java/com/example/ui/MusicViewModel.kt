package com.example.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.AudioFileHelper
import com.example.audio.AudioPlayerController
import com.example.audio.PickedAudioMetadata
import com.example.audio.PlayerUiState
import com.example.data.MusicRepository
import com.example.data.SavedTrack
import com.example.data.Track
import com.example.data.TrackSourceType
import com.example.data.UiState
import com.example.data.unwrapFirestoreMessage
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class UploadUiState(
    val isUploading: Boolean = false,
    val progressFraction: Float = 0f,
    val statusText: String = "",
    val errorMessage: String? = null,
)

class MusicViewModel(
    private val repository: MusicRepository,
    private val appContext: Context,
    val currentUserId: String,
    val currentUserDisplayName: String,
) : ViewModel() {

    private val playerController = AudioPlayerController(appContext, viewModelScope)
    val playerState: StateFlow<PlayerUiState> = playerController.state

    val publishedTracksState: StateFlow<UiState<List<Track>>> = repository.observePublishedTracks()
        .map<List<Track>, UiState<List<Track>>> { UiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            emit(UiState.Error(unwrapFirestoreMessage(error, "Failed to load music catalog.")))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading,
        )

    val myTracksState: StateFlow<UiState<List<Track>>> = repository.observeMyTracks(currentUserId)
        .map<List<Track>, UiState<List<Track>>> { UiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            emit(UiState.Error(unwrapFirestoreMessage(error, "Failed to load your uploads.")))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading,
        )

    val savedTracksState: StateFlow<UiState<List<SavedTrack>>> = repository.observeSavedTracks(currentUserId)
        .map<List<SavedTrack>, UiState<List<SavedTrack>>> { UiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            emit(UiState.Error(unwrapFirestoreMessage(error, "Failed to load your library.")))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = UiState.Loading,
        )

    private val _uploadState = MutableStateFlow(UploadUiState())
    val uploadState: StateFlow<UploadUiState> = _uploadState.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val downloadProgress: StateFlow<Map<String, Float>> = _downloadProgress.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedGenre = MutableStateFlow("All")
    val selectedGenre: StateFlow<String> = _selectedGenre.asStateFlow()

    private var playJob: Job? = null

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSelectedGenre(genre: String) {
        _selectedGenre.value = genre
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun clearUploadError() {
        _uploadState.update { it.copy(errorMessage = null) }
    }

    suspend fun inspectAudioUri(uri: Uri): Result<PickedAudioMetadata> =
        AudioFileHelper.inspectPickedAudio(appContext, uri)

    fun uploadAudioFileTrack(
        picked: PickedAudioMetadata,
        title: String,
        artistName: String,
        genre: String,
        description: String,
        coverStyle: Int,
        onSuccess: () -> Unit,
    ) {
        if (_uploadState.value.isUploading) return
        viewModelScope.launch {
            _uploadState.value = UploadUiState(
                isUploading = true,
                progressFraction = 0.08f,
                statusText = "Preparing audio file...",
            )
            val encodeResult = AudioFileHelper.encodeUriToBase64Chunks(appContext, picked.uri)
            if (encodeResult.isFailure) {
                val msg = encodeResult.exceptionOrNull()?.localizedMessage ?: "Failed to read audio file."
                _uploadState.value = UploadUiState(errorMessage = msg)
                return@launch
            }
            val chunks = encodeResult.getOrThrow()
            _uploadState.value = UploadUiState(
                isUploading = true,
                progressFraction = 0.15f,
                statusText = "Publishing track (${chunks.size} audio segment${if (chunks.size == 1) "" else "s"})...",
            )

            val publishResult = repository.publishCloudTrack(
                title = title,
                artistName = artistName,
                genre = genre,
                description = description,
                durationSeconds = picked.durationSeconds,
                fileSizeBytes = picked.sizeBytes,
                mimeType = picked.mimeType,
                fileExtension = picked.fileExtension,
                coverStyle = coverStyle,
                encodedChunks = chunks,
                onChunkProgress = { uploaded, total ->
                    val frac = 0.15f + (0.85f * (uploaded.toFloat() / total.coerceAtLeast(1)))
                    _uploadState.update {
                        it.copy(
                            progressFraction = frac.coerceIn(0f, 1f),
                            statusText = "Uploading audio $uploaded / $total...",
                        )
                    }
                },
            )

            publishResult.onSuccess { track ->
                _uploadState.value = UploadUiState()
                _snackbarMessage.value = "\"${track.title}\" is live for streaming & downloads!"
                onSuccess()
            }.onFailure { err ->
                _uploadState.value = UploadUiState(
                    errorMessage = unwrapFirestoreMessage(err, "Upload failed. Please try again.")
                )
            }
        }
    }

    fun uploadExternalUrlTrack(
        title: String,
        artistName: String,
        genre: String,
        description: String,
        audioUrl: String,
        durationSeconds: Long,
        coverStyle: Int,
        onSuccess: () -> Unit,
    ) {
        if (_uploadState.value.isUploading) return
        viewModelScope.launch {
            _uploadState.value = UploadUiState(
                isUploading = true,
                progressFraction = 0.45f,
                statusText = "Publishing track link...",
            )
            val ext = AudioFileHelper.inferExtensionFromUrl(audioUrl)
            val mime = when (ext) {
                "wav" -> "audio/wav"
                "m4a" -> "audio/mp4"
                "ogg" -> "audio/ogg"
                "flac" -> "audio/flac"
                else -> "audio/mpeg"
            }
            val result = repository.publishExternalUrlTrack(
                title = title,
                artistName = artistName,
                genre = genre,
                description = description,
                audioUrl = audioUrl,
                durationSeconds = durationSeconds,
                fileSizeBytes = 0L,
                mimeType = mime,
                fileExtension = ext,
                coverStyle = coverStyle,
            )

            result.onSuccess { track ->
                _uploadState.value = UploadUiState()
                _snackbarMessage.value = "\"${track.title}\" published!"
                onSuccess()
            }.onFailure { err ->
                _uploadState.value = UploadUiState(
                    errorMessage = unwrapFirestoreMessage(err, "Failed to publish track URL.")
                )
            }
        }
    }

    fun updateTrackMetadata(
        track: Track,
        title: String,
        artistName: String,
        genre: String,
        description: String,
        coverStyle: Int,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            val result = repository.updateTrackMetadata(
                trackId = track.id,
                title = title,
                artistName = artistName,
                genre = genre,
                description = description,
                coverStyle = coverStyle,
            )
            result.onSuccess {
                _snackbarMessage.value = "Updated \"${title.trim()}\""
                onDone()
            }.onFailure { err ->
                _snackbarMessage.value = unwrapFirestoreMessage(err, "Could not update track.")
            }
        }
    }

    fun deleteTrack(track: Track) {
        viewModelScope.launch {
            val result = repository.deleteTrack(track)
            result.onSuccess {
                val cached = AudioFileHelper.getCachedTrackFile(appContext, track)
                if (cached.exists()) cached.delete()
                _snackbarMessage.value = "Deleted \"${track.title}\""
            }.onFailure { err ->
                _snackbarMessage.value = unwrapFirestoreMessage(err, "Could not delete track.")
            }
        }
    }

    fun playOrToggleTrack(track: Track) {
        val current = playerState.value.currentTrack
        if (current?.id == track.id && !playerState.value.isBuffering && playerState.value.errorMessage == null) {
            playerController.togglePlayPause()
            return
        }

        playJob?.cancel()
        playJob = viewModelScope.launch {
            val localDownload = AudioFileHelper.getLocalDownloadedFile(appContext, track)
            if (localDownload != null) {
                playerController.playFromFile(track, localDownload)
                repository.recordPlay(track.id)
                return@launch
            }

            val cachedFile = AudioFileHelper.getCachedTrackFile(appContext, track)
            if (cachedFile.exists() && cachedFile.length() > 0L) {
                playerController.playFromFile(track, cachedFile)
                repository.recordPlay(track.id)
                return@launch
            }

            when (track.resolvedSourceType) {
                TrackSourceType.CLOUD_CHUNKS -> {
                    playerController.setBuffering(track, 0.05f)
                    val assembled = repository.assembleCloudTrackToFile(
                        track = track,
                        destinationFile = cachedFile,
                        onProgress = { done, total ->
                            playerController.updateBufferingProgress(
                                (done.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f)
                            )
                        },
                    )
                    assembled.onSuccess { file ->
                        playerController.playFromFile(track, file)
                        repository.recordPlay(track.id)
                    }.onFailure { err ->
                        playerController.setPlaybackError(
                            unwrapFirestoreMessage(err, "Unable to stream audio.")
                        )
                    }
                }

                TrackSourceType.EXTERNAL_URL -> {
                    val url = track.audioUrl
                    if (url.isNullOrBlank()) {
                        playerController.setPlaybackError("Track has no audio URL.")
                    } else {
                        playerController.playFromUrl(track, url)
                        repository.recordPlay(track.id)
                    }
                }
            }
        }
    }

    fun togglePlayPause() {
        playerController.togglePlayPause()
    }

    fun seekTo(positionMs: Long) {
        playerController.seekTo(positionMs)
    }

    fun clearPlayerError() {
        playerController.clearError()
    }

    fun downloadTrack(track: Track) {
        if (_downloadProgress.value.containsKey(track.id)) return
        viewModelScope.launch {
            _downloadProgress.update { it + (track.id to 0.05f) }
            try {
                val cachedFile = AudioFileHelper.getCachedTrackFile(appContext, track)
                val sourceResult: Result<File> = if (cachedFile.exists() && cachedFile.length() > 0L) {
                    Result.success(cachedFile)
                } else {
                    when (track.resolvedSourceType) {
                        TrackSourceType.CLOUD_CHUNKS -> {
                            repository.assembleCloudTrackToFile(
                                track = track,
                                destinationFile = cachedFile,
                                onProgress = { done, total ->
                                    val p = (done.toFloat() / total.coerceAtLeast(1)) * 0.85f
                                    _downloadProgress.update { it + (track.id to p.coerceIn(0.05f, 0.9f)) }
                                },
                            )
                        }

                        TrackSourceType.EXTERNAL_URL -> {
                            val url = track.audioUrl
                            if (url.isNullOrBlank()) {
                                Result.failure(IllegalStateException("Audio URL is missing."))
                            } else {
                                AudioFileHelper.downloadExternalAudio(
                                    url = url,
                                    destinationFile = cachedFile,
                                    onProgress = { read, total ->
                                        val p = if (total > 0L) {
                                            (read.toFloat() / total.toFloat()) * 0.85f
                                        } else {
                                            0.5f
                                        }
                                        _downloadProgress.update { it + (track.id to p.coerceIn(0.05f, 0.9f)) }
                                    },
                                )
                            }
                        }
                    }
                }

                val readyFile = sourceResult.getOrElse { err ->
                    _snackbarMessage.value = unwrapFirestoreMessage(err, "Download failed.")
                    return@launch
                }

                _downloadProgress.update { it + (track.id to 0.92f) }
                val exportResult = AudioFileHelper.exportToDeviceDownloads(appContext, track, readyFile)
                exportResult.onSuccess { exported ->
                    repository.recordDownloadAndSave(track, exported.fileName)
                    _snackbarMessage.value = if (exported.savedToPublicDownloads) {
                        "Saved to Downloads/TesoTunes/${exported.fileName}"
                    } else {
                        "Saved \"${track.title}\" to your offline Library"
                    }
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Failed to save file to device."
                }
            } finally {
                _downloadProgress.update { it - track.id }
            }
        }
    }

    fun shareTrackFile(track: Track) {
        val file = AudioFileHelper.getLocalDownloadedFile(appContext, track)
            ?: AudioFileHelper.getCachedTrackFile(appContext, track).takeIf { it.exists() && it.length() > 0L }
        if (file == null) {
            _snackbarMessage.value = "Download the track first to share the audio file."
            return
        }
        runCatching {
            AudioFileHelper.shareDownloadedTrack(appContext, file, track.mimeType, track.title)
        }.onFailure {
            _snackbarMessage.value = "No app available to share this audio file."
        }
    }

    fun isTrackDownloadedLocally(track: Track): Boolean =
        AudioFileHelper.getLocalDownloadedFile(appContext, track) != null

    fun removeFromLibrary(trackId: String) {
        viewModelScope.launch {
            repository.removeSavedTrack(currentUserId, trackId)
                .onSuccess { _snackbarMessage.value = "Removed from Library" }
                .onFailure { err -> _snackbarMessage.value = unwrapFirestoreMessage(err, "Could not remove.") }
        }
    }

    fun buildTrackFromSaved(saved: SavedTrack): Track = Track(
        id = saved.trackId,
        title = saved.title,
        artistName = saved.artistName,
        genre = saved.genre,
        fileExtension = saved.fileExtension,
        fileSizeBytes = saved.fileSizeBytes,
        durationSeconds = saved.durationSeconds,
        coverStyle = saved.coverStyle,
    )

    override fun onCleared() {
        super.onCleared()
        playerController.release()
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5000L
        val GENRES = listOf(
            "All",
            "Electronic",
            "Hip-Hop",
            "Lo-Fi",
            "Indie",
            "Pop",
            "Rock",
            "Ambient",
            "Acoustic",
        )
    }
}
