package com.example.audio

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.example.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class PickedAudioMetadata(
    val uri: Uri,
    val displayName: String,
    val suggestedTitle: String,
    val suggestedArtist: String?,
    val mimeType: String,
    val fileExtension: String,
    val sizeBytes: Long,
    val durationSeconds: Long,
)

data class DownloadedTrackResult(
    val fileName: String,
    val shareFile: File,
    val savedToPublicDownloads: Boolean,
)

object AudioFileHelper {
    private const val CHUNK_RAW_BYTES = 450_000
    const val MAX_DIRECT_UPLOAD_BYTES = 18_000_000L

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun inspectPickedAudio(context: Context, uri: Uri): Result<PickedAudioMetadata> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resolver = context.contentResolver
                var displayName = "track.mp3"
                var sizeBytes = 0L

                resolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) {
                            displayName = cursor.getString(nameIdx) ?: displayName
                        }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx)
                        }
                    }
                }

                if (sizeBytes <= 0L) {
                    resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                        if (afd.length > 0) sizeBytes = afd.length
                    }
                }

                val rawMime = resolver.getType(uri) ?: "audio/mpeg"
                val extFromName = displayName.substringAfterLast('.', "").lowercase()
                val extFromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(rawMime)?.lowercase()
                val fileExtension = when {
                    extFromName.isNotBlank() && extFromName.length <= 10 -> extFromName
                    !extFromMime.isNullOrBlank() -> extFromMime
                    else -> "mp3"
                }

                var durationSeconds = 0L
                var metaTitle: String? = null
                var metaArtist: String? = null
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    durationSeconds = (durMs / 1000L).coerceAtLeast(0L)
                    metaTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()
                    metaArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()
                } catch (_: Exception) {
                    // Metadata extraction is best-effort across container formats
                } finally {
                    runCatching { retriever.release() }
                }

                val fallbackTitle = displayName.substringBeforeLast('.')
                    .replace('_', ' ')
                    .trim()
                    .ifBlank { "Untitled Track" }

                PickedAudioMetadata(
                    uri = uri,
                    displayName = displayName,
                    suggestedTitle = metaTitle?.takeIf { it.isNotBlank() } ?: fallbackTitle,
                    suggestedArtist = metaArtist?.takeIf { it.isNotBlank() },
                    mimeType = rawMime,
                    fileExtension = fileExtension,
                    sizeBytes = sizeBytes,
                    durationSeconds = durationSeconds,
                )
            }
        }

    suspend fun encodeUriToBase64Chunks(context: Context, uri: Uri): Result<List<String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val inputStream = context.contentResolver.openInputStream(uri)
                    ?: error("Unable to open selected audio file.")
                val chunks = mutableListOf<String>()
                inputStream.use { stream ->
                    val buffer = ByteArray(CHUNK_RAW_BYTES)
                    var totalBytes = 0L
                    while (true) {
                        var bytesRead = 0
                        while (bytesRead < buffer.size) {
                            val count = stream.read(buffer, bytesRead, buffer.size - bytesRead)
                            if (count == -1) break
                            bytesRead += count
                        }
                        if (bytesRead == 0) break
                        totalBytes += bytesRead
                        if (totalBytes > MAX_DIRECT_UPLOAD_BYTES) {
                            error("File exceeds 18 MB direct cloud upload limit. Host larger files via Direct URL.")
                        }
                        val encoded = Base64.encodeToString(buffer, 0, bytesRead, Base64.NO_WRAP)
                        chunks.add(encoded)
                    }
                }
                require(chunks.isNotEmpty()) { "Selected audio file is empty." }
                chunks
            }
        }

    fun getCachedTrackFile(context: Context, track: Track): File {
        val cacheDir = File(context.cacheDir, "tracks")
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val ext = track.fileExtension.ifBlank { "mp3" }
        return File(cacheDir, "${track.id}.$ext")
    }

    fun getLocalDownloadedFile(context: Context, track: Track): File? {
        val musicDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: return null
        val sanitized = sanitizeFileName("${track.title} - ${track.artistName}.${track.fileExtension.ifBlank { "mp3" }}")
        val target = File(musicDir, sanitized)
        return target.takeIf { it.exists() && it.length() > 0L }
    }

    suspend fun downloadExternalAudio(
        url: String,
        destinationFile: File,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("Download failed (HTTP ${response.code})")
                }
                val body = response.body ?: error("Empty response from audio URL.")
                val totalLength = body.contentLength()
                destinationFile.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    FileOutputStream(destinationFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        var downloaded = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            output.write(buf, 0, read)
                            downloaded += read
                            onProgress(downloaded, totalLength)
                        }
                        output.flush()
                    }
                }
            }
            destinationFile
        }
    }

    suspend fun exportToDeviceDownloads(
        context: Context,
        track: Track,
        sourceFile: File,
    ): Result<DownloadedTrackResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(sourceFile.exists() && sourceFile.length() > 0L) {
                "Audio file is not ready on disk."
            }
            val ext = track.fileExtension.ifBlank { "mp3" }
            val fileName = sanitizeFileName("${track.title} - ${track.artistName}.$ext")

            // Always persist a copy in app-scoped Music folder for instant offline replay & FileProvider sharing
            val appMusicDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
                ?: File(context.filesDir, "Music")
            if (!appMusicDir.exists()) appMusicDir.mkdirs()
            val appMusicFile = File(appMusicDir, fileName)
            if (sourceFile.canonicalPath != appMusicFile.canonicalPath) {
                FileInputStream(sourceFile).use { input ->
                    FileOutputStream(appMusicFile).use { output ->
                        input.copyTo(output)
                    }
                }
            }

            // On Android 10+ (API 29+), also export directly to system Downloads/SoundDrop via MediaStore (zero permissions)
            var savedPublic = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, track.mimeType.ifBlank { "audio/mpeg" })
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TesoTunes")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (itemUri != null) {
                    resolver.openOutputStream(itemUri)?.use { out ->
                        FileInputStream(appMusicFile).use { input ->
                            input.copyTo(out)
                        }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(itemUri, values, null, null)
                    savedPublic = true
                }
            }

            DownloadedTrackResult(
                fileName = fileName,
                shareFile = appMusicFile,
                savedToPublicDownloads = savedPublic,
            )
        }
    }

    fun shareDownloadedTrack(context: Context, file: File, mimeType: String, title: String) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "audio/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share $title"))
    }

    fun sanitizeFileName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(120)

    fun formatDuration(seconds: Long): String {
        if (seconds <= 0L) return "0:00"
        val mins = seconds / 60L
        val secs = seconds % 60L
        return "%d:%02d".format(mins, secs)
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "—"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return if (mb >= 1.0) "%.1f MB".format(mb) else "%.0f KB".format(kb.coerceAtLeast(1.0))
    }

    fun inferExtensionFromUrl(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#')
        val ext = clean.substringAfterLast('.', "").lowercase()
        return if (ext in listOf("mp3", "wav", "m4a", "aac", "ogg", "flac")) ext else "mp3"
    }
}
