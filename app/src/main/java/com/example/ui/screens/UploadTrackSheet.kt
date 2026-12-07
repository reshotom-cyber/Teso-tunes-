package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.audio.AudioFileHelper
import com.example.audio.PickedAudioMetadata
import com.example.ui.MusicViewModel
import com.example.ui.UploadUiState
import com.example.ui.components.VinylSleeveArtwork
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UploadTrackSheet(
    defaultArtistName: String,
    uploadState: UploadUiState,
    onInspectAudioUri: suspend (Uri) -> Result<PickedAudioMetadata>,
    onUploadFileTrack: (
        picked: PickedAudioMetadata,
        title: String,
        artistName: String,
        genre: String,
        description: String,
        coverStyle: Int,
    ) -> Unit,
    onUploadUrlTrack: (
        title: String,
        artistName: String,
        genre: String,
        description: String,
        audioUrl: String,
        durationSeconds: Long,
        coverStyle: Int,
    ) -> Unit,
    onClearError: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(enabled = !uploadState.isUploading) {
        onDismiss()
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    var sourceMode by remember { mutableIntStateOf(0) } // 0 = Device File, 1 = Direct URL
    var pickedAudio by remember { mutableStateOf<PickedAudioMetadata?>(null) }
    var fileInspectionError by remember { mutableStateOf<String?>(null) }

    var title by remember { mutableStateOf("") }
    var artistName by remember { mutableStateOf(defaultArtistName.ifBlank { "" }) }
    var selectedGenre by remember { mutableStateOf("Electronic") }
    var description by remember { mutableStateOf("") }
    var audioUrl by remember { mutableStateOf("") }
    var coverStyle by remember { mutableIntStateOf(0) }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            fileInspectionError = null
            onClearError()
            scope.launch {
                val res = onInspectAudioUri(uri)
                res.onSuccess { meta ->
                    pickedAudio = meta
                    if (title.isBlank()) title = meta.suggestedTitle
                    if (artistName.isBlank() && !meta.suggestedArtist.isNullOrBlank()) {
                        artistName = meta.suggestedArtist
                    }
                    if (meta.sizeBytes > AudioFileHelper.MAX_DIRECT_UPLOAD_BYTES) {
                        fileInspectionError = "File is ${AudioFileHelper.formatFileSize(meta.sizeBytes)}. Direct cloud upload supports up to 18 MB — use a smaller file or the Direct URL tab."
                    }
                }.onFailure { err ->
                    fileInspectionError = err.localizedMessage ?: "Unable to read audio file."
                }
            }
        }
    }

    val genres = remember { MusicViewModel.GENRES.filter { it != "All" } }

    ModalBottomSheet(
        onDismissRequest = { if (!uploadState.isUploading) onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "Drop a Track",
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Text(
                        text = "Upload audio for listeners to stream & download",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { if (!uploadState.isUploading) onDismiss() },
                    enabled = !uploadState.isUploading,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close upload sheet")
                }
            }

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = sourceMode == 0,
                    onClick = { sourceMode = 0; onClearError() },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    enabled = !uploadState.isUploading,
                    icon = { Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("upload_mode_file"),
                ) {
                    Text("Audio File")
                }
                SegmentedButton(
                    selected = sourceMode == 1,
                    onClick = { sourceMode = 1; onClearError() },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    enabled = !uploadState.isUploading,
                    icon = { Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("upload_mode_url"),
                ) {
                    Text("Direct URL")
                }
            }

            if (sourceMode == 0) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(
                        1.dp,
                        if (pickedAudio != null) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val picked = pickedAudio
                        if (picked != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AudioFile,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = picked.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${picked.fileExtension.uppercase()} · ${AudioFileHelper.formatFileSize(picked.sizeBytes)} · ${AudioFileHelper.formatDuration(picked.durationSeconds)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "Choose an MP3, WAV, M4A, OGG, or FLAC file from your device (up to 18 MB).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        OutlinedButton(
                            onClick = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                            enabled = !uploadState.isUploading,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("pick_audio_file_button"),
                        ) {
                            Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (pickedAudio == null) "Select Audio File" else "Change Audio File")
                        }
                    }
                }
            } else {
                OutlinedTextField(
                    value = audioUrl,
                    onValueChange = { audioUrl = it; onClearError() },
                    label = { Text("Direct Audio URL (https://...)") },
                    placeholder = { Text("https://example.com/my-track.mp3") },
                    singleLine = true,
                    enabled = !uploadState.isUploading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("upload_url_input"),
                )
            }

            if (fileInspectionError != null) {
                Text(
                    text = fileInspectionError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            OutlinedTextField(
                value = title,
                onValueChange = { if (it.length <= 80) title = it; onClearError() },
                label = { Text("Track Title *") },
                placeholder = { Text("e.g., Midnight Echoes") },
                singleLine = true,
                enabled = !uploadState.isUploading,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("upload_title_input"),
            )

            OutlinedTextField(
                value = artistName,
                onValueChange = { if (it.length <= 60) artistName = it; onClearError() },
                label = { Text("Artist / Creator Name *") },
                singleLine = true,
                enabled = !uploadState.isUploading,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("upload_artist_input"),
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Genre",
                    style = MaterialTheme.typography.labelLarge,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    genres.forEach { genre ->
                        FilterChip(
                            selected = selectedGenre == genre,
                            onClick = { if (!uploadState.isUploading) selectedGenre = genre },
                            label = { Text(genre) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Vinyl Sleeve Palette",
                    style = MaterialTheme.typography.labelLarge,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    (0..5).forEach { idx ->
                        val isSelected = coverStyle == idx
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(enabled = !uploadState.isUploading) { coverStyle = idx },
                            contentAlignment = Alignment.Center,
                        ) {
                            VinylSleeveArtwork(
                                coverStyle = idx.toLong(),
                                isSpinning = false,
                                size = 46.dp,
                            )
                            if (isSelected) {
                                Surface(
                                    shape = RoundedCornerShape(100.dp),
                                    color = MaterialTheme.colorScheme.background.copy(alpha = 0.8f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "Selected sleeve",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .padding(4.dp)
                                            .size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = description,
                onValueChange = { if (it.length <= 300) description = it },
                label = { Text("Liner Notes (Optional)") },
                placeholder = { Text("BPM, gear used, or licensing note...") },
                minLines = 2,
                maxLines = 3,
                enabled = !uploadState.isUploading,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("upload_description_input"),
            )

            if (uploadState.errorMessage != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = uploadState.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            if (uploadState.isUploading) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(
                        progress = { uploadState.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(100.dp)),
                    )
                    Text(
                        text = uploadState.statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            val canSubmit = !uploadState.isUploading &&
                title.trim().isNotEmpty() &&
                artistName.trim().isNotEmpty() &&
                if (sourceMode == 0) {
                    pickedAudio != null && (pickedAudio?.sizeBytes ?: 0L) <= AudioFileHelper.MAX_DIRECT_UPLOAD_BYTES
                } else {
                    audioUrl.trim().startsWith("https://") || audioUrl.trim().startsWith("http://")
                }

            Button(
                onClick = {
                    if (sourceMode == 0) {
                        val picked = pickedAudio ?: return@Button
                        onUploadFileTrack(
                            picked,
                            title,
                            artistName,
                            selectedGenre,
                            description,
                            coverStyle,
                        )
                    } else {
                        onUploadUrlTrack(
                            title,
                            artistName,
                            selectedGenre,
                            description,
                            audioUrl,
                            0L,
                            coverStyle,
                        )
                    }
                },
                enabled = canSubmit,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("publish_track_button"),
            ) {
                Text(
                    text = if (uploadState.isUploading) "Publishing..." else "Publish Track",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
