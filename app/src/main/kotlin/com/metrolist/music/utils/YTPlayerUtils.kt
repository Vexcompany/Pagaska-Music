/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.net.ConnectivityManager
import android.net.Uri
import androidx.media3.common.PlaybackException
import com.metrolist.innertube.NewPipeExtractor
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.YouTubeClient
import com.metrolist.innertube.models.YouTubeClient.Companion.WEB_REMIX
import com.metrolist.innertube.models.response.PlayerResponse
import com.metrolist.innertube.strategy.ContentAwareFallbackStrategy
import com.metrolist.innertube.strategy.ContentHints
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.utils.YTPlayerUtils.MAIN_CLIENT
import com.metrolist.music.utils.YTPlayerUtils.validateStatus
import com.metrolist.music.utils.cipher.CipherDeobfuscator
import com.metrolist.music.utils.cipher.FunctionNameExtractor
import com.metrolist.music.utils.cipher.PlayerJsFetcher
import com.metrolist.music.utils.potoken.PoTokenGenerator
import com.metrolist.music.utils.potoken.PoTokenResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import timber.log.Timber

object YTPlayerUtils {
    private const val logTag = "YTPlayerUtils"
    private const val TAG = "YTPlayerUtils"

    private val httpClient = OkHttpClient.Builder()
        .proxy(YouTube.proxy)
        .build()

    private val poTokenGenerator = PoTokenGenerator()

    private const val STREAM_CLIENT_FAILURE_TTL_MS = 5 * 60 * 1000L
    private data class FailedStreamClients(
        val clientIds: Set<String>,
        val failedAtMs: Long,
    )
    private val streamClientFailures =
        java.util.concurrent.ConcurrentHashMap<String, FailedStreamClients>()

    /** Exclude only the client that failed for this video; keep other clients available. */
    fun markStreamClientFailed(
        videoId: String,
        streamClientId: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        streamClientFailures.compute(videoId) { _, failures ->
            val active = failures?.takeIf {
                nowMs - it.failedAtMs in 0L until STREAM_CLIENT_FAILURE_TTL_MS
            }
            FailedStreamClients(active?.clientIds.orEmpty() + streamClientId, nowMs)
        }
    }

    fun failedStreamClients(
        videoId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Set<String> {
        val failures = streamClientFailures[videoId] ?: return emptySet()
        if ((nowMs - failures.failedAtMs) !in 0L until STREAM_CLIENT_FAILURE_TTL_MS) {
            streamClientFailures.remove(videoId, failures)
            return emptySet()
        }
        return failures.clientIds
    }

    internal fun clearStreamClientFailures(videoId: String) {
        streamClientFailures.remove(videoId)
    }

    /** A refreshed cipher config can make previously rejected stream clients usable again. */
    fun clearStreamClientFailures() {
        streamClientFailures.clear()
    }

    private fun streamClientId(client: YouTubeClient): String =
        "${client.clientName}@${client.clientVersion}"

    // Compatibility wrappers for existing call sites while recovery is migrated.
    fun markWebRemixFailed(videoId: String) = markStreamClientFailed(videoId, streamClientId(WEB_REMIX))
    fun clearWebRemixFailures() = clearStreamClientFailures()

    // Fire-and-forget scope for the cipher config self-heal triggered when a cipher client fails
    // stream validation during resolution. Only WEB_REMIX skips HEAD validation (so its bad URL
    // 403s on ExoPlayer and hits MusicService's handler); WEB_CREATOR / TVHTML5 / WEB are validated
    // here and never reach ExoPlayer, so without this trigger a WEB_REMIX-disabled user would never
    // self-heal a stale/wrong cipher config. Kept off the resolution coroutine so the (network)
    // refresh never blocks falling through to the next client.
    private val cipherRefreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val MAIN_CLIENT: YouTubeClient = WEB_REMIX
    private val fallbackStrategy = ContentAwareFallbackStrategy()

    /** Client names disabled by the user in Settings → Stream sources. Updated reactively by MusicService. */
    @Volatile
    var disabledStreamClients: Set<String> = emptySet()

    // A stable video id used only to warm the local BotGuard token generator; the token is
    // discarded. PoToken generation is a local WebView computation (no YouTube /player call), so
    // this triggers no network request to YouTube for the video itself.
    private const val POTOKEN_WARMUP_VIDEO_ID = "jNQXAC9IVRw"

    /**
     * Best-effort warm-up of the PoToken/BotGuard generator (BotGuard cold-start is ~2–5s) so the
     * first real playback skips it. Requires a session (visitorData); the caller should gate this on
     * visitorData being ready. The cipher WebView warm-up is separate (CipherDeobfuscator.prewarm)
     * since it needs no session. Failure is swallowed; playback falls back to lazy init unchanged.
     */
    suspend fun prewarmPoToken() {
        val sessionId = YouTube.visitorData ?: return
        if (!MAIN_CLIENT.useWebPoTokens) return
        runCatching {
            withContext(Dispatchers.IO) {
                poTokenGenerator.getWebClientPoToken(POTOKEN_WARMUP_VIDEO_ID, sessionId)
            }
        }.onFailure { Timber.tag(TAG).w(it, "PoToken prewarm skipped: ${it.message}") }
    }

    data class PlaybackData(
        val audioConfig: PlayerResponse.PlayerConfig.AudioConfig?,
        val videoDetails: PlayerResponse.VideoDetails?,
        val playbackTracking: PlayerResponse.PlaybackTracking?,
        val format: PlayerResponse.StreamingData.Format,
        val streamUrl: String,
        val streamExpiresInSeconds: Int,
        val streamClient: String = "unknown",
        val streamClientId: String = "unknown",
    )

    /**
     * Resolved video stream for the Audio/Video toggle (Irisan 0+1).
     * [audioUrl] is null for a muxed format (audio+video in one file);
     * when non-null the caller must merge it with [videoUrl]
     * (adaptive video-only + audio-only from the same response).
     */
    data class VideoPlaybackData(
        val videoUrl: String,
        val audioUrl: String?,
        val height: Int?,
        val qualityLabel: String?,
        val streamExpiresInSeconds: Int,
        val streamClient: String = "unknown",
    )

    /**
     * Resolve a playable video stream for [videoId] through the same
     * client/cipher/PoToken pipeline as audio playback. Quality is capped
     * at 720p, or 480p on a metered network, to bound data use.
     * Failure is a plain [Result.failure]; the caller stays on audio.
     */
    suspend fun videoResponseForPlayback(
        videoId: String,
        connectivityManager: ConnectivityManager,
    ): Result<VideoPlaybackData> = runCatching {
        val maxHeight = if (connectivityManager.isActiveNetworkMetered) 480 else 720
        Timber.tag(TAG).d("=== VIDEO RESPONSE FOR PLAYBACK === videoId=$videoId maxHeight=$maxHeight")

        val signatureTimestamp = getSignatureTimestampOrNull(videoId)
        var poToken: PoTokenResult? = null
        val sessionId = YouTube.visitorData
        if (MAIN_CLIENT.useWebPoTokens && sessionId != null) {
            try {
                poToken = poTokenGenerator.getWebClientPoToken(videoId, sessionId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(logTag).e(e, "PoToken generation failed for video: ${e.message}")
            }
        }

        val mainPlayerResponse = YouTube
            .player(videoId, null, MAIN_CLIENT, signatureTimestamp.timestamp, poToken?.playerRequestPoToken)
            .onFailure { Timber.tag(logTag).w(it, "Video metadata client failed; continuing with fallbacks") }
            .getOrNull()
        val wasAgeRestricted = mainPlayerResponse?.playabilityStatus.isAgeRestrictedForPlayback()
        val isLoggedIn = YouTube.cookie != null

        val allClients = fallbackStrategy.resolveClients(ContentHints())
        val failedIds = failedStreamClients(videoId)
        var clients = allClients.filterNot { streamClientId(it) in failedIds }
        if (clients.isEmpty()) clients = allClients

        for ((clientIndex, client) in clients.withIndex()) {
            currentCoroutineContext().ensureActive()
            val disabledName = if (client.clientName == "TVHTML5_SIMPLY") "TVHTML5" else client.clientName
            if (disabledName in disabledStreamClients) continue
            if (client.loginRequired && !isLoggedIn) continue
            if (client.requirePoToken && poToken == null) continue

            val streamPlayerResponse = if (client == MAIN_CLIENT) {
                mainPlayerResponse
            } else {
                val clientPoToken = if (client.useWebPoTokens) poToken?.playerRequestPoToken else null
                val clientSigTimestamp = if (wasAgeRestricted) null else signatureTimestamp.timestamp
                YouTube.player(videoId, null, client, clientSigTimestamp, clientPoToken)
                    .onFailure { Timber.tag(logTag).e(it, "video player() FAILED for %s", client.clientName) }
                    .getOrNull()
            }
            if (streamPlayerResponse?.playabilityStatus?.status != "OK") continue

            val responseToUse = if (wasAgeRestricted) {
                streamPlayerResponse
            } else {
                YouTube.newPipePlayer(videoId, streamPlayerResponse) ?: streamPlayerResponse
            }

            // Irisan 0 spike evidence in logcat: what this client actually offers.
            val muxedHeights = responseToUse.streamingData?.formats
                ?.filter { it.width != null }?.mapNotNull { it.height }?.sorted()
            val adaptiveHeights = responseToUse.streamingData?.adaptiveFormats
                ?.filter { it.width != null }?.mapNotNull { it.height }?.distinct()?.sorted()
            Timber.tag(TAG).i(
                "Video formats client=${client.clientName} videoId=$videoId " +
                    "muxedHeights=$muxedHeights adaptiveHeights=$adaptiveHeights",
            )

            val (videoFormat, audioFormat) = findVideoFormat(responseToUse, maxHeight) ?: continue
            val expires = streamPlayerResponse.streamingData?.expiresInSeconds ?: continue

            var videoUrl = findUrlOrNull(
                videoFormat, videoId, responseToUse,
                skipNewPipe = wasAgeRestricted, allowAudioFallback = false,
            ) ?: continue
            var audioUrl = audioFormat?.let {
                findUrlOrNull(
                    it, videoId, responseToUse,
                    skipNewPipe = wasAgeRestricted, allowAudioFallback = false,
                )
            }
            if (audioFormat != null && audioUrl == null) continue

            val needsNTransform = client.useWebPoTokens ||
                client.clientName in listOf("WEB", "WEB_REMIX", "WEB_CREATOR", "TVHTML5")
            if (needsNTransform) {
                try {
                    videoUrl = CipherDeobfuscator.transformNParamInUrl(videoUrl)
                    audioUrl = audioUrl?.let { CipherDeobfuscator.transformNParamInUrl(it) }
                    val pot = poToken?.streamingDataPoToken
                    if (client.useWebPoTokens && pot != null) {
                        fun appendPot(url: String) =
                            url + (if ("?" in url) "&" else "?") + "pot=" + Uri.encode(pot)
                        videoUrl = appendPot(videoUrl)
                        audioUrl = audioUrl?.let { appendPot(it) }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Video n-transform/pot failed: ${e.message}")
                }
            }

            // Same validation policy as audio: WEB_REMIX CDN URLs can 403 on
            // HEAD yet serve the byte-range GET ExoPlayer makes, except
            // UGC/podcast content which audio does validate; the last
            // client is accepted unvalidated, also like audio.
            val musicVideoType = streamPlayerResponse.videoDetails?.musicVideoType
            val isUgcOrPodcast = musicVideoType == "MUSIC_VIDEO_TYPE_UGC" ||
                musicVideoType?.contains("PODCAST") == true ||
                musicVideoType == null
            val skipValidation = clientIndex == clients.lastIndex ||
                (client.clientName == "WEB_REMIX" && !isUgcOrPodcast)
            if (!skipValidation && !validateStatus(videoUrl)) {
                Timber.tag(logTag).d("Video stream validation failed for client: ${client.clientName}")
                continue
            }

            Timber.tag(TAG).i(
                "Video playback: client=${client.clientName}, videoId=$videoId, " +
                    "itag=${videoFormat.itag}, height=${videoFormat.height}, muxed=${audioFormat == null}",
            )
            return@runCatching VideoPlaybackData(
                videoUrl = videoUrl,
                audioUrl = audioUrl,
                height = videoFormat.height,
                qualityLabel = videoFormat.qualityLabel,
                streamExpiresInSeconds = expires,
                streamClient = client.clientName,
            )
        }
        throw Exception("No playable video format found")
    }

    /**
     * Pick a video format at or below [maxHeight]. Returns the video format
     * paired with an audio format to merge, or null audio for muxed.
     * Muxed wins unless adaptive offers a taller picture, because a single
     * file cannot drift out of sync.
     */
    private fun findVideoFormat(
        playerResponse: PlayerResponse,
        maxHeight: Int,
    ): Pair<PlayerResponse.StreamingData.Format, PlayerResponse.StreamingData.Format?>? {
        val streamingData = playerResponse.streamingData ?: return null
        val isLiveContent = playerResponse.videoDetails?.musicVideoType
            ?.contains("LIVE", ignoreCase = true) == true
        val expectedDurationMs = if (isLiveContent) {
            null
        } else {
            playerResponse.videoDetails?.lengthSeconds?.toLongOrNull()
                ?.takeIf { it > 0 }?.times(1000)
        }
        fun isFullLength(format: PlayerResponse.StreamingData.Format): Boolean {
            val approxMs = format.approxDurationMs?.toLongOrNull()
            return approxMs == null || expectedDurationMs == null ||
                approxMs * 2 >= expectedDurationMs
        }
        fun codecScore(mimeType: String): Int = when {
            mimeType.contains("avc1", ignoreCase = true) -> 2
            mimeType.contains("vp9", ignoreCase = true) ||
                mimeType.contains("vp09", ignoreCase = true) -> 1
            else -> 0
        }

        val muxed = streamingData.formats.orEmpty()
            .filter { format ->
                format.width != null &&
                    (minOf(format.width ?: Int.MAX_VALUE, format.height ?: Int.MAX_VALUE)) <= maxHeight &&
                    format.mimeType.startsWith("video/") &&
                    format.mimeType.contains("mp4a", ignoreCase = true) &&
                    isFullLength(format)
            }
            .maxWithOrNull(
                compareBy<PlayerResponse.StreamingData.Format> { it.height ?: 0 }
                    .thenBy { codecScore(it.mimeType) }
                    .thenBy { it.bitrate },
            )

        val adaptiveCandidates = streamingData.adaptiveFormats
            .filter { format ->
                format.width != null &&
                    (minOf(format.width ?: Int.MAX_VALUE, format.height ?: Int.MAX_VALUE)) <= maxHeight &&
                    format.mimeType.startsWith("video/") &&
                    isFullLength(format)
            }
        // AVC decodes everywhere; a taller AV1/VP9 that the phone cannot
        // decode is worse than a shorter AVC that plays.
        val adaptiveVideo = adaptiveCandidates
            .filter { codecScore(it.mimeType) == 2 }
            .ifEmpty { adaptiveCandidates }
            .maxWithOrNull(
                compareBy<PlayerResponse.StreamingData.Format> { it.height ?: 0 }
                    .thenBy { codecScore(it.mimeType) }
                    .thenBy { it.bitrate },
            )
        val adaptiveAudio = streamingData.adaptiveFormats
            .filter { it.isAudio && it.isOriginal && isFullLength(it) }
            .let { candidates ->
                candidates.filter { it.bitrate <= 160_000 }
                    .maxWithOrNull(
                        compareBy<PlayerResponse.StreamingData.Format> {
                            if (it.mimeType.contains("mp4a", ignoreCase = true)) 1 else 0
                        }.thenBy { it.bitrate },
                    ) ?: candidates.minByOrNull { it.bitrate }
            }

        return when {
            muxed != null &&
                (adaptiveVideo == null || (muxed.height ?: 0) >= (adaptiveVideo.height ?: 0)) ->
                muxed to null
            adaptiveVideo != null && adaptiveAudio != null ->
                adaptiveVideo to adaptiveAudio
            muxed != null -> muxed to null
            else -> null
        }
    }

    /**
     * Custom player response intended to use for playback.
     * Metadata like audioConfig and videoDetails are from [MAIN_CLIENT].
     * Metadata and stream formats may come from different clients.
     */
    suspend fun playerResponseForPlayback(
        videoId: String,
        playlistId: String? = null,
        audioQuality: AudioQuality,
        connectivityManager: ConnectivityManager,
        contentHints: ContentHints = ContentHints(),
    ): Result<PlaybackData> = runCatching {
        Timber.tag(TAG).d("=== PLAYER RESPONSE FOR PLAYBACK ===")
        Timber.tag(TAG).d("videoId: $videoId")
        Timber.tag(TAG).d("playlistId: $playlistId")
        Timber.tag(TAG).d("audioQuality: $audioQuality")

        // Check if this is an uploaded/privately owned track
        val isUploadedTrack = contentHints.isUploaded == true ||
            playlistId == "MLPT" || playlistId?.contains("MLPT") == true
        Timber.tag(TAG).d("Content type detection (preliminary):")
        Timber.tag(TAG).d("  isUploadedTrack (from playlistId): $isUploadedTrack")

        val isLoggedIn = YouTube.cookie != null
        Timber.tag(TAG).d("Authentication status: ${if (isLoggedIn) "LOGGED_IN" else "ANONYMOUS"}")

        // Get signature timestamp (same as before for normal content)
        val signatureTimestamp = getSignatureTimestampOrNull(videoId)
        Timber.tag(logTag).d("Signature timestamp: ${signatureTimestamp.timestamp}")

        // Generate PoToken
        var poToken: PoTokenResult? = null
        val sessionId = YouTube.visitorData
        if (MAIN_CLIENT.useWebPoTokens && sessionId != null) {
            Timber.tag(logTag).d("Generating PoToken for WEB_REMIX with sessionId")
            try {
                poToken = poTokenGenerator.getWebClientPoToken(videoId, sessionId)
                if (poToken != null) {
                    Timber.tag(logTag).d("PoToken generated successfully")
                }
            } catch (e: Exception) {
                Timber.tag(logTag).e(e, "PoToken generation failed: ${e.message}")
            }
        }

        // Try WEB_REMIX with signature timestamp and poToken (same as before)
        Timber.tag(logTag).d("Attempting to get player response using MAIN_CLIENT: ${MAIN_CLIENT.clientName}")
        val mainPlayerResponse = YouTube
            .player(videoId, playlistId, MAIN_CLIENT, signatureTimestamp.timestamp, poToken?.playerRequestPoToken)
            .onFailure { Timber.tag(logTag).w(it, "Metadata client failed; continuing with playback fallbacks") }
            .getOrNull()

        // Debug uploaded track response
        if (isUploadedTrack || playlistId?.contains("MLPT") == true) {
            println("[PLAYBACK_DEBUG] Main player response status: ${mainPlayerResponse?.playabilityStatus?.status}")
            println("[PLAYBACK_DEBUG] Playability reason: ${mainPlayerResponse?.playabilityStatus?.reason}")
            println("[PLAYBACK_DEBUG] Video details: title=${mainPlayerResponse?.videoDetails?.title}, videoId=${mainPlayerResponse?.videoDetails?.videoId}")
            println("[PLAYBACK_DEBUG] Streaming data null? ${mainPlayerResponse?.streamingData == null}")
            println("[PLAYBACK_DEBUG] Adaptive formats count: ${mainPlayerResponse?.streamingData?.adaptiveFormats?.size ?: 0}")
        }

        // LOGIN_REQUIRED can be either an account/token gate or a legacy age gate.
        // Only an explicit desktopLegacyAgeGateReason signal should classify it as age-restricted.
        val isAgeRestrictedFromResponse = mainPlayerResponse?.playabilityStatus.isAgeRestrictedForPlayback()
        val wasOriginallyAgeRestricted = isAgeRestrictedFromResponse

        var audioConfig = mainPlayerResponse?.playerConfig?.audioConfig
        var videoDetails = mainPlayerResponse?.videoDetails
        var playbackTracking = mainPlayerResponse?.playbackTracking
        var format: PlayerResponse.StreamingData.Format? = null
        var streamUrl: String? = null
        var streamExpiresInSeconds: Int? = null
        var streamPlayerResponse: PlayerResponse? = null

        // Keep the status for diagnostics while sharing the explicit age-gate classification.
        val currentStatus = mainPlayerResponse?.playabilityStatus?.status
        val isAgeRestricted = mainPlayerResponse?.playabilityStatus.isAgeRestrictedForPlayback()

        if (isAgeRestricted) {
            Timber.tag(logTag).d("Content is still age-restricted (status: $currentStatus), will try fallback clients")
            Timber.tag(TAG)
                .i("Age-restricted content detected: videoId=$videoId, status=$currentStatus")
        }

        val musicVideoType = mainPlayerResponse?.videoDetails?.musicVideoType.orEmpty()
        val effectiveHints = contentHints.copy(
            isExplicit = contentHints.isExplicit == true || isAgeRestrictedFromResponse,
            isKidsContent = contentHints.isKidsContent
                ?: musicVideoType.contains("KIDS", ignoreCase = true).takeIf { it },
            isLive = contentHints.isLive
                ?: musicVideoType.contains("LIVE", ignoreCase = true).takeIf { it },
            isUploaded = isUploadedTrack,
        )
        val allStreamClients = fallbackStrategy.resolveClients(effectiveHints)
        val failedClientIds = failedStreamClients(videoId)
        var streamClients = allStreamClients.filterNot { streamClientId(it) in failedClientIds }
        if (streamClients.isEmpty() && allStreamClients.isNotEmpty()) {
            Timber.tag(logTag).w("All playback clients were previously rejected for videoId=$videoId; resetting exclusions")
            clearStreamClientFailures(videoId)
            streamClients = allStreamClients
        }

        var bestFallbackFormat: PlayerResponse.StreamingData.Format? = null
        var bestFallbackUrl: String? = null
        var bestFallbackExpiry: Int? = null
        var bestFallbackResponse: PlayerResponse? = null
        var bestFallbackClient: String? = null
        var bestFallbackClientId: String? = null
        var successClient: String? = null
        var successClientId: String? = null

        val hasHighQuality = mainPlayerResponse?.streamingData?.adaptiveFormats?.any { it.audioQuality == "AUDIO_QUALITY_HIGH" } == true

        for ((clientIndex, client) in streamClients.withIndex()) {
            // reset for each client
            format = null
            streamUrl = null
            streamExpiresInSeconds = null

            // decide which client to use for streams and load its player response
            val disabledClientName = if (client.clientName == "TVHTML5_SIMPLY") {
                "TVHTML5"
            } else {
                client.clientName
            }
            if (disabledClientName in disabledStreamClients) {
                Timber.tag(logTag).d("Skipping client ${client.clientName} - disabled in stream sources")
                continue
            }

            if (client.loginRequired && !isLoggedIn) {
                Timber.tag(logTag).d("Skipping client ${client.clientName} - requires login")
                continue
            }

            if (client.requirePoToken && poToken == null) {
                Timber.tag(logTag).d("Skipping client ${client.clientName} - requires a PoToken")
                continue
            }

            if (client == MAIN_CLIENT) {
                streamPlayerResponse = mainPlayerResponse
                Timber.tag(logTag).d("Reusing response from metadata client: ${client.clientName}")
            } else {
                Timber.tag(logTag).d("Trying fallback client ${clientIndex + 1}/${streamClients.size}: ${client.clientName}")
                Timber.tag(logTag).d("Fetching player response for fallback client: ${client.clientName}")
                // Only pass poToken for clients that support it
                val clientPoToken = if (client.useWebPoTokens) poToken?.playerRequestPoToken else null
                // Skip signature timestamp for age-restricted (faster), use it for normal content
                val clientSigTimestamp = if (wasOriginallyAgeRestricted) null else signatureTimestamp.timestamp
                streamPlayerResponse =
                    YouTube.player(videoId, playlistId, client, clientSigTimestamp, clientPoToken)
                        .onFailure {
                            Timber.tag(logTag).e(it, "player() request FAILED for %s", client.clientName)
                        }.getOrNull()
            }

            // process current client response
            if (streamPlayerResponse?.playabilityStatus?.status == "OK") {
                Timber.tag(logTag).d("Player response status OK for client: ${client.clientName}")
                videoDetails = videoDetails ?: streamPlayerResponse.videoDetails
                playbackTracking = playbackTracking ?: streamPlayerResponse.playbackTracking

                // Skip NewPipe for age-restricted content (NewPipe doesn't use our auth)
                val responseToUse = if (wasOriginallyAgeRestricted) {
                    Timber.tag(logTag).d("Skipping NewPipe for age-restricted content")
                    streamPlayerResponse
                } else {
                    // Try to get streams using newPipePlayer method
                    val newPipeResponse = YouTube.newPipePlayer(videoId, streamPlayerResponse)
                    newPipeResponse ?: streamPlayerResponse
                }

                if (audioConfig == null) {
                    audioConfig = responseToUse.playerConfig?.audioConfig

                    if (audioConfig != null) {
                        Timber.tag(logTag).d("AudioConfig obtained from response of client: ${client.clientName}")
                    } else {
                        Timber.tag(logTag).d("No audioConfig found in responseToUse.")
                    }
                }

                format =
                    findFormat(
                        responseToUse,
                        audioQuality,
                        connectivityManager,
                    )

                if (format == null) {
                    Timber.tag(logTag).d("No suitable format found for client: ${client.clientName}")
                    continue
                }

                Timber.tag(logTag).d("Format found: ${format.mimeType}, bitrate: ${format.bitrate}")

                streamUrl = findUrlOrNull(format, videoId, responseToUse, skipNewPipe = wasOriginallyAgeRestricted)
                if (streamUrl == null) {
                    Timber.tag(logTag).d("Stream URL not found for format")
                    continue
                }

                // Apply n-transform for throttle parameter handling
                val currentClient = client

                val musicVideoType = streamPlayerResponse.videoDetails?.musicVideoType

                Timber.tag(TAG).d("=== N-TRANSFORM DECISION ===")
                Timber.tag(TAG).d("Content type analysis:")
                Timber.tag(TAG).d("  musicVideoType: $musicVideoType")
                Timber.tag(TAG).d("  isUploadedTrack (from playlistId): $isUploadedTrack")
                Timber.tag(TAG).d("  wasOriginallyAgeRestricted: $wasOriginallyAgeRestricted")
                Timber.tag(TAG).d("Client analysis:")
                Timber.tag(TAG).d("  currentClient: ${currentClient.clientName}")
                Timber.tag(TAG).d("  useWebPoTokens: ${currentClient.useWebPoTokens}")

                // Apply n-transform and PoToken for web clients (WEB, WEB_REMIX, WEB_CREATOR, TVHTML5)
                val needsNTransform = currentClient.useWebPoTokens ||
                    currentClient.clientName in listOf("WEB", "WEB_REMIX", "WEB_CREATOR", "TVHTML5")

                Timber.tag(TAG).d("N-transform decision:")
                Timber.tag(TAG).d("  needsNTransform: $needsNTransform")
                Timber.tag(TAG).d("  Reason: useWebPoTokens=${currentClient.useWebPoTokens}, " +
                    "clientInList=${currentClient.clientName in listOf("WEB", "WEB_REMIX", "WEB_CREATOR", "TVHTML5")}")

                if (needsNTransform) {
                    try {
                        Timber.tag(TAG).d("Applying n-transform to stream URL...")
                        Timber.tag(TAG).d("  Original URL length: ${streamUrl.length}")
                        Timber.tag(TAG).d("  Original URL preview: ${streamUrl.take(100)}...")

                        val originalUrl = streamUrl
                        // Use CipherDeobfuscator for n-transform (fixed implementation)
                        streamUrl = CipherDeobfuscator.transformNParamInUrl(streamUrl)

                        Timber.tag(TAG).d("  Transformed URL length: ${streamUrl.length}")
                        Timber.tag(TAG).d("  URL changed: ${originalUrl != streamUrl}")

                        // Append pot= parameter with streaming data poToken
                        val needsPoToken = currentClient.useWebPoTokens && poToken?.streamingDataPoToken != null
                        Timber.tag(TAG).d("PoToken decision:")
                        Timber.tag(TAG).d("  needsPoToken: $needsPoToken")
                        Timber.tag(TAG).d("  hasStreamingDataPoToken: ${poToken?.streamingDataPoToken != null}")

                        if (needsPoToken) {
                            Timber.tag(TAG).d("Appending pot= parameter to stream URL")
                            val separator = if ("?" in streamUrl) "&" else "?"
                            streamUrl = "${streamUrl}${separator}pot=${Uri.encode(poToken.streamingDataPoToken)}"
                            Timber.tag(TAG).d("  Final URL length (with pot): ${streamUrl.length}")
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e // request superseded/cancelled — abort cleanly, don't validate an un-transformed URL
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "N-transform or pot append failed: ${e.message}")
                        Timber.tag(TAG).e("Stack trace: ${e.stackTraceToString().take(500)}")
                        // Continue with original URL
                    }
                } else {
                    Timber.tag(TAG).d("Skipping n-transform (not required for this client/content)")
                }

                streamExpiresInSeconds = streamPlayerResponse.streamingData?.expiresInSeconds
                if (streamExpiresInSeconds == null) {
                    Timber.tag(logTag).d("Stream expiration time not found")
                    continue
                }

                Timber.tag(logTag).d("Stream expires in: $streamExpiresInSeconds seconds")

                fun scoreFallbackQuality(quality: String?): Int = when (quality) {
                    "AUDIO_QUALITY_HIGH" -> 3
                    "AUDIO_QUALITY_MEDIUM" -> 2
                    "AUDIO_QUALITY_LOW" -> 1
                    else -> 0
                }

                fun scoreFallbackCodec(mimeType: String): Int = when {
                    mimeType.contains("opus", ignoreCase = true) -> 2
                    mimeType.contains("mp4a", ignoreCase = true) -> 1
                    else -> 0
                }

                if (audioQuality == AudioQuality.HIGH && format.audioQuality != "AUDIO_QUALITY_HIGH" && hasHighQuality) {
                    val isBetter = bestFallbackFormat == null ||
                        compareValuesBy(
                            format, bestFallbackFormat,
                            { scoreFallbackQuality(it.audioQuality) },
                            { it.audioChannels ?: 2 },
                            { scoreFallbackCodec(it.mimeType) },
                            { it.bitrate }
                        ) > 0
                    if (isBetter) {
                        Timber.tag(logTag).d("Saving fallback format: ${format.mimeType}, bitrate: ${format.bitrate}")
                        bestFallbackFormat = format
                        bestFallbackUrl = streamUrl
                        bestFallbackExpiry = streamExpiresInSeconds
                        bestFallbackResponse = streamPlayerResponse
                        bestFallbackClient = currentClient.clientName
                        bestFallbackClientId = streamClientId(currentClient)
                    }
                    continue
                }

                if (clientIndex == streamClients.lastIndex) {
                    /** skip [validateStatus] for last client */
                    Timber.tag(logTag).d("Using last fallback client without validation: ${client.clientName}")
                    Timber.tag(TAG)
                        .i("Playback: client=${currentClient.clientName}, videoId=$videoId")
                    successClient = currentClient.clientName
                    successClientId = streamClientId(currentClient)
                    break
                }

                // WEB_REMIX authenticated CDN URLs can 403 on HEAD yet serve fine on the byte-range
                // GET that ExoPlayer makes. Skip HEAD validation for the main client and let ExoPlayer
                // try directly unless this client profile was previously rejected for this video.
                // Rejected profiles are removed from the candidate list before the loop.
                
                val isUgcOrPodcast = musicVideoType == "MUSIC_VIDEO_TYPE_UGC" ||
                                     musicVideoType?.contains("PODCAST") == true ||
                                     musicVideoType == null

                if (currentClient.clientName == "WEB_REMIX" && !isUgcOrPodcast) {
                    Timber.tag(logTag).d("WEB_REMIX — skipping HEAD validation, letting ExoPlayer try directly")
                    Timber.tag(TAG).i("Playback: client=${currentClient.clientName}, videoId=$videoId")
                    successClient = currentClient.clientName
                    successClientId = streamClientId(currentClient)
                    break
                }

                if (validateStatus(streamUrl)) {
                    // working stream found
                    Timber.tag(logTag).d("Stream validated successfully with client: ${currentClient.clientName}")
                    // Log for release builds
                    Timber.tag(TAG).i("Playback: client=${currentClient.clientName}, videoId=$videoId")
                    successClient = currentClient.clientName
                    successClientId = streamClientId(currentClient)
                    break
                } else {
                    Timber.tag(logTag).d("Stream validation failed for client: ${currentClient.clientName}")
                    // A cipher client failing validation can mean a wrong-but-non-throwing signature
                    // from a stale/wrong player config — caught here at resolution, so it never
                    // reaches ExoPlayer and MusicService's 403 handler never fires. Ask the cipher to
                    // re-fetch its config (rate-limited, off this coroutine); if it changes, the
                    // cipher rebuilds its WebView and the next resolution returns to this client — no
                    // app restart. This is what covers WEB_CREATOR/TVHTML5/WEB-only users.
                    if (needsNTransform) {
                        cipherRefreshScope.launch {
                            if (CipherDeobfuscator.onStreamRejected()) clearStreamClientFailures()
                        }
                    }
                }
            } else {
                Timber.tag(logTag).d("Player response status not OK: ${streamPlayerResponse?.playabilityStatus?.status}, reason: ${streamPlayerResponse?.playabilityStatus?.reason}")
            }
        }

        if (audioQuality == AudioQuality.HIGH && format?.audioQuality != "AUDIO_QUALITY_HIGH" && bestFallbackFormat != null) {
            Timber.tag(logTag).d("Using best fallback format: ${bestFallbackFormat.mimeType}, bitrate: ${bestFallbackFormat.bitrate}")
            format = bestFallbackFormat
            streamUrl = bestFallbackUrl
            streamExpiresInSeconds = bestFallbackExpiry
            streamPlayerResponse = bestFallbackResponse
            successClient = bestFallbackClient
            successClientId = bestFallbackClientId
        }

        if (streamPlayerResponse == null) {
            Timber.tag(logTag).e("Bad stream player response - all clients failed")
            if (isUploadedTrack) {
                println("[PLAYBACK_DEBUG] FAILURE: All clients failed for uploaded track videoId=$videoId")
            }
            throw Exception("Bad stream player response")
        }

        if (streamPlayerResponse.playabilityStatus.status != "OK") {
            val errorReason = streamPlayerResponse.playabilityStatus.reason
            // YouTube can surface generic reasons (including error 2000) for restricted or
            // unavailable streams. Do not attribute this generic status to the player engine alone.
            Timber.tag(logTag).e("Playability status not OK: $errorReason")
            if (isUploadedTrack) {
                println("[PLAYBACK_DEBUG] FAILURE: Playability not OK for uploaded track - status=${streamPlayerResponse.playabilityStatus.status}, reason=$errorReason")
            }
            throw PlaybackException(
                errorReason,
                null,
                PlaybackException.ERROR_CODE_REMOTE_ERROR
            )
        }

        if (streamExpiresInSeconds == null) {
            Timber.tag(logTag).e("Missing stream expire time")
            throw Exception("Missing stream expire time")
        }

        if (format == null) {
            Timber.tag(logTag).e("Could not find format")
            throw Exception("Could not find format")
        }

        if (streamUrl == null) {
            Timber.tag(logTag).e("Could not find stream url")
            throw Exception("Could not find stream url")
        }

        Timber.tag(logTag).d("Successfully obtained playback data with format: ${format.mimeType}, bitrate: ${format.bitrate}")
        if (isUploadedTrack) {
            println("[PLAYBACK_DEBUG] SUCCESS: Got playback data for uploaded track - format=${format.mimeType}, streamUrl=${streamUrl.take(100)}...")
        }
        PlaybackData(
            audioConfig,
            videoDetails,
            playbackTracking,
            format,
            streamUrl,
            streamExpiresInSeconds,
            streamClient = successClient ?: "unknown",
            streamClientId = successClientId ?: "unknown",
        )
    }.onFailure { e ->
        println("[PLAYBACK_DEBUG] EXCEPTION during playback for videoId=$videoId: ${e::class.simpleName}: ${e.message}")
        e.printStackTrace()
    }
    /**
     * Player response intended for metadata / playback-tracking retrieval.
     * Stream URLs of this response might not work so don't use them.
     */
    suspend fun playerResponseForMetadata(
        videoId: String,
        playlistId: String? = null,
    ): Result<PlayerResponse> {
        Timber.tag(logTag).d("Fetching metadata player response for videoId: $videoId using MAIN_CLIENT: ${MAIN_CLIENT.clientName}")
        val signatureTimestamp = getSignatureTimestampOrNull(videoId)
        val sessionId = YouTube.visitorData
        var poToken: PoTokenResult? = null
        if (MAIN_CLIENT.useWebPoTokens && sessionId != null) {
            try {
                poToken = poTokenGenerator.getWebClientPoToken(videoId, sessionId)
            } catch (_: Exception) { }
        }
        return YouTube.player(videoId, playlistId, WEB_REMIX, signatureTimestamp.timestamp, poToken?.playerRequestPoToken)
            .onSuccess { Timber.tag(logTag).d("Successfully fetched metadata player response") }
            .onFailure { Timber.tag(logTag).e(it, "Failed to fetch metadata player response") }
    }

    private fun findFormat(
        playerResponse: PlayerResponse,
        audioQuality: AudioQuality,
        connectivityManager: ConnectivityManager,
    ): PlayerResponse.StreamingData.Format? {
        Timber.tag(logTag).d("Finding format with audioQuality: $audioQuality, network metered: ${connectivityManager.isActiveNetworkMetered}")

        val adaptiveFormats = playerResponse.streamingData?.adaptiveFormats ?: return null

        val audioCapableFormats = adaptiveFormats.filter { it.isAudio }
        if (audioCapableFormats.isEmpty()) return null

        // Tolak format yang durasinya jauh lebih pendek dari durasi lagu yang diminta
        // (preview ~30 detik). Fail-open: bila data durasi tidak lengkap/tidak bisa
        // diparse, format TIDAK ditolak — guard ini tidak boleh membuat lagu yang
        // tadinya bisa diputar menjadi gagal total.
        // Konten live dilewati: durasi live tidak bermakna. VideoDetails tidak punya
        // penanda isLiveContent; pakai musicVideoType yang berisi "LIVE" (heuristik
        // yang sama dipakai pemanggil di atas untuk ContentHints.isLive).
        val isLiveContent = playerResponse.videoDetails?.musicVideoType
            ?.contains("LIVE", ignoreCase = true) == true
        val expectedDurationMs = if (isLiveContent) {
            null
        } else {
            playerResponse.videoDetails?.lengthSeconds?.toLongOrNull()
                ?.takeIf { it > 0 }?.times(1000)
        }

        val fullFormats = audioCapableFormats.filter { format ->
            val approxMs = format.approxDurationMs?.toLongOrNull()
            // Tolak hanya bila KEDUA durasi diketahui dan format < 50% durasi lagu.
            // Bila approxDurationMs null/tidak valid, atau durasi lagu tidak diketahui,
            // format lolos (fail-open).
            if (approxMs == null || expectedDurationMs == null) true
            else approxMs * 2 >= expectedDurationMs
        }

        val candidates = fullFormats.ifEmpty {
            // Semua format audio ternyata "preview": jangan kembalikan null (lagu
            // akan gagal total). Pakai format terbaik yang ada, tapi log keras supaya
            // terlihat di logcat.
            Timber.tag(logTag).w(
                "Semua format audio tampak preview untuk videoId=${playerResponse.videoDetails?.videoId} " +
                    "(durasi lagu ${expectedDurationMs}ms); memakai format terbaik yang tersedia"
            )
            audioCapableFormats
        }

        val maxBitrate = candidates.maxOfOrNull { it.bitrate } ?: return null

        fun scoreCodec(mimeType: String): Int = when {
            mimeType.contains("opus", ignoreCase = true) -> 2
            mimeType.contains("mp4a", ignoreCase = true) -> 1
            else -> 0
        }

        val format = when (audioQuality) {
            AudioQuality.HIGH -> {
                candidates.maxWithOrNull(
                    compareBy<PlayerResponse.StreamingData.Format> { format ->
                        when (format.audioQuality) {
                            "AUDIO_QUALITY_HIGH" -> 3
                            "AUDIO_QUALITY_MEDIUM" -> 2
                            "AUDIO_QUALITY_LOW" -> 1
                            else -> 0
                        }
                    }.thenBy { it.audioChannels ?: 2 }
                        .thenBy { scoreCodec(it.mimeType) }
                        .thenBy { it.bitrate }
                )
            }

            AudioQuality.LOW -> {
                val cappedFormats = candidates.filter { it.bitrate <= 128000 }
                val lowFormat = cappedFormats
                    .filter { it.isOriginal }
                    .maxByOrNull { it.bitrate }
                    ?: cappedFormats.maxByOrNull { it.bitrate }
                    ?: candidates
                        .filter { it.isOriginal }
                        .minByOrNull { kotlin.math.abs(it.bitrate.toDouble() - 128000.0) }
                    ?: candidates.maxByOrNull { it.bitrate }

                if (lowFormat != null) {
                    Timber.tag(logTag).d("Selected LOW format: itag=${lowFormat.itag}, bitrate: ${lowFormat.bitrate}")
                }

                lowFormat
            }

            AudioQuality.AUTO -> {
                val targetBitrate = if (connectivityManager.isActiveNetworkMetered) 128000.0 else maxBitrate.toDouble()
                val cappedFormats = candidates.filter { it.bitrate <= targetBitrate }
                val autoFormat = cappedFormats
                    .filter { it.isOriginal }
                    .maxByOrNull { it.bitrate }
                    ?: cappedFormats.maxByOrNull { it.bitrate }
                    ?: candidates
                        .filter { it.isOriginal }
                        .minByOrNull { kotlin.math.abs(it.bitrate - targetBitrate) }
                    ?: candidates.maxByOrNull { it.bitrate }

                if (autoFormat != null) {
                    Timber.tag(logTag).d("Selected AUTO format: itag=${autoFormat.itag}, bitrate: ${autoFormat.bitrate}")
                }

                autoFormat
            }
        }

        if (format != null) {
            Timber.tag(logTag).d("Selected format: itag=${format.itag}, mimeType=${format.mimeType}, bitrate=${format.bitrate}, audioQuality label: ${format.audioQuality}, approxDurationMs=${format.approxDurationMs}, contentLength=${format.contentLength}")
        } else {
            Timber.tag(logTag).d("No suitable audio format found")
        }

        return format
    }
    /**
     * Checks if the stream url returns a successful status.
     * If this returns true the url is likely to work.
     * If this returns false the url might cause an error during playback.
     */
    private fun validateStatus(url: String): Boolean {
        Timber.tag(logTag).d("Validating stream URL status")
        try {
            val requestBuilder = okhttp3.Request.Builder()
                .head()
                .url(url)

            // Add authentication cookie for privately owned tracks
            YouTube.cookie?.let { cookie ->
                requestBuilder.addHeader("Cookie", cookie)
                println("[PLAYBACK_DEBUG] Added cookie to validation request")
            }

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                val isSuccessful = response.isSuccessful
                Timber.tag(logTag).d("Stream URL validation result: ${if (isSuccessful) "Success" else "Failed"} (${response.code})")
                return isSuccessful
            }
        } catch (e: Exception) {
            Timber.tag(logTag).e(e, "Stream URL validation failed with exception")
            reportException(e)
        }
        return false
    }
    data class SignatureTimestampResult(
        val timestamp: Int?,
        val isAgeRestricted: Boolean
    )

    private suspend fun getSignatureTimestampOrNull(videoId: String): SignatureTimestampResult {
        Timber.tag(logTag).d("Getting signature timestamp for videoId: $videoId")

        // Prefer the STS of the player the cipher actually deciphers with. The STS decides which
        // player generation YouTube mints the signatureCipher for; during A/B rollouts NewPipe's
        // independently fetched player can be a DIFFERENT generation, and a sig minted for one
        // player but deciphered by another 403s on the CDN. NewPipe is kept for age-restriction
        // detection and as the STS source only when the cipher player fetch fails.
        val cipherSts = try {
            CipherDeobfuscator.signatureTimestamp()
                ?.also { Timber.tag(logTag).d("Signature timestamp from cipher player: $it") }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e // cooperative cancellation: don't swallow, let the playback coroutine unwind
        } catch (e: Exception) {
            Timber.tag(logTag).e(e, "Cipher player STS fetch failed")
            null
        }

        val result = NewPipeExtractor.getSignatureTimestamp(videoId)
        return result.fold(
            onSuccess = { timestamp ->
                val chosen = cipherSts ?: timestamp
                Timber.tag(logTag).d("Signature timestamp resolved: cipher=$cipherSts newpipe=$timestamp -> using $chosen")
                SignatureTimestampResult(chosen, isAgeRestricted = false)
            },
            onFailure = { error ->
                val isAgeRestricted = error.message?.contains("age-restricted", ignoreCase = true) == true ||
                    error.cause?.message?.contains("age-restricted", ignoreCase = true) == true
                when {
                    isAgeRestricted -> {
                        Timber.tag(logTag).d("Age-restricted content detected from NewPipe")
                        Timber.tag(TAG).i("Age-restricted detected early via NewPipe: videoId=$videoId")
                    }
                    cipherSts != null -> {
                        // Non-fatal: the cipher player's STS already covers us, so NewPipe is just
                        // a fallback here — don't report its failure as an exception (avoids noise).
                        Timber.tag(logTag).w("NewPipe STS unavailable, using cipher player STS: ${error.message}")
                    }
                    else -> {
                        Timber.tag(logTag).e(error, "Failed to get signature timestamp via NewPipe")
                        reportException(error)
                    }
                }
                // The cipher player's STS is exactly the one the cipher will decipher with.
                Timber.tag(logTag).d("Signature timestamp resolved: cipher=$cipherSts (NewPipe failed)")
                SignatureTimestampResult(cipherSts, isAgeRestricted)
            }
        )
    }

    private suspend fun findUrlOrNull(
        format: PlayerResponse.StreamingData.Format,
        videoId: String,
        playerResponse: PlayerResponse,
        skipNewPipe: Boolean = false,
        allowAudioFallback: Boolean = true
    ): String? {
        Timber.tag(logTag).d("Finding stream URL for format: ${format.mimeType}, videoId: $videoId, skipNewPipe: $skipNewPipe")

        // First check if format already has a URL
        if (!format.url.isNullOrEmpty()) {
            Timber.tag(logTag).d("Using URL from format directly")
            return format.url
        }

        // Try custom cipher deobfuscation for signatureCipher formats
        val signatureCipher = format.signatureCipher ?: format.cipher
        if (!signatureCipher.isNullOrEmpty()) {
            Timber.tag(logTag).d("Format has signatureCipher, using custom deobfuscation")
            val customDeobfuscatedUrl = CipherDeobfuscator.deobfuscateStreamUrl(signatureCipher, videoId)
            if (customDeobfuscatedUrl != null) {
                Timber.tag(logTag).d("Stream URL obtained via custom cipher deobfuscation")
                return customDeobfuscatedUrl
            }
            Timber.tag(logTag).d("Custom cipher deobfuscation failed")
        }

        // Always try NewPipe signature deobfuscation - it doesn't need auth,
        // it just applies the cipher algorithm from player.js.
        // This is critical for privately-owned tracks where skipNewPipe is true.
        val deobfuscatedUrl = NewPipeExtractor.getStreamUrl(format, videoId)
        if (deobfuscatedUrl != null) {
            Timber.tag(logTag).d("Stream URL obtained via NewPipe deobfuscation")
            return deobfuscatedUrl
        }

        // Skip StreamInfo fallback for age-restricted or private content
        // (StreamInfo fetch may fail without auth for these)
        if (skipNewPipe) {
            Timber.tag(logTag).d("Skipping StreamInfo fallback for age-restricted/private content")
            return null
        }

        // Fallback: try to get URL from StreamInfo
        Timber.tag(logTag).d("Trying StreamInfo fallback for URL")
        val streamUrls = YouTube.getNewPipeStreamUrls(videoId)
        if (streamUrls.isNotEmpty()) {
            val streamUrl = streamUrls.find { it.first == format.itag }?.second
            if (streamUrl != null) {
                Timber.tag(logTag).d("Stream URL obtained from StreamInfo")
                return streamUrl
            }

            // If exact itag not found, try to find any audio stream.
            // Video resolution opts out: an audio URL is not a video.
            if (!allowAudioFallback) return null
            val audioStream = streamUrls.find { urlPair ->
                playerResponse.streamingData?.adaptiveFormats?.any {
                    it.itag == urlPair.first && it.isAudio
                } == true
            }?.second

            if (audioStream != null) {
                Timber.tag(logTag).d("Audio stream URL obtained from StreamInfo (different itag)")
                return audioStream
            }
        }

        Timber.tag(logTag).e("Failed to get stream URL")
        return null
    }

    fun forceRefreshForVideo(videoId: String) {
        Timber.tag(logTag).d("Force refreshing for videoId: $videoId")
    }
}
