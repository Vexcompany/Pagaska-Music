/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.memory.MemoryDay
import com.metrolist.music.memory.MemoryKind
import com.metrolist.music.memory.MemoryTimeMachine
import com.metrolist.music.profile.LocalProfile
import com.metrolist.music.models.toMediaMetadata
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.PagaskaTextButton
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.neoPanel
import com.metrolist.music.ui.utils.backToMain
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Mesin Waktu Suara screen: one past day of listening, played back in the
 * order it happened. Opened from the memory notification (with the exact
 * day) or from Top Feature (today's memory, found on the spot). Everything
 * is read from the local history database; nothing leaves the phone.
 *
 * The look follows the Lyrics Unavailable sticker Vex picked as the Neo
 * Brutalism reference: sparse elements, one yellow panel, hard border and
 * shadow, a slight tilt, two small accents. Nothing more.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(
    navController: NavController,
    epochDay: Long = -1L,
) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val playerConnection = LocalPlayerConnection.current
    val windowInsets = LocalPlayerAwareWindowInsets.current

    var memory by remember { mutableStateOf<MemoryDay?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var profileName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        profileName =
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalProfile.nameOrNull(context)
            }
    }

    LaunchedEffect(database, epochDay) {
        memory =
            if (epochDay >= 0L) {
                MemoryTimeMachine.loadMemoryDay(database, LocalDate.ofEpochDay(epochDay))
                    ?: MemoryTimeMachine.findMemory(database)
            } else {
                MemoryTimeMachine.findMemory(database)
            }
        loaded = true
    }

    fun playFrom(index: Int) {
        val day = memory ?: return
        playerConnection?.playQueue(
            ListQueue(
                title = context.getString(R.string.memory_title),
                items = day.events.map { it.song.toMediaMetadata().toMediaItem() },
                startIndex = index,
            ),
        )
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
    ) {
        TopAppBar(
            title = { Text(stringResource(R.string.memory_title), fontWeight = FontWeight.Bold) },
            navigationIcon = {
                IconButton(onClick = navController::navigateUp, onLongClick = navController::backToMain) {
                    Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
                }
            },
        )

        val day = memory
        when {
            !loaded -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.memory_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            day == null -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier =
                            Modifier
                                .graphicsLayer { rotationZ = -2f }
                                .neoPanel(surface = NeoBrutalismPalette.Yellow)
                                .padding(horizontal = 24.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(R.string.memory_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = NeoBrutalismPalette.Ink,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.memory_empty_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = NeoBrutalismPalette.Ink,
                        )
                    }
                }
            }

            else -> {
                val dateLabel =
                    remember(day.date) {
                        day.date.format(
                            DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.getDefault()),
                        )
                    }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding =
                        androidx.compose.foundation.layout.PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = 24.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "memory_header") {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer { rotationZ = -1f }
                                    .neoPanel(surface = NeoBrutalismPalette.Yellow)
                                    .padding(horizontal = 20.dp, vertical = 18.dp),
                        ) {
                            Column {
                                Text(
                                    text =
                                        if (profileName != null) {
                                            stringResource(
                                                if (day.kind == MemoryKind.LAST_YEAR) {
                                                    R.string.memory_header_year_named
                                                } else {
                                                    R.string.memory_header_month_named
                                                },
                                                profileName.orEmpty(),
                                            )
                                        } else {
                                            stringResource(
                                                if (day.kind == MemoryKind.LAST_YEAR) {
                                                    R.string.memory_header_year
                                                } else {
                                                    R.string.memory_header_month
                                                },
                                            )
                                        },
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = NeoBrutalismPalette.Ink,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = dateLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = NeoBrutalismPalette.Ink,
                                )
                                Spacer(Modifier.height(12.dp))
                                PagaskaTextButton(onClick = { playFrom(0) }) {
                                    Icon(
                                        painterResource(R.drawable.play),
                                        contentDescription = null,
                                        tint = NeoBrutalismPalette.Ink,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.memory_play_all),
                                        fontWeight = FontWeight.Bold,
                                        color = NeoBrutalismPalette.Ink,
                                    )
                                }
                            }
                            Box(
                                modifier =
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .size(14.dp)
                                        .background(NeoBrutalismPalette.Pink)
                                        .border(NeoBrutalismMetrics.Border, NeoBrutalismPalette.Ink),
                            )
                        }
                    }

                    itemsIndexed(day.events, key = { _, event -> event.song.id }) { index, event ->
                        val song = event.song
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .neoPanel()
                                    .clickable { playFrom(index) }
                                    .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AsyncImage(
                                model = song.thumbnailUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier =
                                    Modifier
                                        .size(52.dp)
                                        .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                                        .border(
                                            NeoBrutalismMetrics.Border,
                                            MaterialTheme.colorScheme.onSurface,
                                            RoundedCornerShape(NeoBrutalismMetrics.Corner),
                                        ),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = song.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = song.orderedArtists.joinToString(", ") { it.name },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text =
                                    remember(event.event.timestamp) {
                                        event.event.timestamp.format(
                                            DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()),
                                        )
                                    },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
