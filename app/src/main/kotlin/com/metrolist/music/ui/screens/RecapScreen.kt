/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.profile.LocalProfile
import com.metrolist.music.R
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.PagaskaTextButton
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.neoPanel
import com.metrolist.music.ui.theme.neoPrimaryTextColor
import com.metrolist.music.ui.theme.neoSecondaryTextColor
import com.metrolist.music.ui.theme.neoTertiaryTextColor
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.ComposeToImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private enum class RecapPeriod {
    MONTH,
    YEAR,
}

private data class RecapRange(
    val from: LocalDateTime,
    val to: LocalDateTime,
    val label: String,
)

private fun recapRange(
    period: RecapPeriod,
    offset: Int,
): RecapRange =
    when (period) {
        RecapPeriod.MONTH -> {
            val month = YearMonth.now().plusMonths(offset.toLong())
            RecapRange(
                from = month.atDay(1).atStartOfDay().minusSeconds(1),
                to = month.plusMonths(1).atDay(1).atStartOfDay().minusSeconds(1),
                label = month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())),
            )
        }

        RecapPeriod.YEAR -> {
            val year = LocalDateTime.now().year + offset
            RecapRange(
                from = LocalDateTime.of(year, 1, 1, 0, 0).minusSeconds(1),
                to = LocalDateTime.of(year + 1, 1, 1, 0, 0).minusSeconds(1),
                label = year.toString(),
            )
        }
    }

private fun formatListenTime(totalMs: Long): String {
    val minutes = totalMs / 60_000
    return if (minutes >= 120) {
        val hours = minutes / 60
        val rest = minutes % 60
        if (rest == 0L) "$hours h" else "$hours h $rest min"
    } else {
        "$minutes min"
    }
}

/**
 * Recap Mesin Waktu: a month/year time-machine recap built entirely on
 * the local listen history that already powers Stats and Wrapped (the
 * `event` table: timestamp + playTime per play). No new schema, no
 * network, nothing leaves the phone. Calendar boundaries are local
 * (events are stamped with LocalDateTime.now()), so "last month" means
 * the calendar month, not a rolling 30 days like the old Stats chips.
 * There is no mood/genre data in the library, so instead of inventing
 * a "galau" ranking the night card ranks songs actually played late
 * (22:00-04:00) from their timestamps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecapScreen(navController: NavController) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val windowInsets = LocalPlayerAwareWindowInsets.current
    val scope = rememberCoroutineScope()

    // Local profile name for the personal greeting; null = plain header.
    var profileName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        profileName = withContext(Dispatchers.IO) { LocalProfile.nameOrNull(context) }
    }

    var period by rememberSaveable { mutableStateOf(RecapPeriod.MONTH) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    val range = remember(period, offset) { recapRange(period, offset) }
    val previousRange = remember(period, offset) { recapRange(period, offset - 1) }

    val topSongs by remember(database, range) {
        database.mostPlayedSongsStats(
            fromTimeStamp = range.from,
            limit = 5,
            toTimeStamp = range.to,
        )
    }.collectAsStateWithLifecycle(initialValue = null)
    val topArtists by remember(database, range) {
        database.mostPlayedArtists(
            fromTimeStamp = range.from,
            limit = 5,
            toTimeStamp = range.to,
        )
    }.collectAsStateWithLifecycle(initialValue = null)
    val totalMs by remember(database, range) {
        database.getTotalPlayTimeInRange(range.from, range.to)
    }.collectAsStateWithLifecycle(initialValue = null)
    val previousTotalMs by remember(database, previousRange) {
        database.getTotalPlayTimeInRange(previousRange.from, previousRange.to)
    }.collectAsStateWithLifecycle(initialValue = null)
    val uniqueSongs by remember(database, range) {
        database.getUniqueSongCountInRange(range.from, range.to)
    }.collectAsStateWithLifecycle(initialValue = null)
    val uniqueArtists by remember(database, range) {
        database.getUniqueArtistCountInRange(range.from, range.to)
    }.collectAsStateWithLifecycle(initialValue = null)
    val events by remember(database, range) {
        database.eventsInRange(range.from, range.to)
    }.collectAsStateWithLifecycle(initialValue = null)

    val loading = topSongs == null || totalMs == null || events == null
    val hasData = (totalMs ?: 0L) > 0L

    val dayTotals = remember(events) {
        events.orEmpty()
            .groupBy { it.event.timestamp.toLocalDate() }
            .mapValues { (_, dayEvents) -> dayEvents.sumOf { it.event.playTime } }
    }
    val mostActiveDay = remember(dayTotals) { dayTotals.maxByOrNull { it.value } }
    val nightTop = remember(events) {
        events.orEmpty()
            .filter { it.event.timestamp.hour >= 22 || it.event.timestamp.hour < 4 }
            .groupBy { it.event.songId }
            .mapValues { (_, songEvents) -> songEvents.sumOf { it.event.playTime } to songEvents.first().song }
            .maxByOrNull { it.value.first }
    }

    val shareFailed = stringResource(R.string.recap_share_failed)
    val shareTitle = stringResource(R.string.recap_share)
    val periodLabel = range.label
    val topSongTitle = topSongs?.firstOrNull()?.title
    val topArtistName = topArtists?.firstOrNull()?.artist?.name

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
    ) {
        TopAppBar(
            title = { Text(stringResource(R.string.recap_title), fontWeight = FontWeight.Bold) },
            navigationIcon = {
                IconButton(onClick = navController::navigateUp, onLongClick = navController::backToMain) {
                    Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
                }
            },
            actions = {
                IconButton(
                    onLongClick = {},
                    onClick = {
                        scope.launch {
                            try {
                                val bitmap =
                                    withContext(Dispatchers.Default) {
                                        drawRecapShareBitmap(
                                            periodLabel = periodLabel,
                                            totalTime = formatListenTime(totalMs ?: 0L),
                                            topSong = topSongTitle,
                                            topArtist = topArtistName,
                                        )
                                    }
                                val uri =
                                    ComposeToImage.saveBitmapToCacheForShare(
                                        context,
                                        bitmap,
                                        "pagaska_recap_${System.currentTimeMillis()}",
                                    )
                                val shareIntent =
                                    Intent(Intent.ACTION_SEND).apply {
                                        type = "image/png"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                context.startActivity(Intent.createChooser(shareIntent, shareTitle))
                            } catch (e: Exception) {
                                Toast.makeText(context, shareFailed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = hasData,
                ) {
                    Icon(painterResource(R.drawable.share), contentDescription = shareTitle)
                }
            },
        )

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RecapChip(
                label = stringResource(R.string.recap_month),
                selected = period == RecapPeriod.MONTH,
                onClick = {
                    period = RecapPeriod.MONTH
                    offset = 0
                },
            )
            RecapChip(
                label = stringResource(R.string.recap_year),
                selected = period == RecapPeriod.YEAR,
                onClick = {
                    period = RecapPeriod.YEAR
                    offset = 0
                },
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { offset -= 1 }, onLongClick = { offset -= 1 }) {
                Icon(
                    painterResource(R.drawable.arrow_back),
                    contentDescription = stringResource(R.string.recap_previous_period),
                )
            }
            IconButton(onClick = { if (offset < 0) offset += 1 }, onLongClick = { offset = 0 }, enabled = offset < 0) {
                Icon(
                    painterResource(R.drawable.arrow_forward),
                    contentDescription = stringResource(R.string.recap_next_period),
                )
            }
        }

        if (profileName != null) {
            Text(
                text =
                    stringResource(
                        if (period == RecapPeriod.YEAR) {
                            R.string.recap_greeting_year
                        } else {
                            R.string.recap_greeting_month
                        },
                        profileName.orEmpty(),
                    ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = neoPrimaryTextColor(),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        Text(
            text = range.label,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        if (loading) {
            RecapMessageCard(stringResource(R.string.recap_loading))
        } else if (!hasData) {
            RecapMessageCard(stringResource(R.string.recap_empty))
        } else {
            val pagerState = rememberPagerState(pageCount = { 5 })
            // Restart the stagger whenever the period changes.
            var staggerKey by remember { mutableIntStateOf(0) }
            LaunchedEffect(period, offset) { staggerKey += 1 }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                pageSpacing = 12.dp,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
            ) { page ->
                RecapCardEntrance(index = page, staggerKey = staggerKey) {
                    when (page) {
                        0 ->
                            OverviewCard(
                                totalMs = totalMs ?: 0L,
                                previousTotalMs = previousTotalMs ?: 0L,
                                uniqueSongs = uniqueSongs ?: 0,
                                uniqueArtists = uniqueArtists ?: 0,
                                period = period,
                            )

                        1 ->
                            TopSongsCard(
                                songs =
                                    topSongs.orEmpty().map {
                                        RecapRow(
                                            title = it.title,
                                            subtitle = it.artistName ?: it.artists.joinToString { artist -> artist.name },
                                            detail = formatListenTime(it.timeListened ?: 0L),
                                            thumbnailUrl = it.thumbnailUrl,
                                        )
                                    },
                            )

                        2 ->
                            TopArtistsCard(
                                artists =
                                    topArtists.orEmpty().map {
                                        RecapRow(
                                            title = it.artist.name,
                                            subtitle = null,
                                            detail = formatListenTime((it.timeListened ?: 0).toLong()),
                                            thumbnailUrl = it.artist.thumbnailUrl,
                                        )
                                    },
                            )

                        3 ->
                            ActiveDayCard(
                                mostActiveDayLabel =
                                    mostActiveDay?.key?.format(
                                        DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()),
                                    ),
                                mostActiveDayMs = mostActiveDay?.value ?: 0L,
                                activeDays = dayTotals.size,
                            )

                        else ->
                            NightCard(
                                songTitle = nightTop?.value?.second?.song?.title,
                                artistName =
                                    nightTop?.value?.second?.artists?.joinToString { it.name },
                                nightMs = nightTop?.value?.first ?: 0L,
                            )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                repeat(5) { index ->
                    Box(
                        modifier =
                            Modifier
                                .padding(horizontal = 3.dp)
                                .size(if (pagerState.currentPage == index) 10.dp else 7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (pagerState.currentPage == index) {
                                        NeoBrutalismPalette.Yellow
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                .border(1.dp, NeoBrutalismPalette.Ink, CircleShape),
                    )
                }
            }
        }

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PagaskaTextButton(onClick = { navController.navigate("wrapped") }) {
                Text(stringResource(R.string.recap_open_wrapped))
            }
            PagaskaTextButton(onClick = { navController.navigate("stats") }) {
                Text(stringResource(R.string.recap_open_stats))
            }
        }
    }
}

@Composable
private fun RecapChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .neoPanel(
                    surface = if (selected) NeoBrutalismPalette.Yellow else null,
                    shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            fontWeight = FontWeight.Bold,
            color = if (selected) NeoBrutalismPalette.Ink else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun RecapCardEntrance(
    index: Int,
    staggerKey: Int,
    content: @Composable () -> Unit,
) {
    var shown by remember(staggerKey) { mutableStateOf(false) }
    LaunchedEffect(staggerKey) {
        delay(index * 90L)
        shown = true
    }
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(durationMillis = 420),
        label = "recapCardEntrance",
    )
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = progress
                    translationY = (1f - progress) * 48f
                    scaleX = 0.97f + 0.03f * progress
                    scaleY = 0.97f + 0.03f * progress
                },
    ) {
        content()
    }
}

@Composable
private fun RecapCard(
    accent: Color,
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .neoPanel(shadow = accent)
                .padding(20.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(width = 44.dp, height = 10.dp)
                    .background(accent)
                    .border(NeoBrutalismMetrics.Border, NeoBrutalismPalette.Ink),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(16.dp))
        content()
    }
}

@Composable
private fun RecapMessageCard(message: String) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .neoPanel(shadow = NeoBrutalismPalette.Yellow)
                .padding(20.dp),
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun OverviewCard(
    totalMs: Long,
    previousTotalMs: Long,
    uniqueSongs: Int,
    uniqueArtists: Int,
    period: RecapPeriod,
) {
    RecapCard(
        accent = NeoBrutalismPalette.Yellow,
        title = stringResource(R.string.recap_card_overview),
    ) {
        Text(
            text = formatListenTime(totalMs),
            fontSize = 44.sp,
            fontWeight = FontWeight.Bold,
            color = neoPrimaryTextColor(),
        )
        Text(
            text = stringResource(R.string.recap_total_listen),
            style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text =
                stringResource(
                    R.string.recap_unique_counts,
                    uniqueSongs,
                    uniqueArtists,
                ),
            style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.height(12.dp))
        val comparison =
            when {
                previousTotalMs <= 0L -> stringResource(R.string.recap_compare_none)
                else -> {
                    val percent =
                        ((totalMs - previousTotalMs) * 100.0 / previousTotalMs).roundToInt()
                    val template =
                        if (period == RecapPeriod.MONTH) {
                            R.string.recap_compare_month
                        } else {
                            R.string.recap_compare_year
                        }
                    stringResource(template, if (percent >= 0) "+$percent" else "$percent")
                }
            }
        Text(
            text = comparison,
            style = MaterialTheme.typography.bodyLarge,
            color = neoSecondaryTextColor(),
            fontWeight = FontWeight.Bold,
        )
    }
}

private data class RecapRow(
    val title: String,
    val subtitle: String?,
    val detail: String,
    val thumbnailUrl: String?,
)

@Composable
private fun TopSongsCard(songs: List<RecapRow>) {
    RecapCard(
        accent = NeoBrutalismPalette.Lime,
        title = stringResource(R.string.recap_card_top_songs),
    ) {
        RecapRows(songs)
    }
}

@Composable
private fun TopArtistsCard(artists: List<RecapRow>) {
    RecapCard(
        accent = NeoBrutalismPalette.Pink,
        title = stringResource(R.string.recap_card_top_artists),
    ) {
        RecapRows(artists)
    }
}

@Composable
private fun RecapRows(rows: List<RecapRow>) {
    if (rows.isEmpty()) {
        Text(stringResource(R.string.recap_empty))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        rows.forEachIndexed { index, row ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${index + 1}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    color = neoTertiaryTextColor(),
                    modifier = Modifier.width(28.dp),
                )
                if (!row.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = row.thumbnailUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                                .border(
                                    NeoBrutalismMetrics.Border,
                                    NeoBrutalismPalette.Ink,
                                    RoundedCornerShape(NeoBrutalismMetrics.Corner),
                                ),
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = row.title,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!row.subtitle.isNullOrBlank()) {
                        Text(
                            text = row.subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = row.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun ActiveDayCard(
    mostActiveDayLabel: String?,
    mostActiveDayMs: Long,
    activeDays: Int,
) {
    RecapCard(
        accent = NeoBrutalismPalette.Yellow,
        title = stringResource(R.string.recap_card_active_day),
    ) {
        if (mostActiveDayLabel == null) {
            Text(stringResource(R.string.recap_empty))
        } else {
            Text(
                text = mostActiveDayLabel,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = neoPrimaryTextColor(),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text =
                    stringResource(
                        R.string.recap_active_day_detail,
                        formatListenTime(mostActiveDayMs),
                        activeDays,
                    ),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@Composable
private fun NightCard(
    songTitle: String?,
    artistName: String?,
    nightMs: Long,
) {
    RecapCard(
        accent = NeoBrutalismPalette.Pink,
        title = stringResource(R.string.recap_card_night),
    ) {
        if (songTitle == null) {
            Text(stringResource(R.string.recap_night_empty))
        } else {
            Text(
                text = songTitle,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = neoTertiaryTextColor(),
            )
            if (!artistName.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(artistName, style = MaterialTheme.typography.bodyLarge)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.recap_night_detail, formatListenTime(nightMs)),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

/**
 * Simple Neo Brutalism share card drawn on Canvas, reusing the same
 * cache-share path as lyric image sharing. Fixed colors on purpose:
 * a shared image should look like Pagaska in both themes.
 */
private fun drawRecapShareBitmap(
    periodLabel: String,
    totalTime: String,
    topSong: String?,
    topArtist: String?,
): Bitmap {
    val width = 1080
    val height = 1350
    val bitmap = createBitmap(width, height)
    val canvas = Canvas(bitmap)
    val ink = 0xFF111111.toInt()
    val paper = 0xFFFFFDF5.toInt()
    val yellow = 0xFFF5E84B.toInt()
    val pink = 0xFFFF70A6.toInt()

    canvas.drawColor(paper)
    val paint = Paint().apply { isAntiAlias = true }

    // Hard shadow + panel.
    paint.color = pink
    canvas.drawRect(RectF(84f, 84f, width - 60f, height - 60f), paint)
    paint.color = 0xFFFFFFFF.toInt()
    canvas.drawRect(RectF(60f, 60f, width - 84f, height - 84f), paint)
    paint.color = ink
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 8f
    canvas.drawRect(RectF(60f, 60f, width - 84f, height - 84f), paint)
    paint.style = Paint.Style.FILL

    // Accent bar.
    paint.color = yellow
    canvas.drawRect(RectF(120f, 140f, 320f, 184f), paint)
    paint.color = ink
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 6f
    canvas.drawRect(RectF(120f, 140f, 320f, 184f), paint)
    paint.style = Paint.Style.FILL

    fun text(
        value: String,
        x: Float,
        y: Float,
        size: Float,
        bold: Boolean = false,
        color: Int = ink,
    ) {
        paint.color = color
        paint.textSize = size
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val maxWidth = width - 240f
        var shown = value
        while (shown.length > 1 && paint.measureText(shown) > maxWidth) {
            shown = shown.dropLast(1)
        }
        if (shown != value) shown = shown.dropLast(1) + "…"
        canvas.drawText(shown, x, y, paint)
    }

    text("PAGASKA RECAP", 120f, 300f, 72f, bold = true)
    text(periodLabel, 120f, 390f, 54f)
    text(totalTime, 120f, 560f, 120f, bold = true)
    text("total listening time", 120f, 640f, 44f)
    if (topSong != null) {
        text("Top song", 120f, 800f, 44f, bold = true)
        text(topSong, 120f, 880f, 58f)
    }
    if (topArtist != null) {
        text("Top artist", 120f, 1020f, 44f, bold = true)
        text(topArtist, 120f, 1100f, 58f)
    }
    text("Pagaska Music", 120f, height - 170f, 44f, bold = true)
    return bitmap
}
