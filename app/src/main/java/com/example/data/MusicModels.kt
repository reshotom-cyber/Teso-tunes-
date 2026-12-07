package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class TrackSourceType {
    CLOUD_CHUNKS,
    EXTERNAL_URL;

    companion object {
        fun fromRaw(raw: String): TrackSourceType =
            entries.firstOrNull { it.name == raw } ?: CLOUD_CHUNKS
    }
}

@Keep
@IgnoreExtraProperties
data class Track(
    @DocumentId val id: String = "",
    val uploaderId: String = "",
    val artistName: String = "",
    val title: String = "",
    val genre: String = "",
    val description: String = "",
    val durationSeconds: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val mimeType: String = "audio/mpeg",
    val fileExtension: String = "mp3",
    val sourceType: String = TrackSourceType.CLOUD_CHUNKS.name,
    val audioUrl: String? = null,
    val chunkCount: Long = 0L,
    val coverStyle: Long = 0L,
    val downloadCount: Long = 0L,
    val playCount: Long = 0L,
    val published: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    val resolvedSourceType: TrackSourceType
        get() = TrackSourceType.fromRaw(sourceType)
}

@Keep
@IgnoreExtraProperties
data class TrackChunk(
    @DocumentId val id: String = "",
    val trackId: String = "",
    val uploaderId: String = "",
    val published: Boolean = true,
    val chunkIndex: Long = 0L,
    val data: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class SavedTrack(
    @DocumentId val id: String = "",
    val trackId: String = "",
    val title: String = "",
    val artistName: String = "",
    val genre: String = "",
    val fileExtension: String = "mp3",
    val fileSizeBytes: Long = 0L,
    val durationSeconds: Long = 0L,
    val coverStyle: Long = 0L,
    val localFileName: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}
