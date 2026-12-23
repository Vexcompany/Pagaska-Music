/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.profile.LocalProfile
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.PagaskaTextButton
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.isPagaskaDarkTheme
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
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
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

private data class RecapRow(
    val title: String,
    val subtitle: String?,
    val detail: String,
    val thumbnailUrl: String?,
    val ms: Long,
)

private data class RecapNightRow(
    val title: String,
    val artist: String?,
    val ms: Long,
    val lastPlayed: String,
)

/**
 * Everything one period's cards need, computed once from the flows that
 * already existed. Keeping the last snapshot on screen while the next
 * period loads is what stops the pager flickering through a loading card
 * (and resetting to page 0) on every month/year change.
 */
private data class RecapSnapshot(
    val period: RecapPeriod,
    val periodKey: String,
    val label: String,
    val totalMs: Long,
    val previousTotalMs: Long,
    val uniqueSongs: Int,
    val uniqueArtists: Int,
    val songRows: List<RecapRow>,
    val artistRows: List<RecapRow>,
    val dayTotals: Map<LocalDate, Long>,
    val mostActiveDay: LocalDate?,
    val mostActiveDayMs: Long,
    val activeDays: Int,
    val avgPerActiveDayMs: Long,
    val longestStreak: Int,
    val buckets: List<Long>,
    val bucketLabels: List<String>,
    val daysInMonth: Int,
    val firstDayOffset: Int,
    val nightRows: List<RecapNightRow>,
    val nightTotalMs: Long,
    val nightHours: List<Long>,
)

private val LocalRecapReducedMotion = staticCompositionLocalOf { false }

/** Prototype easing: fast out, soft landing. */
private val RecapEasing = CubicBezierEasing(0.2f, 0.85f, 0.25f, 1f)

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
 *
 * Animation model (22 Dec audit): elements inside a card rise one by
 * one, triggered by the card becoming the pager's current page — not a
 * stagger between pages, which played off-screen or after the snap and
 * read as "no animation at all". Revisiting a card replays it; changing
 * period replays it too, with the big number counting from the old
 * period's value to the new one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecapScreen(navController: NavController) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val windowInsets = LocalPlayerAwareWindowInsets.current
    val scope = rememberCoroutineScope()

    val reducedMotion =
        remember {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }

    // Local profile name for the personal greeting; null = plain header.
    var profileName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        profileName = withContext(Dispatchers.IO) { LocalProfile.nameOrNull(context) }
    }

    var period by rememberSaveable { mutableStateOf(RecapPeriod.MONTH) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    // Direction the period label slides: +1 forward, -1 back.
    var labelDirection by remember { mutableIntStateOf(1) }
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
    // SUM() over no rows emits null, so null cannot double as "not loaded
    // yet" here — that flashed/stuck on 0. -1 is the not-loaded sentinel.
    val totalMs by remember(database, range) {
        database.getTotalPlayTimeInRange(range.from, range.to)
    }.collectAsStateWithLifecycle(initialValue = -1L)
    val previousTotalMs by remember(database, previousRange) {
        database.getTotalPlayTimeInRange(previousRange.from, previousRange.to)
    }.collectAsStateWithLifecycle(initialValue = -1L)
    val uniqueSongs by remember(database, range) {
        database.getUniqueSongCountInRange(range.from, range.to)
    }.collectAsStateWithLifecycle(initialValue = null)
    val uniqueArtists by remember(database, range) {
        database.getUniqueArtistCountInRange(range.from, range.to)
    }.collectAsStateWithLifecycle(initialValue = null)
    val events by remember(database, range) {
        database.eventsInRange(range.from, range.to)
    }.collectAsStateWithLifecycle(initialValue = null)

    val fresh: RecapSnapshot? =
        remember(
            period,
            offset,
            topSongs,
            topArtists,
            totalMs,
            previousTotalMs,
            uniqueSongs,
            uniqueArtists,
            events,
        ) {
            val songs = topSongs
            val artists = topArtists
            val allEvents = events
            val uniqueSongCount = uniqueSongs
            val uniqueArtistCount = uniqueArtists
            if (
                songs == null ||
                artists == null ||
                allEvents == null ||
                uniqueSongCount == null ||
                uniqueArtistCount == null ||
                totalMs == -1L ||
                previousTotalMs == -1L
            ) {
                null
            } else {
                val dayTotals =
                    allEvents
                        .groupBy { it.event.timestamp.toLocalDate() }
                        .mapValues { (_, dayEvents) -> dayEvents.sumOf { it.event.playTime } }
                val mostActive = dayTotals.maxByOrNull { it.value }
                val activeDays = dayTotals.size
                val total = totalMs ?: 0L

                // Longest run of consecutive active days.
                var longestStreak = 0
                var streak = 0
                var previousDay: LocalDate? = null
                dayTotals.keys.sorted().forEach { day ->
                    streak = if (previousDay?.plusDays(1) == day) streak + 1 else 1
                    if (streak > longestStreak) longestStreak = streak
                    previousDay = day
                }

                // Footer strip: weeks of the month, or months of the year.
                val buckets: List<Long>
                val bucketLabels: List<String>
                val daysInMonth: Int
                val firstDayOffset: Int
                if (period == RecapPeriod.MONTH) {
                    val month = YearMonth.from(range.from.plusSeconds(1))
                    daysInMonth = month.lengthOfMonth()
                    firstDayOffset = month.atDay(1).dayOfWeek.value - 1 // Monday = 0
                    val weekCount = (firstDayOffset + daysInMonth + 6) / 7
                    buckets =
                        List(weekCount) { week ->
                            dayTotals.entries
                                .filter { (firstDayOffset + it.key.dayOfMonth - 1) / 7 == week }
                                .sumOf { it.value }
                        }
                    bucketLabels = List(weekCount) { "W${it + 1}" }
                } else {
                    daysInMonth = 0
                    firstDayOffset = 0
                    buckets =
                        List(12) { monthIndex ->
                            dayTotals.entries
                                .filter { it.key.monthValue == monthIndex + 1 }
                                .sumOf { it.value }
                        }
                    val monthFormat = DateTimeFormatter.ofPattern("MMM", Locale.getDefault())
                    bucketLabels =
                        List(12) { monthIndex ->
                            LocalDate.of(2000, monthIndex + 1, 1).format(monthFormat).take(1)
                        }
                }

                val nightEvents =
                    allEvents.filter { it.event.timestamp.hour >= 22 || it.event.timestamp.hour < 4 }
                val nightRows =
                    nightEvents
                        .groupBy { it.event.songId }
                        .map { (_, songEvents) ->
                            val last = songEvents.maxByOrNull { it.event.timestamp }
                            RecapNightRow(
                                title = songEvents.first().song.song.title,
                                artist =
                                    songEvents.first().song.artists
                                        .joinToString { it.name }
                                        .ifBlank { null },
                                ms = songEvents.sumOf { it.event.playTime },
                                lastPlayed =
                                    last?.event?.timestamp?.format(
                                        DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()),
                                    ) ?: "",
                            )
                        }
                        .sortedByDescending { it.ms }
                        .take(3)
                val nightHours =
                    listOf(22, 23, 0, 1, 2, 3).map { hour ->
                        nightEvents
                            .filter { it.event.timestamp.hour == hour }
                            .sumOf { it.event.playTime }
                    }

                RecapSnapshot(
                    period = period,
                    periodKey = "$period-$offset",
                    label = range.label,
                    totalMs = total,
                    previousTotalMs = previousTotalMs ?: 0L,
                    uniqueSongs = uniqueSongCount,
                    uniqueArtists = uniqueArtistCount,
                    songRows =
                        songs.map {
                            RecapRow(
                                title = it.title,
                                subtitle =
                                    it.artistName
                                        ?: it.artists.joinToString { artist -> artist.name },
                                detail = formatListenTime(it.timeListened ?: 0L),
                                thumbnailUrl = it.thumbnailUrl,
                                ms = it.timeListened ?: 0L,
                            )
                        },
                    artistRows =
                        artists.map {
                            RecapRow(
                                title = it.artist.name,
                                subtitle = null,
                                detail = formatListenTime((it.timeListened ?: 0).toLong()),
                                thumbnailUrl = it.artist.thumbnailUrl,
                                ms = (it.timeListened ?: 0).toLong(),
                            )
                        },
                    dayTotals = dayTotals,
                    mostActiveDay = mostActive?.key,
                    mostActiveDayMs = mostActive?.value ?: 0L,
                    activeDays = activeDays,
                    avgPerActiveDayMs = if (activeDays > 0) total / activeDays else 0L,
                    longestStreak = longestStreak,
                    buckets = buckets,
                    bucketLabels = bucketLabels,
                    daysInMonth = daysInMonth,
                    firstDayOffset = firstDayOffset,
                    nightRows = nightRows,
                    nightTotalMs = nightEvents.sumOf { it.event.playTime },
                    nightHours = nightHours,
                )
            }
        }

    // Last complete period stays on screen (dimmed) while the next loads.
    var snapshot by remember { mutableStateOf<RecapSnapshot?>(null) }
    LaunchedEffect(fresh) {
        if (fresh != null) snapshot = fresh
    }
    val display = snapshot
    val stale = fresh == null && display != null
    val hasData = (display?.totalMs ?: 0L) > 0L

    // Hoisted out of the loading/empty branches so the active card is
    // kept across period changes instead of resetting to page 0.
    val pagerState = rememberPagerState(pageCount = { 5 })

    val shareFailed = stringResource(R.string.recap_share_failed)
    val shareTitle = stringResource(R.string.recap_share)
    val shareBy =
        profileName?.let { stringResource(R.string.recap_share_by, it) }

    CompositionLocalProvider(LocalRecapReducedMotion provides reducedMotion) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
                    ),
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
                            val current = display ?: return@IconButton
                            scope.launch {
                                try {
                                    val bitmap =
                                        withContext(Dispatchers.Default) {
                                            drawRecapShareBitmap(
                                                periodLabel = current.label,
                                                profileLabel = shareBy,
                                                totalTime = formatListenTime(current.totalMs),
                                                topSong = current.songRows.firstOrNull()?.title,
                                                topArtist = current.artistRows.firstOrNull()?.title,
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
                                            if (shareBy != null) {
                                                putExtra(Intent.EXTRA_TEXT, shareBy)
                                            }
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
                        labelDirection = -1
                        period = RecapPeriod.MONTH
                        offset = 0
                    },
                )
                RecapChip(
                    label = stringResource(R.string.recap_year),
                    selected = period == RecapPeriod.YEAR,
                    onClick = {
                        labelDirection = 1
                        period = RecapPeriod.YEAR
                        offset = 0
                    },
                )
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = {
                        labelDirection = -1
                        offset -= 1
                    },
                    onLongClick = {
                        labelDirection = -1
                        offset -= 1
                    },
                ) {
                    Icon(
                        painterResource(R.drawable.arrow_back),
                        contentDescription = stringResource(R.string.recap_previous_period),
                    )
                }
                IconButton(
                    onClick = {
                        if (offset < 0) {
                            labelDirection = 1
                            offset += 1
                        }
                    },
                    onLongClick = {
                        labelDirection = 1
                        offset = 0
                    },
                    enabled = offset < 0,
                ) {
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

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedContent(
                    targetState = range.label,
                    transitionSpec = {
                        (
                            slideInHorizontally(tween(320, easing = RecapEasing)) { width ->
                                labelDirection * width / 3
                            } + fadeIn(tween(320))
                        ) togetherWith (
                            slideOutHorizontally(tween(320, easing = RecapEasing)) { width ->
                                -labelDirection * width / 3
                            } + fadeOut(tween(320))
                        )
                    },
                    label = "recapPeriodLabel",
                ) { label ->
                    Text(
                        text = label,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.width(12.dp))
                AnimatedVisibility(visible = stale, enter = fadeIn(), exit = fadeOut()) {
                    Text(
                        text = stringResource(R.string.recap_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            when {
                display == null -> RecapSkeletonCard(Modifier.weight(1f))
                !hasData ->
                    RecapEmptyCard(
                        playKey = display.periodKey,
                        modifier = Modifier.weight(1f),
                    )
                else -> {
                    val cardAlpha by animateFloatAsState(
                        targetValue = if (stale) 0.45f else 1f,
                        animationSpec = tween(250),
                        label = "recapStaleDim",
                    )
                    HorizontalPager(
                        state = pagerState,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .graphicsLayer { alpha = cardAlpha },
                        pageSpacing = 12.dp,
                        // 28dp padding - 12dp spacing = 16dp peek of the
                        // next card, so "swipe for more" is visible.
                        contentPadding =
                            androidx.compose.foundation.layout.PaddingValues(horizontal = 28.dp),
                    ) { page ->
                        val isCurrent = pagerState.currentPage == page
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .padding(vertical = 8.dp)
                                    .graphicsLayer {
                                        // Cards tilt/shrink as they leave,
                                        // instead of a plain Material snap.
                                        val pageOffset =
                                            pagerState.getOffsetDistanceInPages(page)
                                        val distance = abs(pageOffset).coerceIn(0f, 1f)
                                        scaleX = 1f - 0.04f * distance
                                        scaleY = 1f - 0.04f * distance
                                        rotationZ = pageOffset * -1.5f
                                        translationY = distance * 12.dp.toPx()
                                        alpha = 1f - 0.25f * distance
                                    },
                        ) {
                            when (page) {
                                0 -> OverviewCard(display, isCurrent)
                                1 ->
                                    TopRowsCard(
                                        page = 1,
                                        rows = display.songRows,
                                        totalMs = display.totalMs,
                                        isCurrent = isCurrent,
                                        playKey = display.periodKey,
                                        accent = NeoBrutalismPalette.Lime,
                                        kickerTitle = stringResource(R.string.recap_card_top_songs),
                                        title = stringResource(R.string.recap_top_songs_title),
                                        intro = stringResource(R.string.recap_top_songs_intro),
                                    )
                                2 ->
                                    TopRowsCard(
                                        page = 2,
                                        rows = display.artistRows,
                                        totalMs = display.totalMs,
                                        isCurrent = isCurrent,
                                        playKey = display.periodKey,
                                        accent = NeoBrutalismPalette.Pink,
                                        kickerTitle = stringResource(R.string.recap_card_top_artists),
                                        title = stringResource(R.string.recap_top_artists_title),
                                        intro = stringResource(R.string.recap_top_artists_intro),
                                    )
                                3 -> ActiveDayCard(display, isCurrent)
                                else -> NightCard(display, isCurrent)
                            }
                        }
                    }

                    RecapPagerIndicator(
                        currentPage = pagerState.currentPage,
                        onSelect = { page -> scope.launch { pagerState.animateScrollToPage(page) } },
                    )
                }
            }

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 16.dp, top = 4.dp),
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
}

@Composable
private fun RecapChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val unselectedSurface =
        if (isPagaskaDarkTheme()) {
            NeoBrutalismPalette.PanelDark
        } else {
            NeoBrutalismPalette.Panel
        }
    val surface by animateColorAsState(
        targetValue = if (selected) NeoBrutalismPalette.Yellow else unselectedSurface,
        animationSpec = tween(200),
        label = "recapChipSurface",
    )
    Box(
        modifier =
            Modifier
                .neoPanel(
                    surface = surface,
                    shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
                    interactionSource = interactionSource,
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                )
                .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            fontWeight = FontWeight.Bold,
            color = if (selected) NeoBrutalismPalette.Ink else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * One element's entrance: rise + fade, staggered by [index] inside the
 * card, triggered when the card becomes the pager's current page (which
 * flips halfway through the swipe, so elements are already moving as
 * the card slides in) and replayed on revisit and on period change
 * ([playKey]). Progress is read inside graphicsLayer so the card content
 * does not recompose per frame. translationY is in dp, not raw px.
 */
@Composable
private fun RecapRise(
    index: Int,
    isCurrent: Boolean,
    playKey: String,
    modifier: Modifier = Modifier,
    rotate: Boolean = false,
    scale: Boolean = false,
    pop: Boolean = false,
    delayOverride: Int? = null,
    durationMillis: Int = 560,
    content: @Composable () -> Unit,
) {
    val reducedMotion = LocalRecapReducedMotion.current
    var shown by remember(playKey) { mutableStateOf(false) }
    LaunchedEffect(playKey, isCurrent) {
        if (isCurrent) shown = true
    }
    val target = if (shown && isCurrent) 1f else 0f
    val progress by animateFloatAsState(
        targetValue = target,
        animationSpec =
            when {
                reducedMotion -> tween(1)
                target == 1f && pop ->
                    spring(dampingRatio = 0.7f, stiffness = 300f)
                target == 1f ->
                    tween(
                        durationMillis = durationMillis,
                        delayMillis = delayOverride ?: index * 70,
                        easing = RecapEasing,
                    )
                else -> tween(140)
            },
        label = "recapRise$index",
    )
    Box(
        modifier =
            modifier.graphicsLayer {
                alpha = progress
                translationY = (1f - progress) * 28.dp.toPx()
                if (rotate) rotationZ = (1f - progress) * -1.2f
                if (scale || pop) {
                    val from = if (pop) 0.8f else 0.96f
                    scaleX = from + (1f - from) * progress
                    scaleY = from + (1f - from) * progress
                }
            },
    ) {
        content()
    }
}

/**
 * Shared card frame: kicker chip, poster title, one-line intro, content
 * that fills the remaining height, footer pinned to the bottom. Two
 * ornaments max (rotated sticker square + ghost number) — quiet but
 * unmistakably Neo, per the Lyrics Unavailable sticker benchmark.
 * Short cards (split screen, floating window, large DPI) drop the
 * intro and ghost number instead of squeezing the content.
 */
@Composable
private fun RecapCard(
    page: Int,
    isCurrent: Boolean,
    playKey: String,
    accent: Color,
    kickerTitle: String,
    title: String,
    intro: String,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable (compact: Boolean) -> Unit,
) {
    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxSize()
                .neoPanel(shadow = accent),
    ) {
        val compact = maxHeight < 430.dp
        if (!compact) {
            Text(
                text = "%02d".format(page + 1),
                fontSize = 96.sp,
                fontWeight = FontWeight.ExtraBold,
                color = accent.copy(alpha = 0.16f),
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 10.dp)
                        .graphicsLayer { rotationZ = -4f },
            )
        }
        Box(
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .size(14.dp)
                    .graphicsLayer { rotationZ = 12f }
                    .background(accent)
                    .border(NeoBrutalismMetrics.Border, NeoBrutalismPalette.Ink),
        )
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(20.dp),
        ) {
            RecapRise(index = 0, isCurrent = isCurrent, playKey = playKey, rotate = true) {
                Box(
                    modifier =
                        Modifier
                            .neoPanel(
                                surface = NeoBrutalismPalette.Lime,
                                shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
                            )
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "%02d · %s".format(page + 1, kickerTitle.uppercase(Locale.ROOT)),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        color = NeoBrutalismPalette.Ink,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            RecapRise(index = 1, isCurrent = isCurrent, playKey = playKey) {
                Text(
                    text = title,
                    fontSize = if (compact) 24.sp else 30.sp,
                    lineHeight = if (compact) 26.sp else 32.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.5).sp,
                    maxLines = 2,
                )
            }
            if (!compact) {
                Spacer(Modifier.height(6.dp))
                RecapRise(index = 2, isCurrent = isCurrent, playKey = playKey) {
                    Text(
                        text = intro,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
            ) {
                content(compact)
            }
            if (footer != null) {
                Spacer(Modifier.height(12.dp))
                RecapRise(index = 8, isCurrent = isCurrent, playKey = playKey, rotate = true) {
                    footer()
                }
            }
        }
    }
}

@Composable
private fun RecapFooterChip(
    text: String,
    accent: Color,
) {
    Box(
        modifier =
            Modifier
                .neoPanel(
                    surface = accent,
                    shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
                )
                .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = NeoBrutalismPalette.Ink,
        )
    }
}

@Composable
private fun RecapPagerIndicator(
    currentPage: Int,
    onSelect: (Int) -> Unit,
) {
    val names =
        listOf(
            stringResource(R.string.recap_card_overview),
            stringResource(R.string.recap_card_top_songs),
            stringResource(R.string.recap_card_top_artists),
            stringResource(R.string.recap_card_active_day),
            stringResource(R.string.recap_card_night),
        )
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(
            targetState = currentPage,
            transitionSpec = {
                (fadeIn(tween(250)) + slideInHorizontally(tween(250)) { it / 4 }) togetherWith
                    (fadeOut(tween(250)) + slideOutHorizontally(tween(250)) { -it / 4 })
            },
            label = "recapCardName",
        ) { page ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = names[page],
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "%02d / %02d".format(page + 1, names.size),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        repeat(names.size) { index ->
            val selected = currentPage == index
            val width by animateDpAsState(
                targetValue = if (selected) 28.dp else 8.dp,
                animationSpec = tween(250, easing = RecapEasing),
                label = "recapDotWidth$index",
            )
            val color by animateColorAsState(
                targetValue =
                    if (selected) {
                        NeoBrutalismPalette.Yellow
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                animationSpec = tween(250),
                label = "recapDotColor$index",
            )
            Box(
                modifier =
                    Modifier
                        .padding(horizontal = 3.dp)
                        .height(8.dp)
                        .width(width)
                        .clip(CircleShape)
                        .background(color)
                        .border(1.dp, NeoBrutalismPalette.Ink, CircleShape)
                        .clickable { onSelect(index) },
            )
        }
    }
}

/** First load only: a full-height skeleton, never a short card + void. */
@Composable
private fun RecapSkeletonCard(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "recapSkeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.5f,
        targetValue = 1f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(800),
                repeatMode = RepeatMode.Reverse,
            ),
        label = "recapSkeletonAlpha",
    )
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 8.dp)
                .neoPanel(shadow = NeoBrutalismPalette.Yellow)
                .padding(20.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .size(width = 120.dp, height = 22.dp)
                    .background(NeoBrutalismPalette.Lime.copy(alpha = alpha))
                    .border(NeoBrutalismMetrics.Border, NeoBrutalismPalette.Ink),
            )
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier
                    .fillMaxWidth(0.8f)
                    .height(32.dp)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f * alpha)),
            )
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth(0.55f)
                    .height(32.dp)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f * alpha)),
            )
            Spacer(Modifier.height(28.dp))
            Box(
                Modifier
                    .size(width = 200.dp, height = 64.dp)
                    .background(NeoBrutalismPalette.Yellow.copy(alpha = alpha))
                    .border(NeoBrutalismMetrics.Border, NeoBrutalismPalette.Ink),
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = stringResource(R.string.recap_loading),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun RecapEmptyCard(
    playKey: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 8.dp),
    ) {
        RecapCard(
            page = 0,
            isCurrent = true,
            playKey = playKey,
            accent = NeoBrutalismPalette.Yellow,
            kickerTitle = stringResource(R.string.recap_card_overview),
            title = stringResource(R.string.recap_empty_title),
            intro = stringResource(R.string.recap_overview_intro),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                RecapRise(index = 3, isCurrent = true, playKey = playKey) {
                    Text(
                        text = stringResource(R.string.recap_empty),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                Spacer(Modifier.weight(1f))
                RecapRise(index = 4, isCurrent = true, playKey = playKey, rotate = true) {
                    RecapFooterChip(
                        text = stringResource(R.string.recap_empty_chip),
                        accent = NeoBrutalismPalette.Pink,
                    )
                }
            }
        }
    }
}

/**
 * Big listening-time number counting up over 950ms. The Animatable is
 * remembered without a period key, so a period change counts from the
 * old value to the new one; leaving the card resets it (after the card
 * has slid away) so a revisit counts again. Units render smaller than
 * the digits, tabular figures keep the width from jittering.
 */
@Composable
private fun RecapCountUpTime(
    totalMs: Long,
    isCurrent: Boolean,
    fontSize: Int,
) {
    val reducedMotion = LocalRecapReducedMotion.current
    val animatedMinutes = remember { Animatable(0f) }
    var firstRun by remember { mutableStateOf(true) }
    val targetMinutes = totalMs / 60_000f
    LaunchedEffect(targetMinutes, isCurrent) {
        if (isCurrent) {
            if (firstRun) {
                if (!reducedMotion) delay(150)
                firstRun = false
            }
            animatedMinutes.animateTo(
                targetValue = targetMinutes,
                animationSpec =
                    tween(
                        durationMillis = if (reducedMotion) 1 else 950,
                        easing = RecapEasing,
                    ),
            )
        } else {
            // Let the card slide away before resetting for the replay.
            delay(600)
            animatedMinutes.snapTo(0f)
            firstRun = true
        }
    }
    val minutes = animatedMinutes.value.roundToInt().toLong()
    val unitSize = (fontSize * 0.42f).sp
    val text =
        buildAnnotatedString {
            if (minutes >= 120) {
                append("${minutes / 60}")
                withStyle(SpanStyle(fontSize = unitSize)) { append(" h") }
                val rest = minutes % 60
                if (rest != 0L || targetMinutes >= 120) {
                    append(" $rest")
                    withStyle(SpanStyle(fontSize = unitSize)) { append(" min") }
                }
            } else {
                append("$minutes")
                withStyle(SpanStyle(fontSize = unitSize)) { append(" min") }
            }
        }
    Text(
        text = text,
        style =
            TextStyle(
                fontSize = fontSize.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-1).sp,
                fontFeatureSettings = "tnum",
            ),
        color = neoPrimaryTextColor(),
        maxLines = 1,
    )
}

@Composable
private fun RecapCountUpInt(
    target: Int,
    isCurrent: Boolean,
    delayMillis: Int,
    fontSize: Int,
    color: Color,
) {
    val reducedMotion = LocalRecapReducedMotion.current
    val animated = remember { Animatable(0f) }
    LaunchedEffect(target, isCurrent) {
        if (isCurrent) {
            if (!reducedMotion) delay(delayMillis.toLong())
            animated.animateTo(
                targetValue = target.toFloat(),
                animationSpec =
                    tween(
                        durationMillis = if (reducedMotion) 1 else 700,
                        easing = RecapEasing,
                    ),
            )
        } else {
            delay(600)
            animated.snapTo(0f)
        }
    }
    Text(
        text = animated.value.roundToInt().toString(),
        style =
            TextStyle(
                fontSize = fontSize.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFeatureSettings = "tnum",
            ),
        color = color,
        maxLines = 1,
    )
}

/** Animated proportion bar under a top-5 row. */
@Composable
private fun RecapProportionBar(
    fraction: Float,
    isCurrent: Boolean,
    index: Int,
    accent: Color,
) {
    val reducedMotion = LocalRecapReducedMotion.current
    val animated by animateFloatAsState(
        targetValue = if (isCurrent) fraction.coerceIn(0f, 1f) else 0f,
        animationSpec =
            if (reducedMotion) {
                tween(1)
            } else if (isCurrent) {
                tween(durationMillis = 850, delayMillis = 250 + index * 90, easing = RecapEasing)
            } else {
                tween(140)
            },
        label = "recapBar$index",
    )
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(10.dp)
                .border(NeoBrutalismMetrics.Border, NeoBrutalismPalette.Ink)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = animated
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .background(accent),
        )
    }
}

/** Vertical mini-bars (weeks/months, night hours) growing from the base. */
@Composable
private fun RecapMiniBars(
    values: List<Long>,
    labels: List<String>,
    isCurrent: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    barHeight: Int = 52,
) {
    val max = values.maxOrNull()?.takeIf { it > 0 } ?: 1L
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        values.forEachIndexed { index, value ->
            val reducedMotion = LocalRecapReducedMotion.current
            val fraction by animateFloatAsState(
                targetValue = if (isCurrent) (value.toFloat() / max).coerceIn(0.04f, 1f) else 0f,
                animationSpec =
                    if (reducedMotion) {
                        tween(1)
                    } else if (isCurrent) {
                        tween(
                            durationMillis = 800,
                            delayMillis = 300 + index * 60,
                            easing = RecapEasing,
                        )
                    } else {
                        tween(140)
                    },
                label = "recapMiniBar$index",
            )
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(barHeight.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .fillMaxHeight()
                                .graphicsLayer {
                                    scaleY = fraction
                                    transformOrigin = TransformOrigin(0.5f, 1f)
                                }
                                .background(
                                    if (value == max && value > 0) {
                                        accent
                                    } else {
                                        accent.copy(alpha = 0.45f)
                                    },
                                )
                                .border(1.dp, NeoBrutalismPalette.Ink),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = labels.getOrElse(index) { "" },
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun RecapStatBox(
    value: @Composable () -> Unit,
    label: String,
    surface: Color?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .neoPanel(
                    surface = surface,
                    shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        value()
        Spacer(Modifier.height(2.dp))
        Text(
            text = label.uppercase(Locale.ROOT),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            color =
                if (surface != null) {
                    NeoBrutalismPalette.Ink
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun OverviewCard(
    snapshot: RecapSnapshot,
    isCurrent: Boolean,
) {
    RecapCard(
        page = 0,
        isCurrent = isCurrent,
        playKey = snapshot.periodKey,
        accent = NeoBrutalismPalette.Yellow,
        kickerTitle = stringResource(R.string.recap_card_overview),
        title = stringResource(R.string.recap_overview_title),
        intro = stringResource(R.string.recap_overview_intro),
    ) { compact ->
        Column(modifier = Modifier.fillMaxSize()) {
            RecapRise(
                index = 3,
                isCurrent = isCurrent,
                playKey = snapshot.periodKey,
                scale = true,
            ) {
                RecapCountUpTime(
                    totalMs = snapshot.totalMs,
                    isCurrent = isCurrent,
                    fontSize = if (compact) 48 else 60,
                )
            }
            RecapRise(index = 4, isCurrent = isCurrent, playKey = snapshot.periodKey) {
                Text(
                    text = stringResource(R.string.recap_total_listen),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            Spacer(Modifier.height(14.dp))
            RecapRise(
                index = 5,
                isCurrent = isCurrent,
                playKey = snapshot.periodKey,
                rotate = true,
            ) {
                if (snapshot.previousTotalMs <= 0L) {
                    RecapFooterChip(
                        text = stringResource(R.string.recap_compare_first),
                        accent = NeoBrutalismPalette.Lime,
                    )
                } else {
                    val percent =
                        (
                            (snapshot.totalMs - snapshot.previousTotalMs) * 100.0 /
                                snapshot.previousTotalMs
                        ).roundToInt()
                    val template =
                        if (snapshot.period == RecapPeriod.MONTH) {
                            R.string.recap_compare_month
                        } else {
                            R.string.recap_compare_year
                        }
                    RecapFooterChip(
                        text =
                            (if (percent >= 0) "▲ " else "▼ ") +
                                stringResource(
                                    template,
                                    if (percent >= 0) "+$percent" else "$percent",
                                ),
                        accent = NeoBrutalismPalette.Yellow,
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                RecapRise(
                    index = 6,
                    isCurrent = isCurrent,
                    playKey = snapshot.periodKey,
                    scale = true,
                    modifier = Modifier.weight(1f),
                ) {
                    RecapStatBox(
                        value = {
                            RecapCountUpInt(
                                target = snapshot.uniqueSongs,
                                isCurrent = isCurrent,
                                delayMillis = 350,
                                fontSize = 36,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        label = stringResource(R.string.recap_stat_songs),
                        surface = null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.width(12.dp))
                RecapRise(
                    index = 7,
                    isCurrent = isCurrent,
                    playKey = snapshot.periodKey,
                    scale = true,
                    modifier = Modifier.weight(1f),
                ) {
                    RecapStatBox(
                        value = {
                            RecapCountUpInt(
                                target = snapshot.uniqueArtists,
                                isCurrent = isCurrent,
                                delayMillis = 470,
                                fontSize = 36,
                                color = NeoBrutalismPalette.Ink,
                            )
                        },
                        label = stringResource(R.string.recap_stat_artists),
                        surface = NeoBrutalismPalette.Pink,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(MaterialTheme.colorScheme.onSurface),
            )
            Spacer(Modifier.height(12.dp))
            RecapRise(index = 8, isCurrent = isCurrent, playKey = snapshot.periodKey) {
                Text(
                    text =
                        if (snapshot.activeDays > 0) {
                            stringResource(
                                R.string.recap_note_avg,
                                formatListenTime(snapshot.avgPerActiveDayMs),
                                snapshot.activeDays,
                            )
                        } else {
                            stringResource(R.string.recap_empty)
                        },
                    style = MaterialTheme.typography.bodyLarge,
                    color = neoSecondaryTextColor(),
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.weight(1f))
            RecapRise(index = 9, isCurrent = isCurrent, playKey = snapshot.periodKey) {
                RecapMiniBars(
                    values = snapshot.buckets,
                    labels = snapshot.bucketLabels,
                    isCurrent = isCurrent,
                    accent = NeoBrutalismPalette.Yellow,
                    barHeight = if (compact) 36 else 52,
                )
            }
        }
    }
}

@Composable
private fun TopRowsCard(
    page: Int,
    rows: List<RecapRow>,
    totalMs: Long,
    isCurrent: Boolean,
    playKey: String,
    accent: Color,
    kickerTitle: String,
    title: String,
    intro: String,
) {
    val topShare =
        if (totalMs > 0 && rows.isNotEmpty()) {
            (rows.sumOf { it.ms } * 100.0 / totalMs).roundToInt()
        } else {
            0
        }
    RecapCard(
        page = page,
        isCurrent = isCurrent,
        playKey = playKey,
        accent = accent,
        kickerTitle = kickerTitle,
        title = title,
        intro = intro,
        footer =
            if (rows.isNotEmpty()) {
                {
                    RecapFooterChip(
                        text =
                            stringResource(
                                R.string.recap_top_share,
                                rows.size,
                                topShare,
                            ),
                        accent = accent,
                    )
                }
            } else {
                null
            },
    ) { compact ->
        if (rows.isEmpty()) {
            Text(stringResource(R.string.recap_empty))
        } else {
            val maxMs = rows.maxOfOrNull { it.ms }?.takeIf { it > 0 } ?: 1L
            Column(modifier = Modifier.fillMaxSize()) {
                rows.forEachIndexed { index, row ->
                    // Rows share the card height, so a quiet month with
                    // two songs still fills the card instead of leaving
                    // the bottom half empty.
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        RecapRise(
                            index = 3 + index,
                            isCurrent = isCurrent,
                            playKey = playKey,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            RecapTopRow(
                                rank = index + 1,
                                row = row,
                                fraction = row.ms.toFloat() / maxMs,
                                isCurrent = isCurrent,
                                playKey = playKey,
                                compact = compact,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecapTopRow(
    rank: Int,
    row: RecapRow,
    fraction: Float,
    isCurrent: Boolean,
    playKey: String,
    compact: Boolean,
) {
    val rankColors =
        listOf(
            NeoBrutalismPalette.Yellow,
            NeoBrutalismPalette.Lime,
            NeoBrutalismPalette.Pink,
        )
    val barColors = rankColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RecapRise(
            index = rank + 2,
            isCurrent = isCurrent,
            playKey = playKey,
            pop = true,
            rotate = true,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(32.dp)
                        .graphicsLayer { rotationZ = if (rank % 2 == 0) 2f else -2f }
                        .neoPanel(
                            surface = rankColors.getOrNull(rank - 1),
                            shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "$rank",
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 16.sp,
                    color =
                        if (rank <= 3) {
                            NeoBrutalismPalette.Ink
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        // Thumbnail slot is always present: artwork, or an accent box
        // with the title's initial, so rows stay aligned either way.
        Box(
            modifier =
                Modifier
                    .size(if (compact) 44.dp else 52.dp)
                    .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(
                            rankColors.getOrElse(rank - 1) { NeoBrutalismPalette.Muted },
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = row.title.trim().firstOrNull()?.uppercase() ?: "?",
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 20.sp,
                    color = NeoBrutalismPalette.Ink,
                )
            }
            if (!row.thumbnailUrl.isNullOrBlank()) {
                AsyncImage(
                    model =
                        ImageRequest.Builder(LocalContext.current)
                            .data(row.thumbnailUrl)
                            .crossfade(200)
                            .build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .border(
                            NeoBrutalismMetrics.Border,
                            NeoBrutalismPalette.Ink,
                            RoundedCornerShape(NeoBrutalismMetrics.Corner),
                        ),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = row.title,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = row.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = neoTertiaryTextColor(),
                )
            }
            if (!row.subtitle.isNullOrBlank()) {
                Text(
                    text = row.subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
            RecapProportionBar(
                fraction = fraction,
                isCurrent = isCurrent,
                index = rank - 1,
                accent = barColors.getOrElse(rank - 1) { NeoBrutalismPalette.Muted },
            )
        }
    }
}

@Composable
private fun ActiveDayCard(
    snapshot: RecapSnapshot,
    isCurrent: Boolean,
) {
    RecapCard(
        page = 3,
        isCurrent = isCurrent,
        playKey = snapshot.periodKey,
        accent = NeoBrutalismPalette.Yellow,
        kickerTitle = stringResource(R.string.recap_card_active_day),
        title = stringResource(R.string.recap_active_day_title),
        intro = stringResource(R.string.recap_active_day_intro),
    ) { compact ->
        Column(modifier = Modifier.fillMaxSize()) {
            val day = snapshot.mostActiveDay
            if (day == null) {
                Text(stringResource(R.string.recap_empty))
            } else {
                RecapRise(
                    index = 3,
                    isCurrent = isCurrent,
                    playKey = snapshot.periodKey,
                    rotate = true,
                ) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .graphicsLayer { rotationZ = -1f }
                                .neoPanel(surface = NeoBrutalismPalette.Yellow)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text =
                                day.format(
                                    DateTimeFormatter.ofPattern(
                                        "EEEE",
                                        Locale.getDefault(),
                                    ),
                                ).uppercase(Locale.ROOT),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            color = NeoBrutalismPalette.Ink,
                        )
                        Text(
                            text =
                                day.format(
                                    DateTimeFormatter.ofPattern(
                                        "d MMMM",
                                        Locale.getDefault(),
                                    ),
                                ),
                            fontSize = if (compact) 32.sp else 42.sp,
                            lineHeight = if (compact) 34.sp else 44.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-0.5).sp,
                            color = NeoBrutalismPalette.Ink,
                            maxLines = 1,
                        )
                        Text(
                            text =
                                stringResource(
                                    R.string.recap_active_day_detail,
                                    formatListenTime(snapshot.mostActiveDayMs),
                                    snapshot.activeDays,
                                ),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = NeoBrutalismPalette.Ink,
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                if (snapshot.period == RecapPeriod.MONTH) {
                    RecapHeatmap(
                        snapshot = snapshot,
                        isCurrent = isCurrent,
                    )
                } else {
                    RecapRise(
                        index = 4,
                        isCurrent = isCurrent,
                        playKey = snapshot.periodKey,
                    ) {
                        RecapMiniBars(
                            values = snapshot.buckets,
                            labels = snapshot.bucketLabels,
                            isCurrent = isCurrent,
                            accent = NeoBrutalismPalette.Lime,
                            barHeight = if (compact) 64 else 96,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Row(modifier = Modifier.fillMaxWidth()) {
                    RecapStatBox(
                        value = {
                            Text(
                                text = snapshot.activeDays.toString(),
                                fontSize = 28.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        },
                        label = stringResource(R.string.recap_stat_active_days),
                        surface = null,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(10.dp))
                    RecapStatBox(
                        value = {
                            Text(
                                text = formatListenTime(snapshot.avgPerActiveDayMs),
                                fontSize = 28.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = NeoBrutalismPalette.Ink,
                                maxLines = 1,
                            )
                        },
                        label = stringResource(R.string.recap_stat_avg_day),
                        surface = NeoBrutalismPalette.Lime,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(10.dp))
                    RecapStatBox(
                        value = {
                            Text(
                                text = snapshot.longestStreak.toString(),
                                fontSize = 28.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = NeoBrutalismPalette.Ink,
                            )
                        },
                        label = stringResource(R.string.recap_stat_streak),
                        surface = NeoBrutalismPalette.Pink,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/**
 * Calendar heatmap from the per-day totals that were already computed:
 * paper -> yellow -> lime -> pink by share of the peak day, peak day
 * outlined thick. Cells pop in a diagonal wave.
 */
@Composable
private fun RecapHeatmap(
    snapshot: RecapSnapshot,
    isCurrent: Boolean,
) {
    val peak = snapshot.mostActiveDayMs.takeIf { it > 0 } ?: 1L
    val rows = (snapshot.firstDayOffset + snapshot.daysInMonth + 6) / 7
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(rows) { rowIndex ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(7) { columnIndex ->
                    val dayOfMonth =
                        rowIndex * 7 + columnIndex - snapshot.firstDayOffset + 1
                    Box(modifier = Modifier.weight(1f)) {
                        if (dayOfMonth in 1..snapshot.daysInMonth) {
                            val date =
                                snapshot.mostActiveDay?.withDayOfMonth(dayOfMonth)
                            val dayMs =
                                date?.let { snapshot.dayTotals[it] } ?: 0L
                            val share = dayMs.toFloat() / peak
                            val cellColor =
                                when {
                                    dayMs <= 0L ->
                                        MaterialTheme.colorScheme.onSurface
                                            .copy(alpha = 0.06f)
                                    share <= 0.33f ->
                                        NeoBrutalismPalette.Yellow.copy(alpha = 0.55f)
                                    share <= 0.66f -> NeoBrutalismPalette.Lime
                                    else -> NeoBrutalismPalette.Pink
                                }
                            val isPeak = dayMs == peak && dayMs > 0
                            RecapRise(
                                index = 0,
                                isCurrent = isCurrent,
                                playKey = snapshot.periodKey,
                                scale = true,
                                delayOverride = (rowIndex + columnIndex) * 25,
                                durationMillis = 300,
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f)
                                            .background(cellColor)
                                            .border(
                                                width = if (isPeak) 2.dp else 1.dp,
                                                color =
                                                    if (isPeak) {
                                                        NeoBrutalismPalette.Ink
                                                    } else {
                                                        MaterialTheme.colorScheme
                                                            .onSurface
                                                            .copy(alpha = 0.18f)
                                                    },
                                            ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = dayOfMonth.toString(),
                                        fontSize = 9.sp,
                                        fontWeight =
                                            if (isPeak) {
                                                FontWeight.ExtraBold
                                            } else {
                                                FontWeight.Normal
                                            },
                                        color =
                                            if (dayMs > 0) {
                                                NeoBrutalismPalette.Ink
                                            } else {
                                                MaterialTheme.colorScheme
                                                    .onSurfaceVariant
                                            },
                                    )
                                }
                            }
                        } else {
                            Spacer(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NightCard(
    snapshot: RecapSnapshot,
    isCurrent: Boolean,
) {
    RecapCard(
        page = 4,
        isCurrent = isCurrent,
        playKey = snapshot.periodKey,
        accent = NeoBrutalismPalette.Pink,
        kickerTitle = stringResource(R.string.recap_card_night),
        title = stringResource(R.string.recap_night_title),
        intro = stringResource(R.string.recap_night_intro),
    ) { compact ->
        Column(modifier = Modifier.fillMaxSize()) {
            RecapRise(
                index = 3,
                isCurrent = isCurrent,
                playKey = snapshot.periodKey,
                scale = true,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val ink = MaterialTheme.colorScheme.onSurface
                    Canvas(
                        modifier =
                            Modifier
                                .size(if (compact) 56.dp else 72.dp)
                                .graphicsLayer {
                                    alpha = if (snapshot.nightRows.isEmpty()) 0.4f else 1f
                                },
                    ) {
                        // Crescent drawn, not an emoji: ink disc, yellow
                        // moon, ink bite taken out of the upper right.
                        drawCircle(color = ink, radius = size.minDimension / 2f)
                        drawCircle(
                            color = NeoBrutalismPalette.Yellow,
                            radius = size.minDimension * 0.34f,
                            center =
                                Offset(
                                    size.width * 0.44f,
                                    size.height * 0.56f,
                                ),
                        )
                        drawCircle(
                            color = ink,
                            radius = size.minDimension * 0.30f,
                            center =
                                Offset(
                                    size.width * 0.60f,
                                    size.height * 0.42f,
                                ),
                        )
                    }
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            text = "22:00 – 04:00",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = neoTertiaryTextColor(),
                        )
                        Text(
                            text =
                                if (snapshot.nightRows.isEmpty()) {
                                    stringResource(R.string.recap_night_empty)
                                } else {
                                    stringResource(
                                        R.string.recap_night_detail,
                                        formatListenTime(snapshot.nightTotalMs),
                                    )
                                },
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            if (snapshot.nightRows.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    snapshot.nightRows.forEachIndexed { index, row ->
                        RecapRise(
                            index = 4 + index,
                            isCurrent = isCurrent,
                            playKey = snapshot.periodKey,
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .neoPanel(
                                            shadowOffset =
                                                NeoBrutalismMetrics.SmallShadowOffset,
                                        )
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .neoPanel(
                                                surface = NeoBrutalismPalette.Pink,
                                                shadowOffset =
                                                    NeoBrutalismMetrics.SmallShadowOffset,
                                            )
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        text = row.lastPlayed,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = NeoBrutalismPalette.Ink,
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = row.title,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!row.artist.isNullOrBlank()) {
                                        Text(
                                            text = row.artist,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color =
                                                MaterialTheme.colorScheme
                                                    .onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = formatListenTime(row.ms),
                                    fontWeight = FontWeight.Bold,
                                    color = neoTertiaryTextColor(),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            RecapRise(index = 8, isCurrent = isCurrent, playKey = snapshot.periodKey) {
                RecapMiniBars(
                    values = snapshot.nightHours,
                    labels = listOf("22", "23", "00", "01", "02", "03"),
                    isCurrent = isCurrent,
                    accent = NeoBrutalismPalette.Pink,
                    barHeight = if (compact) 40 else 56,
                )
            }
        }
    }
}

/**
 * Simple Neo Brutalism share card drawn on Canvas, reusing the same
 * cache-share path as lyric image sharing. Fixed colors on purpose:
 * a shared image should look like Pagaska in both themes. The local
 * profile name is included when the user has set one.
 */
private fun drawRecapShareBitmap(
    periodLabel: String,
    profileLabel: String?,
    totalTime: String,
    topSong: String?,
    topArtist: String?,
): Bitmap {
    val width = 1080
    val height = 1350
    val bitmap = createBitmap(width, height)
    val canvas = AndroidCanvas(bitmap)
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
    if (profileLabel != null) {
        text(profileLabel, 120f, 465f, 48f, bold = true)
    }
    text(totalTime, 120f, 620f, 120f, bold = true)
    text("total listening time", 120f, 700f, 44f)
    if (topSong != null) {
        text("Top song", 120f, 850f, 44f, bold = true)
        text(topSong, 120f, 930f, 58f)
    }
    if (topArtist != null) {
        text("Top artist", 120f, 1060f, 44f, bold = true)
        text(topArtist, 120f, 1140f, 58f)
    }
    text("Pagaska Music", 120f, height - 140f, 44f, bold = true)
    return bitmap
}
