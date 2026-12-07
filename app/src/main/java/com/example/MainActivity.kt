package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.auth.AuthHelper
import com.example.data.MusicRepository
import com.example.data.Track
import com.example.data.UiState
import com.example.ui.MusicViewModel
import com.example.ui.components.MiniPlayerBar
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.DiscoverScreen
import com.example.ui.screens.EditTrackDialog
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.NowPlayingSheet
import com.example.ui.screens.StudioScreen
import com.example.ui.screens.TrackDetailSheet
import com.example.ui.screens.UploadTrackSheet
import com.example.ui.theme.SoundDropTheme
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (FirebaseApp.getApps(this).isEmpty()) {
            FirebaseApp.initializeApp(this)
        }
        enableEdgeToEdge()
        setContent {
            SoundDropTheme {
                SoundDropApp()
            }
        }
    }
}

private enum class SoundDropTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
) {
    DISCOVER("Discover", Icons.Rounded.Explore, Icons.Outlined.Explore, "nav_discover"),
    STUDIO("Studio", Icons.Rounded.GraphicEq, Icons.Outlined.GraphicEq, "nav_studio"),
    LIBRARY("Downloads", Icons.Rounded.Folder, Icons.Outlined.Folder, "nav_library"),
}

@Composable
private fun SoundDropApp() {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(
            onAuthSuccess = { currentUser = Firebase.auth.currentUser },
        )
    } else {
        val uid = user.uid
        val displayName = user.displayName ?: "Creator"
        key(uid) {
            val viewModel: MusicViewModel = viewModel(
                key = uid,
                factory = viewModelFactory {
                    initializer {
                        val app = checkNotNull(this[APPLICATION_KEY]) {
                            "APPLICATION_KEY missing from CreationExtras"
                        }
                        val databaseId = app.getString(R.string.firestore_database_id)
                        val db = FirebaseFirestore.getInstance(databaseId)
                        MusicViewModel(
                            repository = MusicRepository(db),
                            appContext = app.applicationContext,
                            currentUserId = uid,
                            currentUserDisplayName = displayName,
                        )
                    }
                },
            )
            AuthenticatedMusicScaffold(viewModel = viewModel)
        }
    }
}

@Composable
private fun AuthenticatedMusicScaffold(viewModel: MusicViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val publishedState by viewModel.publishedTracksState.collectAsStateWithLifecycle()
    val myTracksState by viewModel.myTracksState.collectAsStateWithLifecycle()
    val savedTracksState by viewModel.savedTracksState.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()
    val uploadState by viewModel.uploadState.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedGenre by viewModel.selectedGenre.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var activeTab by remember { mutableStateOf(SoundDropTab.DISCOVER) }
    var showUploadSheet by remember { mutableStateOf(false) }
    var showNowPlaying by remember { mutableStateOf(false) }
    var selectedTrackDetail by remember { mutableStateOf<Track?>(null) }
    var editingTrack by remember { mutableStateOf<Track?>(null) }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    LaunchedEffect(playerState.errorMessage) {
        val err = playerState.errorMessage
        if (err != null && !showNowPlaying) {
            snackbarHostState.showSnackbar(err)
            viewModel.clearPlayerError()
        }
    }

    val downloadedTrackIds = remember(savedTracksState) {
        (savedTracksState as? UiState.Success)?.data?.map { it.trackId }?.toSet() ?: emptySet()
    }
    val allPublishedTracks = remember(publishedState) {
        (publishedState as? UiState.Success)?.data ?: emptyList()
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    Column {
                        MiniPlayerBar(
                            playerState = playerState,
                            onTogglePlayPause = viewModel::togglePlayPause,
                            onOpenNowPlaying = { showNowPlaying = true },
                        )
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                        ) {
                            SoundDropTab.entries.forEach { tab ->
                                val selected = activeTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { activeTab = tab },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label,
                                        )
                                    },
                                    label = { Text(tab.label) },
                                    modifier = Modifier.testTag(tab.testTag),
                                )
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight(),
                    ) {
                        SoundDropTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { activeTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label,
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag),
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.weight(1f)) {
                            when (activeTab) {
                                SoundDropTab.DISCOVER -> {
                                    DiscoverScreen(
                                        tracksState = publishedState,
                                        playerState = playerState,
                                        downloadProgress = downloadProgress,
                                        downloadedTrackIds = downloadedTrackIds,
                                        searchQuery = searchQuery,
                                        selectedGenre = selectedGenre,
                                        userName = viewModel.currentUserDisplayName,
                                        onSearchChange = viewModel::setSearchQuery,
                                        onGenreSelect = viewModel::setSelectedGenre,
                                        onUploadClick = { showUploadSheet = true },
                                        onPlayTrack = viewModel::playOrToggleTrack,
                                        onDownloadTrack = viewModel::downloadTrack,
                                        onTrackClick = { selectedTrackDetail = it },
                                        onSignOutClick = {
                                            AuthHelper.signOut(credentialManager, scope)
                                        },
                                        isTrackDownloadedLocally = viewModel::isTrackDownloadedLocally,
                                    )
                                }

                                SoundDropTab.STUDIO -> {
                                    StudioScreen(
                                        myTracksState = myTracksState,
                                        playerState = playerState,
                                        downloadProgress = downloadProgress,
                                        downloadedTrackIds = downloadedTrackIds,
                                        onUploadClick = { showUploadSheet = true },
                                        onPlayTrack = viewModel::playOrToggleTrack,
                                        onDownloadTrack = viewModel::downloadTrack,
                                        onTrackClick = { selectedTrackDetail = it },
                                        onEditTrack = { editingTrack = it },
                                        onDeleteTrack = viewModel::deleteTrack,
                                        isTrackDownloadedLocally = viewModel::isTrackDownloadedLocally,
                                    )
                                }

                                SoundDropTab.LIBRARY -> {
                                    LibraryScreen(
                                        savedTracksState = savedTracksState,
                                        allPublishedTracks = allPublishedTracks,
                                        playerState = playerState,
                                        downloadProgress = downloadProgress,
                                        isTrackDownloadedLocally = viewModel::isTrackDownloadedLocally,
                                        buildFallbackTrack = viewModel::buildTrackFromSaved,
                                        onPlayTrack = viewModel::playOrToggleTrack,
                                        onDownloadTrack = viewModel::downloadTrack,
                                        onShareTrack = viewModel::shareTrackFile,
                                        onRemoveSaved = viewModel::removeFromLibrary,
                                    )
                                }
                            }
                        }
                        if (useRail) {
                            MiniPlayerBar(
                                playerState = playerState,
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onOpenNowPlaying = { showNowPlaying = true },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showUploadSheet) {
        UploadTrackSheet(
            defaultArtistName = viewModel.currentUserDisplayName,
            uploadState = uploadState,
            onInspectAudioUri = viewModel::inspectAudioUri,
            onUploadFileTrack = { picked, title, artist, genre, desc, style ->
                viewModel.uploadAudioFileTrack(
                    picked = picked,
                    title = title,
                    artistName = artist,
                    genre = genre,
                    description = desc,
                    coverStyle = style,
                    onSuccess = { showUploadSheet = false },
                )
            },
            onUploadUrlTrack = { title, artist, genre, desc, url, dur, style ->
                viewModel.uploadExternalUrlTrack(
                    title = title,
                    artistName = artist,
                    genre = genre,
                    description = desc,
                    audioUrl = url,
                    durationSeconds = dur,
                    coverStyle = style,
                    onSuccess = { showUploadSheet = false },
                )
            },
            onClearError = viewModel::clearUploadError,
            onDismiss = { showUploadSheet = false },
        )
    }

    selectedTrackDetail?.let { detail ->
        val liveDetail = allPublishedTracks.firstOrNull { it.id == detail.id } ?: detail
        val isCurrent = playerState.currentTrack?.id == liveDetail.id
        val isDownloaded = downloadedTrackIds.contains(liveDetail.id) ||
            viewModel.isTrackDownloadedLocally(liveDetail)
        TrackDetailSheet(
            track = liveDetail,
            isOwner = liveDetail.uploaderId == viewModel.currentUserId,
            isCurrentTrack = isCurrent,
            isPlaying = isCurrent && playerState.isPlaying,
            isBuffering = isCurrent && playerState.isBuffering,
            downloadProgress = downloadProgress[liveDetail.id],
            isDownloaded = isDownloaded,
            onPlayClick = { viewModel.playOrToggleTrack(liveDetail) },
            onDownloadClick = { viewModel.downloadTrack(liveDetail) },
            onShareClick = { viewModel.shareTrackFile(liveDetail) },
            onEditClick = {
                selectedTrackDetail = null
                editingTrack = liveDetail
            },
            onDismiss = { selectedTrackDetail = null },
        )
    }

    if (showNowPlaying && playerState.currentTrack != null) {
        val playingTrack = playerState.currentTrack!!
        val isDownloaded = downloadedTrackIds.contains(playingTrack.id) ||
            viewModel.isTrackDownloadedLocally(playingTrack)
        NowPlayingSheet(
            playerState = playerState,
            downloadProgress = downloadProgress[playingTrack.id],
            isDownloaded = isDownloaded,
            onTogglePlayPause = viewModel::togglePlayPause,
            onSeekTo = viewModel::seekTo,
            onDownloadClick = viewModel::downloadTrack,
            onShareClick = viewModel::shareTrackFile,
            onDismiss = { showNowPlaying = false },
        )
    }

    editingTrack?.let { target ->
        EditTrackDialog(
            track = target,
            onSave = { title, artist, genre, description, coverStyle ->
                viewModel.updateTrackMetadata(
                    track = target,
                    title = title,
                    artistName = artist,
                    genre = genre,
                    description = description,
                    coverStyle = coverStyle,
                    onDone = { editingTrack = null },
                )
            },
            onDismiss = { editingTrack = null },
        )
    }
}
