package com.example.data

import android.content.Context
import android.util.Base64
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MusicRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

    fun observePublishedTracks(): Flow<List<Track>> = flow {
        val uid = requireUserId()
        emitAll(
            db.collection(COLLECTION_TRACKS)
                .whereEqualTo("published", true)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        Track::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, COLLECTION_TRACKS)
                    }
                    throw error
                }
        )
    }

    fun observeMyTracks(userId: String): Flow<List<Track>> = flow {
        requireUserId()
        emitAll(
            db.collection(COLLECTION_TRACKS)
                .whereEqualTo("uploaderId", userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        Track::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, COLLECTION_TRACKS)
                    }
                    throw error
                }
        )
    }

    fun observeSavedTracks(userId: String): Flow<List<SavedTrack>> = flow {
        requireUserId()
        val path = "$COLLECTION_USERS/$userId/$SUBCOLLECTION_SAVED"
        emitAll(
            db.collection(COLLECTION_USERS)
                .document(userId)
                .collection(SUBCOLLECTION_SAVED)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        SavedTrack::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun publishCloudTrack(
        title: String,
        artistName: String,
        genre: String,
        description: String,
        durationSeconds: Long,
        fileSizeBytes: Long,
        mimeType: String,
        fileExtension: String,
        coverStyle: Int,
        encodedChunks: List<String>,
        onChunkProgress: (uploaded: Int, total: Int) -> Unit,
    ): Result<Track> {
        var docPath = COLLECTION_TRACKS
        return try {
            val uid = requireUserId()
            val cleanTitle = title.trim().take(80)
            val cleanArtist = artistName.trim().take(60)
            val cleanGenre = genre.trim().take(30)
            val cleanDescription = description.trim().take(300)
            require(cleanTitle.isNotEmpty()) { "Track title is required." }
            require(cleanArtist.isNotEmpty()) { "Artist name is required." }
            require(cleanGenre.isNotEmpty()) { "Genre is required." }
            require(encodedChunks.isNotEmpty() && encodedChunks.size <= MAX_CHUNKS) {
                "Audio file must be between 1 byte and 18 MB."
            }

            val docRef = db.collection(COLLECTION_TRACKS).document()
            docPath = docRef.path

            val trackPayload = buildMap<String, Any> {
                put("uploaderId", uid)
                put("artistName", cleanArtist)
                put("title", cleanTitle)
                put("genre", cleanGenre)
                if (cleanDescription.isNotEmpty()) {
                    put("description", cleanDescription)
                }
                put("durationSeconds", durationSeconds.coerceIn(0L, 36000L))
                put("fileSizeBytes", fileSizeBytes.coerceIn(0L, 524288000L))
                put("mimeType", mimeType.take(80).ifBlank { "audio/mpeg" })
                put("fileExtension", fileExtension.take(12).ifBlank { "mp3" })
                put("sourceType", TrackSourceType.CLOUD_CHUNKS.name)
                put("chunkCount", encodedChunks.size.toLong())
                put("coverStyle", coverStyle.coerceIn(0, 5).toLong())
                put("downloadCount", 0L)
                put("playCount", 0L)
                put("published", true)
                put("createdAt", FieldValue.serverTimestamp())
                put("updatedAt", FieldValue.serverTimestamp())
            }

            docRef.set(trackPayload).await()

            try {
                encodedChunks.forEachIndexed { index, base64Chunk ->
                    val chunkRef = docRef.collection(SUBCOLLECTION_CHUNKS).document("chunk_$index")
                    val chunkPayload = mapOf(
                        "trackId" to docRef.id,
                        "uploaderId" to uid,
                        "published" to true,
                        "chunkIndex" to index.toLong(),
                        "data" to base64Chunk,
                        "createdAt" to FieldValue.serverTimestamp(),
                    )
                    chunkRef.set(chunkPayload).await()
                    onChunkProgress(index + 1, encodedChunks.size)
                }
            } catch (chunkErr: Exception) {
                if (chunkErr is CancellationException) throw chunkErr
                runCatching { docRef.delete().await() }
                throw chunkErr
            }

            val savedSnapshot = docRef.get().await()
            val createdTrack = savedSnapshot.toObject(
                Track::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: Track(
                id = docRef.id,
                uploaderId = uid,
                artistName = cleanArtist,
                title = cleanTitle,
                genre = cleanGenre,
                description = cleanDescription,
                durationSeconds = durationSeconds,
                fileSizeBytes = fileSizeBytes,
                mimeType = mimeType,
                fileExtension = fileExtension,
                sourceType = TrackSourceType.CLOUD_CHUNKS.name,
                chunkCount = encodedChunks.size.toLong(),
                coverStyle = coverStyle.toLong(),
                published = true,
            )
            Result.success(createdTrack)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun publishExternalUrlTrack(
        title: String,
        artistName: String,
        genre: String,
        description: String,
        audioUrl: String,
        durationSeconds: Long,
        fileSizeBytes: Long,
        mimeType: String,
        fileExtension: String,
        coverStyle: Int,
    ): Result<Track> {
        var docPath = COLLECTION_TRACKS
        return try {
            val uid = requireUserId()
            val cleanTitle = title.trim().take(80)
            val cleanArtist = artistName.trim().take(60)
            val cleanGenre = genre.trim().take(30)
            val cleanDescription = description.trim().take(300)
            val cleanUrl = audioUrl.trim()
            require(cleanTitle.isNotEmpty()) { "Track title is required." }
            require(cleanArtist.isNotEmpty()) { "Artist name is required." }
            require(cleanGenre.isNotEmpty()) { "Genre is required." }
            require(cleanUrl.startsWith("https://") || cleanUrl.startsWith("http://")) {
                "Audio URL must start with https:// or http://"
            }
            require(cleanUrl.length in 8..1000) { "Audio URL length is invalid." }

            val docRef = db.collection(COLLECTION_TRACKS).document()
            docPath = docRef.path

            val trackPayload = buildMap<String, Any> {
                put("uploaderId", uid)
                put("artistName", cleanArtist)
                put("title", cleanTitle)
                put("genre", cleanGenre)
                if (cleanDescription.isNotEmpty()) {
                    put("description", cleanDescription)
                }
                put("durationSeconds", durationSeconds.coerceIn(0L, 36000L))
                put("fileSizeBytes", fileSizeBytes.coerceIn(0L, 524288000L))
                put("mimeType", mimeType.take(80).ifBlank { "audio/mpeg" })
                put("fileExtension", fileExtension.take(12).ifBlank { "mp3" })
                put("sourceType", TrackSourceType.EXTERNAL_URL.name)
                put("audioUrl", cleanUrl)
                put("chunkCount", 0L)
                put("coverStyle", coverStyle.coerceIn(0, 5).toLong())
                put("downloadCount", 0L)
                put("playCount", 0L)
                put("published", true)
                put("createdAt", FieldValue.serverTimestamp())
                put("updatedAt", FieldValue.serverTimestamp())
            }

            docRef.set(trackPayload).await()

            val savedSnapshot = docRef.get().await()
            val createdTrack = savedSnapshot.toObject(
                Track::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: Track(
                id = docRef.id,
                uploaderId = uid,
                artistName = cleanArtist,
                title = cleanTitle,
                genre = cleanGenre,
                description = cleanDescription,
                durationSeconds = durationSeconds,
                fileSizeBytes = fileSizeBytes,
                mimeType = mimeType,
                fileExtension = fileExtension,
                sourceType = TrackSourceType.EXTERNAL_URL.name,
                audioUrl = cleanUrl,
                chunkCount = 0L,
                coverStyle = coverStyle.toLong(),
                published = true,
            )
            Result.success(createdTrack)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateTrackMetadata(
        trackId: String,
        title: String,
        artistName: String,
        genre: String,
        description: String,
        coverStyle: Int,
    ): Result<Unit> {
        val docPath = "$COLLECTION_TRACKS/$trackId"
        return try {
            requireUserId()
            require(trackId.isNotBlank()) { "Track ID must not be blank." }
            val cleanTitle = title.trim().take(80)
            val cleanArtist = artistName.trim().take(60)
            val cleanGenre = genre.trim().take(30)
            val cleanDescription = description.trim().take(300)
            require(cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty() && cleanGenre.isNotEmpty()) {
                "Title, artist, and genre cannot be empty."
            }

            val updates = mapOf(
                "title" to cleanTitle,
                "artistName" to cleanArtist,
                "genre" to cleanGenre,
                "description" to cleanDescription,
                "coverStyle" to coverStyle.coerceIn(0, 5).toLong(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            db.collection(COLLECTION_TRACKS).document(trackId).update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteTrack(track: Track): Result<Unit> {
        val docPath = "$COLLECTION_TRACKS/${track.id}"
        return try {
            val uid = requireUserId()
            require(track.id.isNotBlank()) { "Track ID must not be blank." }
            check(track.uploaderId == uid) { "Only the track creator can delete this track." }

            val trackRef = db.collection(COLLECTION_TRACKS).document(track.id)
            if (track.resolvedSourceType == TrackSourceType.CLOUD_CHUNKS) {
                val chunkSnapshots = trackRef.collection(SUBCOLLECTION_CHUNKS)
                    .whereEqualTo("uploaderId", uid)
                    .get()
                    .await()
                if (!chunkSnapshots.isEmpty) {
                    val batch = db.batch()
                    chunkSnapshots.documents.forEach { batch.delete(it.reference) }
                    batch.commit().await()
                }
            }
            trackRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun assembleCloudTrackToFile(
        track: Track,
        destinationFile: File,
        onProgress: (downloaded: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<File> {
        val chunksPath = "$COLLECTION_TRACKS/${track.id}/$SUBCOLLECTION_CHUNKS"
        return try {
            requireUserId()
            require(track.id.isNotBlank()) { "Track ID is missing." }

            val snapshot = db.collection(COLLECTION_TRACKS)
                .document(track.id)
                .collection(SUBCOLLECTION_CHUNKS)
                .whereEqualTo("published", true)
                .get()
                .await()

            val chunks = snapshot.toObjects(TrackChunk::class.java)
                .sortedBy { it.chunkIndex }

            require(chunks.isNotEmpty()) { "No audio chunks found for this track." }

            withContext(Dispatchers.IO) {
                destinationFile.parentFile?.mkdirs()
                FileOutputStream(destinationFile).use { output ->
                    chunks.forEachIndexed { index, chunk ->
                        val bytes = Base64.decode(chunk.data, Base64.NO_WRAP)
                        output.write(bytes)
                        onProgress(index + 1, chunks.size)
                    }
                    output.flush()
                }
            }
            Result.success(destinationFile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, chunksPath)
            Result.failure(e)
        }
    }

    suspend fun recordDownloadAndSave(
        track: Track,
        localFileName: String?,
    ): Result<Unit> {
        val docPath = "$COLLECTION_TRACKS/${track.id}"
        return try {
            val uid = requireUserId()
            require(track.id.isNotBlank()) { "Track ID must not be blank." }

            db.collection(COLLECTION_TRACKS).document(track.id)
                .update(
                    mapOf(
                        "downloadCount" to FieldValue.increment(1L),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                )
                .await()

            val savedRef = db.collection(COLLECTION_USERS)
                .document(uid)
                .collection(SUBCOLLECTION_SAVED)
                .document(track.id)

            val existingSaved = savedRef.get().await()
            if (existingSaved.exists()) {
                val updatePayload = buildMap<String, Any> {
                    if (!localFileName.isNullOrBlank()) {
                        put("localFileName", localFileName.take(160))
                    }
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                savedRef.update(updatePayload).await()
            } else {
                val createPayload = buildMap<String, Any> {
                    put("trackId", track.id)
                    put("title", track.title.take(80))
                    put("artistName", track.artistName.take(60))
                    put("genre", track.genre.take(30))
                    put("fileExtension", track.fileExtension.take(12).ifBlank { "mp3" })
                    put("fileSizeBytes", track.fileSizeBytes.coerceAtLeast(0L))
                    put("durationSeconds", track.durationSeconds.coerceAtLeast(0L))
                    put("coverStyle", track.coverStyle.coerceIn(0L, 5L))
                    if (!localFileName.isNullOrBlank()) {
                        put("localFileName", localFileName.take(160))
                    }
                    put("createdAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                savedRef.set(createPayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun recordPlay(trackId: String): Result<Unit> {
        val docPath = "$COLLECTION_TRACKS/$trackId"
        return try {
            requireUserId()
            require(trackId.isNotBlank()) { "Track ID must not be blank." }
            db.collection(COLLECTION_TRACKS).document(trackId)
                .update(
                    mapOf(
                        "playCount" to FieldValue.increment(1L),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                )
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun removeSavedTrack(userId: String, trackId: String): Result<Unit> {
        val docPath = "$COLLECTION_USERS/$userId/$SUBCOLLECTION_SAVED/$trackId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Cannot modify another user's saved library." }
            db.collection(COLLECTION_USERS)
                .document(userId)
                .collection(SUBCOLLECTION_SAVED)
                .document(trackId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    companion object {
        private const val COLLECTION_TRACKS = "tracks"
        private const val SUBCOLLECTION_CHUNKS = "chunks"
        private const val COLLECTION_USERS = "users"
        private const val SUBCOLLECTION_SAVED = "savedTracks"
        const val MAX_CHUNKS = 40
    }
}
