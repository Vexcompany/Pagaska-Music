/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.constants.ListenTogetherServerUrlKey
import com.metrolist.music.listentogether.ListenTogetherServers
import com.metrolist.music.listentogether.RoomAvatar
import com.metrolist.music.listentogether.ServerProfile
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.profile.LocalProfile
import com.metrolist.music.ui.component.DefaultDialog
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.LyricsPhotoTransform
import com.metrolist.music.ui.component.PagaskaOutlinedButton
import com.metrolist.music.ui.component.PagaskaTextButton
import com.metrolist.music.ui.component.PrivacyConsentDialog
import com.metrolist.music.ui.component.PrivacyPolicyDialog
import com.metrolist.music.ui.component.clampedFor
import com.metrolist.music.ui.component.decodeLyricsSharePhoto
import com.metrolist.music.ui.component.lyricsPhotoDisplayFractions
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.neoPanel
import com.metrolist.music.ui.theme.neoPrimaryTextColor
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDateTime
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The Pagaska profile page. A display name, a short bio, a photo,
 * and three pinned favorite songs, stored on this phone
 * (`filesDir/profile.json` + `filesDir/profile_photo.jpg`) — no
 * account, no login. After Privacy & Policy consent (asked on
 * first open, and offered again here), the display name and a
 * small copy of the photo are also stored on the Pagaska server
 * under an anonymous id for Listen Together; the photo copy
 * expires after 7 days and is uploaded again when needed, and
 * the server profile can be deleted from this page. Before
 * consent everything stays local and Listen Together is off.
 * Name/photo edits sync best-effort; a photo the server rejects
 * as explicit, or flags as possibly suggestive, is explained in
 * a dialog and never silently dropped from this phone. The name
 * greets the owner in the
 * Recap and the listening-memory notification; the bio, photo, pins,
 * and an all-time stats showcase (from the local listen history) are
 * shown here. Everything can be left empty or cleared at any time:
 * greetings fall back to the plain text and the avatar to the
 * default Pagaska logo. The logo is display-only here: saving a
 * photo to the gallery is offered only while a custom photo is
 * set, and disappears with it when the photo is removed.
 *
 * The photo follows the same pattern as the playlist cover and the
 * lock screen background: Photo Picker or camera (no broad gallery
 * permission), square crop, then a fresh JPEG written from the decoded
 * bitmap. Decoding reuses [decodeLyricsSharePhoto], which only reads
 * the EXIF orientation tag, so EXIF location/camera metadata from the
 * source photo is never carried into the saved file.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(navController: NavController) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val playerConnection = LocalPlayerConnection.current
    val windowInsets = LocalPlayerAwareWindowInsets.current
    val scope = rememberCoroutineScope()

    var savedName by remember { mutableStateOf<String?>(null) }
    // The name Listen Together rooms show for this phone: the profile
    // name, or the stable RYVN#xxxx default while no name is set.
    var listenTogetherName by remember { mutableStateOf("") }
    var savedBio by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }
    var bioDraft by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var photoBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var photoVersion by remember { mutableStateOf(0) }
    var cropBitmap by remember { mutableStateOf<Bitmap?>(null) }

    // Server profile / Privacy & Policy consent state. The short
    // anonymous id only exists after consent; before that this
    // page is local-only and offers the consent door below.
    var hasPrivacyConsent by remember { mutableStateOf(false) }
    var shortAnonymousId by remember { mutableStateOf("") }
    var showPrivacyConsent by remember { mutableStateOf(false) }
    var showFullPolicy by remember { mutableStateOf(false) }
    var showDeleteServerConfirm by remember { mutableStateOf(false) }
    var showExplicitPhotoDialog by remember { mutableStateOf(false) }
    var showSuggestivePhotoDialog by remember { mutableStateOf(false) }
    var showUncheckedPhotoDialog by remember { mutableStateOf(false) }
    var showRevokeConsentConfirm by remember { mutableStateOf(false) }
    // Last server photo-check verdict, shown honestly below so a
    // checked pass, a rejection, and a never-checked photo are
    // distinguishable in the app.
    var photoCheckStatus by remember { mutableStateOf("") }
    val serverUrl by
        rememberPreference(
            ListenTogetherServerUrlKey,
            ListenTogetherServers.defaultServerUrl,
        )
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }

    // Pinned favorites: up to three song ids in profile.json, resolved
    // against the local library database for display and playback.
    var pinnedIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var pinnedSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var pinPlayCounts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var pinPickerSlot by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(Unit) {
        val profile = withContext(Dispatchers.IO) { LocalProfile.load(context) }
        savedName = profile?.name?.takeIf { it.isNotEmpty() }
        savedBio = profile?.bio.orEmpty()
        draft = savedName.orEmpty()
        bioDraft = savedBio
        pinnedIds = profile?.pinnedSongIds.orEmpty()
        listenTogetherName = withContext(Dispatchers.IO) { LocalProfile.participantName(context) }
        hasPrivacyConsent =
            withContext(Dispatchers.IO) { LocalProfile.hasPrivacyConsent(context) }
        shortAnonymousId =
            withContext(Dispatchers.IO) { LocalProfile.shortPublicId(context) }
        photoCheckStatus = photoCheckStatusText(profile)
        loaded = true
    }

    LaunchedEffect(pinnedIds) {
        if (pinnedIds.isEmpty()) {
            pinnedSongs = emptyList()
            pinPlayCounts = emptyMap()
        } else {
            val resolved =
                withContext(Dispatchers.IO) {
                    val byId = database.getSongsByIds(pinnedIds).associateBy { it.id }
                    // Keep the pinned order, skip ids no longer in the library.
                    pinnedIds.mapNotNull { byId[it] }
                }
            pinnedSongs = resolved
            pinPlayCounts =
                pinnedIds.associateWith { songId ->
                    database.getLifetimePlayCountOrZero(songId).first()
                }
        }
    }

    val pinSavedMessage = stringResource(R.string.profile_pin_saved)

    fun updatePins(newIds: List<String>) {
        pinnedIds = newIds
        scope.launch {
            withContext(Dispatchers.IO) { LocalProfile.savePinnedSongs(context, newIds) }
            Toast.makeText(context, pinSavedMessage, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Best-effort server profile sync after a name/photo change.
     * Before Privacy & Policy consent this does nothing at all:
     * no id is created and nothing leaves the phone. A rejected
     * or flagged photo only opens its dialog when
     * [showPhotoDialogs] is set (photo changes), so a name edit
     * never nags about a photo decision still pending here.
     */
    fun syncServerProfile(
        showPhotoDialogs: Boolean,
    ) {
        scope.launch {
            val outcome =
                withContext(Dispatchers.IO) {
                    if (!LocalProfile.hasPrivacyConsent(context)) {
                        null
                    } else {
                        ServerProfile.sync(
                            context = context,
                            baseUrl = serverUrl,
                            displayName = LocalProfile.participantName(context),
                        )
                    }
                } ?: return@launch
            shortAnonymousId =
                withContext(Dispatchers.IO) { LocalProfile.shortPublicId(context) }
            photoCheckStatus =
                photoCheckStatusText(
                    withContext(Dispatchers.IO) { LocalProfile.load(context) },
                )
            if (showPhotoDialogs) {
                when (outcome.status) {
                    ServerProfile.Status.EXPLICIT_REJECTED ->
                        showExplicitPhotoDialog = true

                    ServerProfile.Status.SUGGESTIVE_WARNING ->
                        showSuggestivePhotoDialog = true

                    ServerProfile.Status.UNCHECKED ->
                        showUncheckedPhotoDialog = true

                    else -> {}
                }
            }
        }
    }

    fun playPinned(song: Song) {
        val index = pinnedSongs.indexOfFirst { it.id == song.id }
        if (index < 0) return
        playerConnection?.playQueue(
            ListQueue(
                title = context.getString(R.string.profile_pinned_title),
                items = pinnedSongs.map { it.toMediaMetadata().toMediaItem() },
                startIndex = index,
            ),
        )
    }

    // Stats showcase, all-time, from the same local history that powers
    // Stats and Recap. No new schema, nothing leaves the phone.
    val allTimeFrom = remember { LocalDateTime.of(1970, 1, 1, 0, 0) }
    val allTimeTo = remember { LocalDateTime.now().plusDays(1) }
    val totalPlays by remember(database) { database.eventCount() }
        .collectAsStateWithLifecycle(initialValue = null)
    val totalListenMs by remember(database, allTimeFrom, allTimeTo) {
        database.getTotalPlayTimeInRange(allTimeFrom, allTimeTo)
    }.collectAsStateWithLifecycle(initialValue = null)
    val uniqueSongCount by remember(database, allTimeFrom, allTimeTo) {
        database.getUniqueSongCountInRange(allTimeFrom, allTimeTo)
    }.collectAsStateWithLifecycle(initialValue = null)
    val topSongs by remember(database, allTimeFrom, allTimeTo) {
        database.mostPlayedSongsStats(
            fromTimeStamp = allTimeFrom,
            limit = 3,
            toTimeStamp = allTimeTo,
        )
    }.collectAsStateWithLifecycle(initialValue = null)
    val topArtists by remember(database, allTimeFrom, allTimeTo) {
        database.mostPlayedArtists(
            fromTimeStamp = allTimeFrom,
            limit = 3,
            toTimeStamp = allTimeTo,
        )
    }.collectAsStateWithLifecycle(initialValue = null)
    val topSongPlayCount by remember(database, topSongs) {
        database.getLifetimePlayCountOrZero(topSongs?.firstOrNull()?.id)
    }.collectAsStateWithLifecycle(initialValue = 0)

    // Reload the avatar whenever the photo is saved or removed.
    LaunchedEffect(photoVersion) {
        photoBitmap = loadProfilePhoto(context)
    }

    val savedMessage = stringResource(R.string.profile_saved)
    val clearedMessage = stringResource(R.string.profile_cleared)
    val saveFailedMessage = stringResource(R.string.profile_save_failed)
    val photoSavedMessage = stringResource(R.string.profile_photo_saved)
    val photoRemovedMessage = stringResource(R.string.profile_photo_removed)
    val photoFailedMessage = stringResource(R.string.profile_photo_failed)
    val photoSavedGalleryMessage = stringResource(R.string.profile_photo_saved_gallery)
    val photoSaveFailedMessage = stringResource(R.string.profile_photo_save_failed)

    fun applyPickedPhoto(
        uri: Uri,
        deleteSourceAfter: Boolean,
    ) {
        scope.launch {
            val bitmap = decodeLyricsSharePhoto(context, uri)
            if (deleteSourceAfter) {
                pendingCameraFile?.delete()
                pendingCameraFile = null
            }
            if (bitmap == null) {
                Toast.makeText(context, photoFailedMessage, Toast.LENGTH_SHORT).show()
            } else {
                cropBitmap = bitmap
            }
        }
    }

    val photoPickerLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) applyPickedPhoto(uri, deleteSourceAfter = false)
        }
    val cameraLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            val uri = pendingCameraUri
            pendingCameraUri = null
            if (success && uri != null) {
                applyPickedPhoto(uri, deleteSourceAfter = true)
            } else {
                pendingCameraFile?.delete()
                pendingCameraFile = null
            }
        }

    cropBitmap?.let { bitmap ->
        ProfilePhotoCropDialog(
            bitmap = bitmap,
            onDismiss = { cropBitmap = null },
            onConfirm = { transform ->
                cropBitmap = null
                scope.launch {
                    val saved = saveProfilePhoto(context, bitmap, transform)
                    if (saved) {
                        photoVersion++
                        Toast.makeText(context, photoSavedMessage, Toast.LENGTH_SHORT).show()
                        syncServerProfile(showPhotoDialogs = true)
                    } else {
                        Toast.makeText(context, photoFailedMessage, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }

    if (showPrivacyConsent) {
        PrivacyConsentDialog(
            onGranted = {
                showPrivacyConsent = false
                hasPrivacyConsent = true
                scope.launch {
                    shortAnonymousId =
                        withContext(Dispatchers.IO) { LocalProfile.shortPublicId(context) }
                }
            },
            onDeclined = { showPrivacyConsent = false },
        )
    }

    if (showFullPolicy) {
        PrivacyPolicyDialog(onDismiss = { showFullPolicy = false })
    }

    if (showExplicitPhotoDialog) {
        // The photo stays on this phone; only the server copy was
        // refused, and rooms show the Pagaska logo instead.
        DefaultDialog(
            onDismiss = { showExplicitPhotoDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.profile_photo_explicit_title),
                    fontWeight = FontWeight.Bold,
                )
            },
            buttons = {
                PagaskaTextButton(
                    onClick = {
                        showExplicitPhotoDialog = false
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageOnly,
                            ),
                        )
                    },
                ) {
                    Text(stringResource(R.string.profile_photo_change))
                }
                PagaskaTextButton(
                    onClick = {
                        showExplicitPhotoDialog = false
                        scope.launch {
                            withContext(Dispatchers.IO) { LocalProfile.deletePhoto(context) }
                            photoVersion++
                            syncServerProfile(showPhotoDialogs = false)
                        }
                    },
                ) {
                    Text(stringResource(R.string.profile_photo_use_logo))
                }
                PagaskaTextButton(onClick = { showExplicitPhotoDialog = false }) {
                    Text(
                        text = stringResource(R.string.profile_photo_keep_local),
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
        ) {
            Text(
                text = stringResource(R.string.profile_photo_explicit_message),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    if (showSuggestivePhotoDialog) {
        DefaultDialog(
            onDismiss = { showSuggestivePhotoDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.profile_photo_suggestive_title),
                    fontWeight = FontWeight.Bold,
                )
            },
            buttons = {
                PagaskaTextButton(
                    onClick = {
                        showSuggestivePhotoDialog = false
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageOnly,
                            ),
                        )
                    },
                ) {
                    Text(stringResource(R.string.profile_photo_change))
                }
                PagaskaTextButton(
                    onClick = {
                        showSuggestivePhotoDialog = false
                        scope.launch {
                            withContext(Dispatchers.IO) { LocalProfile.deletePhoto(context) }
                            photoVersion++
                            syncServerProfile(showPhotoDialogs = false)
                        }
                    },
                ) {
                    Text(stringResource(R.string.profile_photo_use_logo))
                }
                PagaskaTextButton(onClick = { showSuggestivePhotoDialog = false }) {
                    Text(
                        text = stringResource(R.string.profile_photo_keep_local),
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
        ) {
            Text(
                text =
                    "The server check refused this photo as too revealing, so it was " +
                        "not uploaded and rooms will show the Pagaska logo instead. " +
                        "The photo itself stays on this phone exactly as it is; " +
                        "only the server copy was refused.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    if (showUncheckedPhotoDialog) {
        // Fail-closed: the check could not run, so the photo was
        // not uploaded and cannot appear in a room yet.
        DefaultDialog(
            onDismiss = { showUncheckedPhotoDialog = false },
            title = {
                Text(
                    text = "Photo not checked yet",
                    fontWeight = FontWeight.Bold,
                )
            },
            buttons = {
                PagaskaTextButton(
                    onClick = {
                        showUncheckedPhotoDialog = false
                        syncServerProfile(showPhotoDialogs = true)
                    },
                ) {
                    Text("Check again")
                }
                PagaskaTextButton(onClick = { showUncheckedPhotoDialog = false }) {
                    Text(
                        text = stringResource(R.string.profile_photo_keep_local),
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
        ) {
            Text(
                text =
                    "The server could not check this photo right now, so it was not " +
                        "uploaded and rooms will show the Pagaska logo until a check " +
                        "succeeds. The photo itself stays on this phone.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    if (showRevokeConsentConfirm) {
        DefaultDialog(
            onDismiss = { showRevokeConsentConfirm = false },
            title = {
                Text(
                    text = "Stop sharing and go local-only?",
                    fontWeight = FontWeight.Bold,
                )
            },
            buttons = {
                PagaskaTextButton(onClick = { showRevokeConsentConfirm = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
                PagaskaTextButton(
                    onClick = {
                        showRevokeConsentConfirm = false
                        scope.launch {
                            val deleted =
                                withContext(Dispatchers.IO) {
                                    val ok = ServerProfile.deleteServerProfile(context, serverUrl)
                                    // Revoke either way: consent and the
                                    // anonymous identity are forgotten, so
                                    // nothing re-uploads on the next room.
                                    LocalProfile.revokePrivacyConsent(context)
                                    ok
                                }
                            hasPrivacyConsent = false
                            shortAnonymousId = ""
                            photoCheckStatus = ""
                            Toast
                                .makeText(
                                    context,
                                    if (deleted) {
                                        "Server profile deleted. You are local-only now."
                                    } else {
                                        "You are local-only now. The server copy could " +
                                            "not be deleted and will expire on its own."
                                    },
                                    Toast.LENGTH_LONG,
                                ).show()
                        }
                    },
                    destructive = true,
                ) {
                    Text(
                        text = "Stop sharing",
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
        ) {
            Text(
                text =
                    "This deletes your name and photo copy from the Pagaska server, " +
                        "turns Listen Together off, and forgets the anonymous identity " +
                        "on this phone. Your local profile, photo, and pins stay. " +
                        "You can agree again later here.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    if (showDeleteServerConfirm) {
        val deletedMessage = stringResource(R.string.profile_server_deleted)
        val deleteFailedMessage = stringResource(R.string.profile_server_delete_failed)
        DefaultDialog(
            onDismiss = { showDeleteServerConfirm = false },
            title = {
                Text(
                    text = stringResource(R.string.profile_server_delete_title),
                    fontWeight = FontWeight.Bold,
                )
            },
            buttons = {
                PagaskaTextButton(onClick = { showDeleteServerConfirm = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
                PagaskaTextButton(
                    onClick = {
                        showDeleteServerConfirm = false
                        scope.launch {
                            val deleted =
                                withContext(Dispatchers.IO) {
                                    ServerProfile.deleteServerProfile(context, serverUrl)
                                }
                            Toast
                                .makeText(
                                    context,
                                    if (deleted) deletedMessage else deleteFailedMessage,
                                    Toast.LENGTH_SHORT,
                                ).show()
                        }
                    },
                    destructive = true,
                ) {
                    Text(
                        text = stringResource(R.string.profile_server_delete),
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
        ) {
            Text(
                text =
                    stringResource(R.string.profile_server_delete_message) +
                        " Your consent stays on, so creating or joining a room " +
                        "uploads your name and photo again. To stop sharing " +
                        "for good, use \"Stop sharing\" instead.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    pinPickerSlot?.let { slot ->
        PinSongPickerDialog(
            database = database,
            onDismiss = { pinPickerSlot = null },
            onPick = { songId ->
                pinPickerSlot = null
                val next = pinnedIds.filter { it != songId }.toMutableList()
                next.add(slot.coerceIn(0, next.size), songId)
                updatePins(next.take(LocalProfile.MAX_PINNED_SONGS))
            },
        )
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
    ) {
        TopAppBar(
            title = { Text(stringResource(R.string.profile_title), fontWeight = FontWeight.Bold) },
            navigationIcon = {
                IconButton(onClick = navController::navigateUp, onLongClick = navController::backToMain) {
                    Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
                }
            },
        )

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header sticker, same quiet Neo language as the
            // "Lyrics unavailable" panel: avatar photo (or the
            // default Pagaska logo), greeting, and the bio.
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .graphicsLayer { rotationZ = -1f }
                        .neoPanel(surface = NeoBrutalismPalette.Yellow)
                        .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier =
                            Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(
                                    if (photoBitmap != null) {
                                        NeoBrutalismPalette.Pink
                                    } else {
                                        // Paper behind the navy logo so
                                        // it stays readable on yellow.
                                        NeoBrutalismPalette.Panel
                                    },
                                )
                                .border(NeoBrutalismMetrics.Border, NeoBrutalismPalette.Ink, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        val photo = photoBitmap
                        if (photo != null) {
                            Image(
                                bitmap = photo.asImageBitmap(),
                                contentDescription =
                                    stringResource(R.string.profile_photo_desc),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            // Default avatar until a custom photo is
                            // set. Display-only: no save, download,
                            // or share action exists for the logo.
                            Image(
                                painter = painterResource(R.drawable.pagaska_logo),
                                contentDescription =
                                    stringResource(R.string.profile_default_avatar_desc),
                                contentScale = ContentScale.Fit,
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .padding(5.dp),
                            )
                        }
                    }
                    Spacer(Modifier.size(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text =
                                if (savedName != null) {
                                    stringResource(R.string.profile_greeting, savedName.orEmpty())
                                } else {
                                    stringResource(R.string.profile_greeting_empty)
                                },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = NeoBrutalismPalette.Ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text =
                                savedBio.ifEmpty {
                                    stringResource(R.string.profile_subtitle)
                                },
                            style = MaterialTheme.typography.bodyMedium,
                            color = NeoBrutalismPalette.Ink,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(14.dp)
                            .background(NeoBrutalismPalette.Lime)
                            .border(NeoBrutalismMetrics.Border, NeoBrutalismPalette.Ink),
                )
            }

            PinnedFavoritesPanel(
                pinnedIds = pinnedIds,
                pinnedSongs = pinnedSongs,
                playCounts = pinPlayCounts,
                enabled = loaded,
                onPlay = ::playPinned,
                onChoose = { slot -> pinPickerSlot = slot },
                onRemove = { slot ->
                    updatePins(pinnedIds.filterIndexed { index, _ -> index != slot })
                },
            )

            ProfileStatsPanel(
                totalPlays = totalPlays,
                totalListenMs = totalListenMs,
                uniqueSongCount = uniqueSongCount,
                topSongTitle = topSongs?.firstOrNull()?.title,
                topSongArtist =
                    topSongs?.firstOrNull()?.let { top ->
                        top.artistName ?: top.artists.joinToString { it.name }
                    },
                topSongPlayCount = topSongPlayCount,
                topArtistName = topArtists?.firstOrNull()?.artist?.name,
                onOpenRecap = { navController.navigate("recap") },
                onOpenStats = { navController.navigate("stats") },
            )

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .neoPanel()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.profile_photo_label),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PagaskaOutlinedButton(
                        onClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly,
                                ),
                            )
                        },
                        enabled = loaded,
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (photoBitmap != null) {
                                        R.string.profile_photo_change
                                    } else {
                                        R.string.profile_photo_choose
                                    },
                                ),
                        )
                    }
                    PagaskaOutlinedButton(
                        onClick = {
                            runCatching {
                                val file = File(context.cacheDir, "profile_camera.jpg")
                                val uri =
                                    FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.FileProvider",
                                        file,
                                    )
                                pendingCameraFile = file
                                pendingCameraUri = uri
                                cameraLauncher.launch(uri)
                            }.onFailure {
                                Toast
                                    .makeText(context, photoFailedMessage, Toast.LENGTH_SHORT)
                                    .show()
                            }
                        },
                        enabled = loaded,
                    ) {
                        Text(text = stringResource(R.string.profile_photo_take))
                    }
                    if (photoBitmap != null) {
                        // Saving exists only for a custom photo; with
                        // the default logo this button is absent.
                        PagaskaOutlinedButton(
                            onClick = {
                                scope.launch {
                                    val saved =
                                        withContext(Dispatchers.IO) {
                                            RoomAvatar.saveOwnCustomPhotoToGallery(context)
                                        }
                                    Toast
                                        .makeText(
                                            context,
                                            if (saved) {
                                                photoSavedGalleryMessage
                                            } else {
                                                photoSaveFailedMessage
                                            },
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                }
                            },
                            enabled = loaded,
                        ) {
                            Text(text = stringResource(R.string.profile_photo_save_gallery))
                        }
                        PagaskaOutlinedButton(
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        LocalProfile.deletePhoto(context)
                                    }
                                    photoVersion++
                                    Toast
                                        .makeText(
                                            context,
                                            photoRemovedMessage,
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    syncServerProfile(showPhotoDialogs = false)
                                }
                            },
                            enabled = loaded,
                            destructive = true,
                        ) {
                            Text(text = stringResource(R.string.profile_photo_remove))
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.profile_photo_room_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = stringResource(R.string.profile_name_label),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(LocalProfile.MAX_NAME_LENGTH) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = loaded,
                    placeholder = { Text(stringResource(R.string.profile_name_hint)) },
                    supportingText = {
                        Text(
                            stringResource(
                                R.string.profile_name_counter,
                                draft.trim().length,
                                LocalProfile.MAX_NAME_LENGTH,
                            ),
                        )
                    },
                )

                if (listenTogetherName.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.profile_listen_together_name, listenTogetherName),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.profile_listen_together_name_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text = stringResource(R.string.profile_bio_label),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                OutlinedTextField(
                    value = bioDraft,
                    onValueChange = { bioDraft = it.take(LocalProfile.MAX_BIO_LENGTH) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4,
                    enabled = loaded,
                    placeholder = { Text(stringResource(R.string.profile_bio_hint)) },
                    supportingText = {
                        Text(
                            stringResource(
                                R.string.profile_name_counter,
                                bioDraft.length,
                                LocalProfile.MAX_BIO_LENGTH,
                            ),
                        )
                    },
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PagaskaTextButton(
                        onClick = {
                            scope.launch {
                                val stored =
                                    withContext(Dispatchers.IO) {
                                        LocalProfile.save(context, draft, bioDraft)
                                    }
                                val cleared =
                                    draft.isBlank() && bioDraft.isBlank()
                                if (stored != null || cleared) {
                                    savedName = stored?.name?.takeIf { it.isNotEmpty() }
                                    savedBio = stored?.bio.orEmpty()
                                    draft = savedName.orEmpty()
                                    bioDraft = savedBio
                                    listenTogetherName =
                                        withContext(Dispatchers.IO) { LocalProfile.participantName(context) }
                                    syncServerProfile(showPhotoDialogs = false)
                                }
                                Toast
                                    .makeText(
                                        context,
                                        when {
                                            cleared -> clearedMessage
                                            stored != null -> savedMessage
                                            else -> saveFailedMessage
                                        },
                                        Toast.LENGTH_SHORT,
                                    ).show()
                            }
                        },
                        enabled = loaded,
                    ) {
                        Text(
                            text = stringResource(R.string.profile_save),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (savedName != null || savedBio.isNotEmpty()) {
                        PagaskaOutlinedButton(
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        LocalProfile.save(context, "", "")
                                    }
                                    savedName = null
                                    savedBio = ""
                                    draft = ""
                                    bioDraft = ""
                                    listenTogetherName =
                                        withContext(Dispatchers.IO) { LocalProfile.participantName(context) }
                                    syncServerProfile(showPhotoDialogs = false)
                                    Toast
                                        .makeText(context, clearedMessage, Toast.LENGTH_SHORT)
                                        .show()
                                }
                            },
                            enabled = loaded,
                        ) {
                            Text(text = stringResource(R.string.profile_clear))
                        }
                    }
                }
            }

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .neoPanel()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.profile_server_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.profile_server_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (hasPrivacyConsent) {
                    if (shortAnonymousId.isNotEmpty()) {
                        Text(
                            text =
                                stringResource(
                                    R.string.profile_server_id,
                                    shortAnonymousId,
                                ),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PagaskaOutlinedButton(
                            onClick = { showFullPolicy = true },
                            enabled = loaded,
                        ) {
                            Text(text = stringResource(R.string.privacy_consent_read_full))
                        }
                        PagaskaOutlinedButton(
                            onClick = { showDeleteServerConfirm = true },
                            enabled = loaded,
                            destructive = true,
                        ) {
                            Text(text = stringResource(R.string.profile_server_delete))
                        }
                        PagaskaOutlinedButton(
                            onClick = { showRevokeConsentConfirm = true },
                            enabled = loaded,
                            destructive = true,
                        ) {
                            Text(text = "Stop sharing")
                        }
                    }
                    if (photoCheckStatus.isNotEmpty()) {
                        Text(
                            text = photoCheckStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.profile_server_not_consented),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PagaskaOutlinedButton(
                            onClick = { showPrivacyConsent = true },
                            enabled = loaded,
                        ) {
                            Text(text = stringResource(R.string.profile_server_agree))
                        }
                        PagaskaOutlinedButton(
                            onClick = { showFullPolicy = true },
                            enabled = loaded,
                        ) {
                            Text(text = stringResource(R.string.privacy_consent_read_full))
                        }
                    }
                }
            }

            Text(
                text = stringResource(R.string.profile_local_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

/** Longest edge of the saved profile photo; plenty for an avatar. */
private const val PROFILE_PHOTO_MAX_DIMENSION = 512

/**
 * Crops [bitmap] to the square window described by [transform] (same
 * cover-fill geometry as the playlist cover crop, aspect 1:1), scales
 * it down to at most [PROFILE_PHOTO_MAX_DIMENSION]px, and writes it as
 * a fresh JPEG to `filesDir/profile_photo.jpg`. Because the file is
 * re-encoded from the decoded bitmap, no EXIF metadata (location,
 * camera, timestamps) from the source photo is carried over. Returns
 * false on failure and leaves any previous photo untouched (write to
 * temp, then rename).
 */
private suspend fun saveProfilePhoto(
    context: Context,
    bitmap: Bitmap,
    transform: LyricsPhotoTransform,
): Boolean =
    withContext(Dispatchers.IO) {
        runCatching {
            val clamped = transform.clampedFor(bitmap.width, bitmap.height, 1f)
            val (widthFraction, heightFraction) =
                lyricsPhotoDisplayFractions(bitmap.width, bitmap.height, 1f, clamped.zoom)
            val visibleWidth = 1f / widthFraction
            val visibleHeight = 1f / heightFraction
            val left = (0.5f - visibleWidth / 2f - clamped.offsetX / widthFraction)
                .coerceIn(0f, 1f - visibleWidth)
            val top = (0.5f - visibleHeight / 2f - clamped.offsetY / heightFraction)
                .coerceIn(0f, 1f - visibleHeight)
            val cropWidth = (bitmap.width * visibleWidth).roundToInt().coerceIn(1, bitmap.width)
            val cropHeight = (bitmap.height * visibleHeight).roundToInt().coerceIn(1, bitmap.height)
            val cropX = (bitmap.width * left).roundToInt().coerceIn(0, bitmap.width - cropWidth)
            val cropY = (bitmap.height * top).roundToInt().coerceIn(0, bitmap.height - cropHeight)

            var cropped = Bitmap.createBitmap(bitmap, cropX, cropY, cropWidth, cropHeight)
            val longest = maxOf(cropped.width, cropped.height)
            if (longest > PROFILE_PHOTO_MAX_DIMENSION) {
                val scale = PROFILE_PHOTO_MAX_DIMENSION.toFloat() / longest.toFloat()
                val scaled =
                    Bitmap.createScaledBitmap(
                        cropped,
                        (cropped.width * scale).roundToInt().coerceAtLeast(1),
                        (cropped.height * scale).roundToInt().coerceAtLeast(1),
                        true,
                    )
                if (scaled !== cropped) cropped.recycle()
                cropped = scaled
            }

            val target = LocalProfile.photoFile(context)
            val temp = File(target.parentFile, "${target.name}.tmp")
            val written =
                FileOutputStream(temp).use { out ->
                    cropped.compress(Bitmap.CompressFormat.JPEG, 90, out)
                }
            cropped.recycle()
            if (!written) {
                temp.delete()
                return@runCatching false
            }
            if (target.exists()) target.delete()
            temp.renameTo(target)
        }.getOrDefault(false)
    }

/** Loads the saved profile photo downsampled, or null when absent. */
private suspend fun loadProfilePhoto(context: Context): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val file = LocalProfile.photoFile(context)
            if (!file.isFile || file.length() == 0L) return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sampleSize = 1
            while (max(bounds.outWidth, bounds.outHeight) / sampleSize > PROFILE_PHOTO_MAX_DIMENSION) {
                sampleSize *= 2
            }
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        }.getOrNull()
    }

/**
 * Simple square crop for the profile photo: drag to pan, pinch to zoom
 * (1-4x cover-fill, clamped so no empty edge shows). Same interaction
 * as the playlist cover crop; content-sized so it fits 360dp and
 * split-screen widths.
 */
/**
 * Honest one-line server photo-check status for the server panel:
 * checked-and-passed, rejected, or never checked (rooms show the
 * logo in the last two cases). Empty before consent / first sync.
 */
private fun photoCheckStatusText(profile: LocalProfile.Profile?): String =
    when {
        profile == null || profile.privacyConsentVersion <= 0 -> ""
        profile.nsfwVerdict == "explicit" || profile.nsfwVerdict == "suggestive" ->
            "Photo check: refused by the server. Rooms show the Pagaska logo; " +
                "your photo stays on this phone."
        profile.nsfwChecked && profile.avatarKind == "custom" ->
            "Photo check: passed. Rooms can show your photo."
        profile.avatarKind == "custom" ->
            "Photo check: not checked yet. Rooms show the Pagaska logo until " +
                "the check succeeds."
        profile.nsfwVerdict == "logo" || profile.avatarKind == "logo" ->
            "Photo check: no custom photo on the server. Rooms show the Pagaska logo."
        else -> ""
    }

@Composable
private fun ProfilePhotoCropDialog(
    bitmap: Bitmap,
    onDismiss: () -> Unit,
    onConfirm: (LyricsPhotoTransform) -> Unit,
) {
    var transform by remember(bitmap) { mutableStateOf(LyricsPhotoTransform()) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    DefaultDialog(
        onDismiss = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.profile_photo_crop),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        buttons = {
            PagaskaTextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
            PagaskaTextButton(onClick = { onConfirm(transform) }) {
                Text(text = stringResource(R.string.profile_photo_use))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.profile_photo_crop_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
        )
        Box(
            modifier =
                Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clipToBounds()
                    .onSizeChanged { boxSize = it }
                    .pointerInput(bitmap) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val width = boxSize.width.coerceAtLeast(1).toFloat()
                            val height = boxSize.height.coerceAtLeast(1).toFloat()
                            transform =
                                transform
                                    .copy(
                                        zoom = transform.zoom * zoom,
                                        offsetX = transform.offsetX + pan.x / width,
                                        offsetY = transform.offsetY + pan.y / height,
                                    ).clampedFor(bitmap.width, bitmap.height, 1f)
                        }
                    },
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = transform.zoom
                            scaleY = transform.zoom
                            translationX = transform.offsetX * boxSize.width
                            translationY = transform.offsetY * boxSize.height
                        },
            )
        }
    }
}

/**
 * Pinned favorites: three slots, like spotif's profile pins. A filled
 * slot shows cover, title, artist, and the personal "You xN" play
 * count; tapping it plays the pinned songs as a queue from that song.
 * An empty slot is an honest invitation, not a fake song. Change and
 * remove live on the row so the showcase stays one tap deep.
 */
@Composable
private fun PinnedFavoritesPanel(
    pinnedIds: List<String>,
    pinnedSongs: List<Song>,
    playCounts: Map<String, Int>,
    enabled: Boolean,
    onPlay: (Song) -> Unit,
    onChoose: (Int) -> Unit,
    onRemove: (Int) -> Unit,
) {
    val songsById = remember(pinnedSongs) { pinnedSongs.associateBy { it.id } }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .neoPanel(shadow = NeoBrutalismPalette.Pink)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(R.drawable.favorite),
                contentDescription = null,
                tint = neoPrimaryTextColor(),
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.profile_pinned_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        Text(
            text = stringResource(R.string.profile_pinned_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        repeat(LocalProfile.MAX_PINNED_SONGS) { slot ->
            val songId = pinnedIds.getOrNull(slot)
            val song = songId?.let { songsById[it] }
            when {
                song != null ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = enabled) { onPlay(song) }
                                .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = song.song.thumbnailUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier =
                                Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                                    .background(NeoBrutalismPalette.Yellow)
                                    .border(
                                        NeoBrutalismMetrics.Border,
                                        NeoBrutalismPalette.Ink,
                                        RoundedCornerShape(NeoBrutalismMetrics.Corner),
                                    ),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = song.song.title,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val artistLine = song.artists.joinToString { it.name }
                            if (artistLine.isNotBlank()) {
                                Text(
                                    text = artistLine,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val playCount = playCounts[song.id] ?: 0
                            if (playCount > 0) {
                                Text(
                                    text = stringResource(R.string.you_played_times, playCount),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Bold,
                                    color = neoPrimaryTextColor(),
                                )
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            PagaskaTextButton(
                                onClick = { onChoose(slot) },
                                enabled = enabled,
                            ) {
                                Text(text = stringResource(R.string.profile_pin_change))
                            }
                            PagaskaTextButton(
                                onClick = { onRemove(slot) },
                                enabled = enabled,
                                destructive = true,
                            ) {
                                Text(text = stringResource(R.string.profile_pin_remove))
                            }
                        }
                    }

                songId != null ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.profile_pin_missing),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        PagaskaTextButton(
                            onClick = { onChoose(slot) },
                            enabled = enabled,
                        ) {
                            Text(text = stringResource(R.string.profile_pin_change))
                        }
                        PagaskaTextButton(
                            onClick = { onRemove(slot) },
                            enabled = enabled,
                            destructive = true,
                        ) {
                            Text(text = stringResource(R.string.profile_pin_remove))
                        }
                    }

                else ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .neoPanel(
                                    shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
                                )
                                .clickable(enabled = enabled) { onChoose(slot) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(NeoBrutalismPalette.Lime)
                                    .border(
                                        NeoBrutalismMetrics.Border,
                                        NeoBrutalismPalette.Ink,
                                        CircleShape,
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(R.drawable.add),
                                contentDescription = null,
                                tint = NeoBrutalismPalette.Ink,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.profile_pin_empty),
                            fontWeight = FontWeight.Bold,
                        )
                    }
            }
        }
    }
}

/**
 * Stats showcase: all-time totals from the local listen history, top
 * song with its personal "You xN" count, and top artist. Quiet Neo
 * panel in the Lyrics Unavailable sticker language; the full story
 * stays one tap away in Recap and Stats.
 */
@Composable
private fun ProfileStatsPanel(
    totalPlays: Int?,
    totalListenMs: Long?,
    uniqueSongCount: Int?,
    topSongTitle: String?,
    topSongArtist: String?,
    topSongPlayCount: Int,
    topArtistName: String?,
    onOpenRecap: () -> Unit,
    onOpenStats: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .neoPanel(shadow = NeoBrutalismPalette.Lime)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(R.drawable.stats),
                contentDescription = null,
                tint = neoPrimaryTextColor(),
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.profile_stats_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }

        if ((totalPlays ?: 0) == 0 && (totalListenMs ?: 0L) == 0L) {
            Text(
                text = stringResource(R.string.profile_stats_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ProfileStatNumber(
                    value = (totalPlays ?: 0).toString(),
                    label = stringResource(R.string.profile_stats_plays),
                    modifier = Modifier.weight(1f),
                )
                ProfileStatNumber(
                    value = formatProfileListenTime(totalListenMs ?: 0L),
                    label = stringResource(R.string.profile_stats_time),
                    modifier = Modifier.weight(1f),
                )
                ProfileStatNumber(
                    value = (uniqueSongCount ?: 0).toString(),
                    label = stringResource(R.string.profile_stats_songs),
                    modifier = Modifier.weight(1f),
                )
            }

            if (!topSongTitle.isNullOrBlank()) {
                Column {
                    Text(
                        text = stringResource(R.string.profile_stats_top_song),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val youTimes =
                        if (topSongPlayCount > 0) {
                            stringResource(R.string.you_played_times, topSongPlayCount)
                        } else {
                            null
                        }
                    Text(
                        text =
                            buildString {
                                append(topSongTitle)
                                if (!topSongArtist.isNullOrBlank()) {
                                    append(" — ")
                                    append(topSongArtist)
                                }
                                if (youTimes != null) {
                                    append(" · ")
                                    append(youTimes)
                                }
                            },
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!topArtistName.isNullOrBlank()) {
                Column {
                    Text(
                        text = stringResource(R.string.profile_stats_top_artist),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = topArtistName,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PagaskaTextButton(onClick = onOpenRecap) {
                Text(
                    text = stringResource(R.string.profile_stats_open_recap),
                    fontWeight = FontWeight.Bold,
                )
            }
            PagaskaTextButton(onClick = onOpenStats) {
                Text(text = stringResource(R.string.recap_open_stats))
            }
        }
    }
}

@Composable
private fun ProfileStatNumber(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        // Long values (e.g. "284 h 4 min") shrink instead of truncating
        // to "284 H 4…" in their third-of-the-row column.
        val valueSize =
            when {
                value.length <= 5 -> 24.sp
                value.length <= 7 -> 20.sp
                value.length <= 9 -> 17.sp
                else -> 15.sp
            }
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall.copy(fontSize = valueSize),
            fontWeight = FontWeight.Bold,
            color = neoPrimaryTextColor(),
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun formatProfileListenTime(totalMs: Long): String {
    val minutes = totalMs / 60_000
    return if (minutes >= 120) {
        val hours = minutes / 60
        val rest = minutes % 60
        if (rest == 0L) "$hours h" else "$hours h $rest min"
    } else {
        "$minutes min"
    }
}

private data class PinCandidate(
    val id: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
)

/**
 * Song picker for a pinned slot. Candidates come only from this
 * phone: most played (history) first, then liked, then the library,
 * de-duplicated and searchable. Nothing is fetched online.
 */
@Composable
private fun PinSongPickerDialog(
    database: MusicDatabase,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val allTimeFrom = remember { LocalDateTime.of(1970, 1, 1, 0, 0) }
    val allTimeTo = remember { LocalDateTime.now().plusDays(1) }
    val mostPlayed by remember(database, allTimeFrom, allTimeTo) {
        database.mostPlayedSongsStats(
            fromTimeStamp = allTimeFrom,
            limit = 30,
            toTimeStamp = allTimeTo,
        )
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val liked by remember(database) { database.likedSongsByNameAsc() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val library by remember(database) { database.songsByNameAsc() }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val candidates =
        remember(mostPlayed, liked, library, query) {
            val fromHistory =
                mostPlayed.map { stats ->
                    PinCandidate(
                        id = stats.id,
                        title = stats.title,
                        artist = stats.artistName ?: stats.artists.joinToString { it.name },
                        thumbnailUrl = stats.thumbnailUrl,
                    )
                }
            fun Song.toCandidate() =
                PinCandidate(
                    id = id,
                    title = song.title,
                    artist = artists.joinToString { it.name },
                    thumbnailUrl = song.thumbnailUrl,
                )
            (fromHistory + liked.map { it.toCandidate() } + library.map { it.toCandidate() })
                .distinctBy { it.id }
                .filter { candidate ->
                    query.isBlank() ||
                        candidate.title.contains(query, ignoreCase = true) ||
                        candidate.artist.contains(query, ignoreCase = true)
                }
                .take(50)
        }

    DefaultDialog(
        onDismiss = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.profile_pin_choose_title),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        buttons = {
            PagaskaTextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.profile_pin_search_hint)) },
        )
        Spacer(Modifier.height(8.dp))
        if (candidates.isEmpty()) {
            Text(
                text = stringResource(R.string.profile_pin_no_candidates),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                candidates.forEach { candidate ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onPick(candidate.id) }
                                .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = candidate.thumbnailUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                                    .background(NeoBrutalismPalette.Yellow)
                                    .border(
                                        NeoBrutalismMetrics.Border,
                                        NeoBrutalismPalette.Ink,
                                        RoundedCornerShape(NeoBrutalismMetrics.Corner),
                                    ),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = candidate.title,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (candidate.artist.isNotBlank()) {
                                Text(
                                    text = candidate.artist,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
