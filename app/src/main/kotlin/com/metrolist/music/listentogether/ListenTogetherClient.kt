/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.RequiresPermission
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.metrolist.music.R
import com.metrolist.music.constants.ListenTogetherAutoApprovalKey
import com.metrolist.music.constants.ListenTogetherAutoApproveSuggestionsKey
import com.metrolist.music.constants.ListenTogetherIsHostKey
import com.metrolist.music.constants.ListenTogetherRoomCodeKey
import com.metrolist.music.constants.ListenTogetherServerUrlKey
import com.metrolist.music.constants.ListenTogetherSessionTimestampKey
import com.metrolist.music.constants.ListenTogetherSessionTokenKey
import com.metrolist.music.constants.ListenTogetherUserIdKey
import com.metrolist.music.profile.LocalProfile
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.PagaskaNotificationSound
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.utils.safeDataStoreEdit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import timber.log.Timber
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Connection state for the Listen Together feature
 */
enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

/**
 * Room role for the current user
 */
enum class RoomRole {
    HOST,
    GUEST,
    NONE,
}

/**
 * Log entry for debugging
 */
data class LogEntry(
    val timestamp: String,
    val level: LogLevel,
    val message: String,
    val details: String? = null,
)

enum class LogLevel {
    INFO,
    WARNING,
    ERROR,
    DEBUG,
}

/**
 * Pending action to execute when connected
 */
sealed class PendingAction {
    data class CreateRoom(
        val username: String,
    ) : PendingAction()

    data class JoinRoom(
        val roomCode: String,
        val username: String,
    ) : PendingAction()
}

/**
 * Event types for the Listen Together client
 */
sealed class ListenTogetherEvent {
    // Connection events
    data class Connected(
        val userId: String,
    ) : ListenTogetherEvent()

    data object Disconnected : ListenTogetherEvent()

    data class ConnectionError(
        val error: String,
    ) : ListenTogetherEvent()

    data class Reconnecting(
        val attempt: Int,
        val maxAttempts: Int,
    ) : ListenTogetherEvent()

    // Room events
    data class RoomCreated(
        val roomCode: String,
        val userId: String,
    ) : ListenTogetherEvent()

    data class JoinRequestReceived(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class JoinApproved(
        val roomCode: String,
        val userId: String,
        val state: RoomState,
    ) : ListenTogetherEvent()

    data class JoinRejected(
        val reason: String,
    ) : ListenTogetherEvent()

    /** Guest socket is open and the host has been asked; not in the room yet. */
    data class JoinPending(
        val userId: String,
    ) : ListenTogetherEvent()

    data class SuggestionApproved(
        val suggestionId: String,
        val trackTitle: String,
    ) : ListenTogetherEvent()

    data class SuggestionRejected(
        val suggestionId: String,
        val reason: String?,
    ) : ListenTogetherEvent()

    data class AutoApprovalChanged(
        val enabled: Boolean,
    ) : ListenTogetherEvent()

    data class UserJoined(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class UserLeft(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class HostChanged(
        val newHostId: String,
        val newHostName: String,
    ) : ListenTogetherEvent()

    data class Kicked(
        val reason: String,
    ) : ListenTogetherEvent()

    data class Reconnected(
        val roomCode: String,
        val userId: String,
        val state: RoomState,
        val isHost: Boolean,
    ) : ListenTogetherEvent()

    data class UserReconnected(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    data class UserDisconnected(
        val userId: String,
        val username: String,
    ) : ListenTogetherEvent()

    // Playback events
    data class PlaybackSync(
        val action: PlaybackActionPayload,
    ) : ListenTogetherEvent()

    data class BufferWait(
        val trackId: String,
        val waitingFor: List<String>,
    ) : ListenTogetherEvent()

    data class BufferComplete(
        val trackId: String,
    ) : ListenTogetherEvent()

    data class SyncStateReceived(
        val state: SyncStatePayload,
    ) : ListenTogetherEvent()

    // Error events
    data class ServerError(
        val code: String,
        val message: String,
    ) : ListenTogetherEvent()
}

/**
 * WebSocket client for Listen Together feature
 */
@Singleton
class ListenTogetherClient
    @Inject
    constructor(
        private val context: Context,
    ) {
        companion object {
            private const val TAG = "ListenTogether"
            private val DEFAULT_SERVER_URL = ListenTogetherServers.defaultServerUrl
            private const val MAX_RECONNECT_ATTEMPTS = 15 // Increased from 5 to 15
            private const val INITIAL_RECONNECT_DELAY_MS = 1000L // Start at 1 second
            private const val MAX_RECONNECT_DELAY_MS = 120000L // Cap at 2 minutes
            private const val PING_INTERVAL_MS = 25000L
            private const val INITIAL_PING_INTERVAL_MS = 250L
            private const val MAX_LOG_ENTRIES = 500
            private const val SESSION_GRACE_PERIOD_MS = 10 * 60 * 1000L // 10 minutes
            private const val MAX_QUEUE_TRACKS = 200 // server queue cap
            private const val BACKGROUND_DISCONNECT_DELAY_MS = 30 * 60 * 1000L // 30 minutes

            // Notification constants
            private const val NOTIFICATION_CHANNEL_ID = "listen_together_channel_v2"
            const val ACTION_APPROVE_JOIN = "com.metrolist.music.LISTEN_TOGETHER_APPROVE_JOIN"
            const val ACTION_REJECT_JOIN = "com.metrolist.music.LISTEN_TOGETHER_REJECT_JOIN"
            const val ACTION_APPROVE_SUGGESTION = "com.metrolist.music.LISTEN_TOGETHER_APPROVE_SUGGESTION"
            const val ACTION_REJECT_SUGGESTION = "com.metrolist.music.LISTEN_TOGETHER_REJECT_SUGGESTION"
            const val EXTRA_USER_ID = "extra_user_id"
            const val EXTRA_SUGGESTION_ID = "extra_suggestion_id"
            const val EXTRA_NOTIFICATION_ID = "extra_notification_id"

            @Volatile
            private var instance: ListenTogetherClient? = null

            fun getInstance(): ListenTogetherClient? = instance

            fun setInstance(client: ListenTogetherClient) {
                instance = client
            }
        }

        // Initialize scope early before init block since it's used in observeNetworkChanges()
        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        // State flows - initialized before init block to avoid NullPointerException when accessing log()
        private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
        val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

        private val _roomState = MutableStateFlow<RoomState?>(null)
        val roomState: StateFlow<RoomState?> = _roomState.asStateFlow()

        private val _role = MutableStateFlow(RoomRole.NONE)
        val role: StateFlow<RoomRole> = _role.asStateFlow()

        private val _userId = MutableStateFlow<String?>(null)
        val userId: StateFlow<String?> = _userId.asStateFlow()

        private val _pendingJoinRequests = MutableStateFlow<List<JoinRequestPayload>>(emptyList())
        val pendingJoinRequests: StateFlow<List<JoinRequestPayload>> = _pendingJoinRequests.asStateFlow()

        private val _bufferingUsers = MutableStateFlow<List<String>>(emptyList())
        val bufferingUsers: StateFlow<List<String>> = _bufferingUsers.asStateFlow()

        // Suggestions: pending items visible to host
        private val _pendingSuggestions = MutableStateFlow<List<SuggestionReceivedPayload>>(emptyList())
        val pendingSuggestions: StateFlow<List<SuggestionReceivedPayload>> = _pendingSuggestions.asStateFlow()

        // Blocked usernames (internal list for privacy)
        private val _blockedUsernames = MutableStateFlow<Set<String>>(emptySet())
        val blockedUsernames: StateFlow<Set<String>> = _blockedUsernames.asStateFlow()

        private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
        val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

        // Event flow
        private val _events = MutableSharedFlow<ListenTogetherEvent>()
        val events: SharedFlow<ListenTogetherEvent> = _events.asSharedFlow()
        private val eventQueue = Channel<ListenTogetherEvent>(Channel.UNLIMITED)

        // Used from [loadPersistedSession] launched in init — must be declared before init (Kotlin
        // initialization order + IO thread can run the coroutine before later properties run).
        private val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        /**
         * Incremented when the user explicitly starts create/join so a late-finishing
         * [loadPersistedSession] cannot restore a saved session over that intent.
         */
        private val sessionApplyGeneration = AtomicInteger(0)

        init {
            setInstance(this)
            ensureNotificationChannel()
            observeAppLifecycle()
            scope.launch {
                for (event in eventQueue) {
                    _events.emit(event)
                }
            }
            // Load persisted session info asynchronously after construction to avoid calling log() before flows are initialized
            scope.launch {
                loadPersistedSession()
                observeNetworkChanges()
            }
            observeAutoApprovalPreference()
        }

        private fun emitEvent(event: ListenTogetherEvent) {
            if (eventQueue.trySend(event).isFailure) {
                log(LogLevel.ERROR, "Failed to queue Listen Together event", event::class.simpleName)
            }
        }

        private fun observeAppLifecycle() {
            ProcessLifecycleOwner.get().lifecycle.addObserver(
                object : DefaultLifecycleObserver {
                    override fun onStart(owner: LifecycleOwner) {
                        evaluateBackgroundDisconnectPolicy("app_foreground")
                    }

                    override fun onStop(owner: LifecycleOwner) {
                        evaluateBackgroundDisconnectPolicy("app_background")
                    }
                },
            )
        }

        private fun shouldDisconnectForBackgroundIdle(): Boolean {
            val connectedOrConnecting =
                _connectionState.value == ConnectionState.CONNECTED ||
                    _connectionState.value == ConnectionState.CONNECTING ||
                    _connectionState.value == ConnectionState.RECONNECTING

            return !ProcessLifecycleOwner
                .get()
                .lifecycle.currentState
                .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
                _roomState.value == null &&
                pendingAction == null &&
                connectedOrConnecting
        }

        private fun evaluateBackgroundDisconnectPolicy(source: String) {
            if (!shouldDisconnectForBackgroundIdle()) {
                if (backgroundDisconnectJob?.isActive == true) {
                    log(LogLevel.DEBUG, "Cancelled background idle disconnect", source)
                }
                backgroundDisconnectJob?.cancel()
                backgroundDisconnectJob = null
                return
            }

            if (backgroundDisconnectJob?.isActive == true) return

            log(
                LogLevel.INFO,
                "Scheduling background idle disconnect",
                "Disconnecting in ${BACKGROUND_DISCONNECT_DELAY_MS / 60000} minutes ($source)",
            )

            backgroundDisconnectJob =
                scope.launch {
                    delay(BACKGROUND_DISCONNECT_DELAY_MS)
                    if (shouldDisconnectForBackgroundIdle()) {
                        log(LogLevel.INFO, "Background idle timeout reached", "Disconnecting to save battery")
                        backgroundDisconnectJob = null
                        disconnect()
                    }
                }
        }

        /**
         * Observe network changes to trigger reconnections
         */
        private fun observeNetworkChanges() {
            scope.launch {
                try {
                    val observer = connectivityObserver ?: return@launch
                    observer.networkStatus.collect { available: Boolean ->
                        val previous = isNetworkAvailable
                        isNetworkAvailable = available

                        if (available && !previous) {
                            log(LogLevel.INFO, "Network restored, checking if reconnection needed")
                            // Reset attempts when network is restored to allow a fresh set of retries
                            if (_connectionState.value == ConnectionState.ERROR ||
                                _connectionState.value == ConnectionState.DISCONNECTED
                            ) {
                                if (sessionToken != null || _roomState.value != null || pendingAction != null) {
                                    log(LogLevel.INFO, "Network restored, triggering reconnection")
                                    reconnectAttempts = 0 // Reset attempts for a fresh start
                                    connect()
                                }
                            }
                        } else if (!available && previous) {
                            log(LogLevel.WARNING, "Network lost")
                        }
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error observing network changes")
                }
            }
        }

        /**
         * Load persisted session information from storage
         */
        private fun loadPersistedSession() {
            val generationAtLoadStart = sessionApplyGeneration.get()
            // A session saved against the old server cannot be resumed
            // on the Pagaska server: its room and token do not exist
            // there. Drop it instead of failing a reconnect on launch.
            val storedServerUrl = context.dataStore.get(ListenTogetherServerUrlKey, DEFAULT_SERVER_URL)
            if (ListenTogetherServers.isLegacyServerUrl(storedServerUrl)) {
                log(LogLevel.INFO, "Dropping session from the old Listen Together server")
                clearPersistedSession()
                loadBlockedUsernames()
                migrateServerUrl()
                return
            }
            try {
                val token = context.dataStore.get(ListenTogetherSessionTokenKey, "")
                val roomCode = context.dataStore.get(ListenTogetherRoomCodeKey, "")
                val userId = context.dataStore.get(ListenTogetherUserIdKey, "")
                val isHost = context.dataStore.get(ListenTogetherIsHostKey, false)
                val timestamp = context.dataStore.get(ListenTogetherSessionTimestampKey, 0L)

                // Check if session is still valid (within grace period)
                if (token.isNotEmpty() && roomCode.isNotEmpty() &&
                    (System.currentTimeMillis() - timestamp < SESSION_GRACE_PERIOD_MS)
                ) {
                    if (generationAtLoadStart != sessionApplyGeneration.get()) {
                        log(
                            LogLevel.INFO,
                            "Skipping persisted session restore",
                            "User started a new room flow before restore completed",
                        )
                        return
                    }
                    sessionToken = token
                    storedRoomCode = roomCode
                    _userId.value = userId.ifEmpty { null }
                    wasHost = isHost
                    sessionStartTime = timestamp
                    log(LogLevel.INFO, "Loaded persisted session", "Room: $roomCode, Host: $isHost")
                } else if (token.isNotEmpty()) {
                    if (generationAtLoadStart != sessionApplyGeneration.get()) {
                        return
                    }
                    log(LogLevel.WARNING, "Session expired", "Age: ${System.currentTimeMillis() - timestamp}ms")
                    clearPersistedSession()
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to load persisted session", e.message)
            }

            // Also load blocked usernames
            loadBlockedUsernames()

            // Migrate old server URL to new one
            migrateServerUrl()
        }

        /**
         * Load blocked usernames from storage
         */
        private fun loadBlockedUsernames() {
            try {
                val blockedJson = context.dataStore.get(com.metrolist.music.constants.ListenTogetherBlockedUsersKey, "")
                val blockedList =
                    if (blockedJson.isNotEmpty()) {
                        json.decodeFromString<List<String>>(blockedJson)
                    } else {
                        emptyList()
                    }
                _blockedUsernames.value = blockedList.toSet()
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to load blocked usernames", e.message)
                _blockedUsernames.value = emptySet()
            }
        }

        /**
         * Save blocked usernames to storage
         */
        private suspend fun saveBlockedUsernames() {
            try {
                val blockedJson = json.encodeToString(_blockedUsernames.value.toList())
                context.safeDataStoreEdit { preferences ->
                    preferences[com.metrolist.music.constants.ListenTogetherBlockedUsersKey] = blockedJson
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to save blocked usernames", e.message)
            }
        }

        /**
         * Migrate old server URL to new one if needed
         */
        private fun migrateServerUrl() {
            try {
                val configuredUrl = context.dataStore.get(ListenTogetherServerUrlKey, DEFAULT_SERVER_URL)
                val normalizedUrl = ListenTogetherServers.normalizeServerUrl(configuredUrl)

                if (normalizedUrl != configuredUrl) {
                    log(LogLevel.INFO, "Migrating server URL", "Old: $configuredUrl -> New: $normalizedUrl")
                    scope.launch {
                        context.safeDataStoreEdit { preferences ->
                            preferences[ListenTogetherServerUrlKey] = normalizedUrl
                        }
                    }
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to migrate server URL", e.message)
            }
        }

        /**
         * Save current session information to persistent storage
         */
        private fun savePersistedSession() {
            try {
                scope.launch {
                    context.safeDataStoreEdit { preferences ->
                        if (sessionToken != null) {
                            preferences[ListenTogetherSessionTokenKey] = sessionToken!!
                            preferences[ListenTogetherRoomCodeKey] = storedRoomCode ?: ""
                            preferences[ListenTogetherUserIdKey] = _userId.value ?: ""
                            preferences[ListenTogetherIsHostKey] = wasHost
                            preferences[ListenTogetherSessionTimestampKey] = System.currentTimeMillis()
                        }
                    }
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to save persisted session", e.message)
            }
        }

        /**
         * Clear persisted session information
         */
        private fun clearPersistedSession() {
            try {
                scope.launch {
                    context.safeDataStoreEdit { preferences ->
                        preferences.remove(ListenTogetherSessionTokenKey)
                        preferences.remove(ListenTogetherRoomCodeKey)
                        preferences.remove(ListenTogetherUserIdKey)
                        preferences.remove(ListenTogetherIsHostKey)
                        preferences.remove(ListenTogetherSessionTimestampKey)
                    }
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Failed to clear persisted session", e.message)
            }
        }

        // Message codec - JSON protocol v2 envelopes (see MessageCodec)
        private val codec = MessageCodec()
        private val serverClock = ServerClock(SystemClock::elapsedRealtime)
        private val pingSequence = AtomicLong(0L)
        private val lastPlaybackRevision = AtomicLong(0L)

        private var webSocket: WebSocket? = null

        /**
         * Bumped every time a socket is opened or deliberately closed,
         * so callbacks from a stale socket (kicked, rejected, left,
         * superseded by a new room) can never touch current state or
         * trigger a reconnect.
         */
        private val socketGeneration = AtomicInteger(0)
        private val healthCheckGeneration = AtomicInteger(0)

        @Volatile
        private var socketOpen = false

        /** Guest has asked to join and is waiting for the host. */
        @Volatile
        private var awaitingJoinApproval = false

        /**
         * Track the host already answered buffer_wait for. The server
         * includes the host in the waiting list but the manager only
         * signals buffer-ready for guests, so the client answers for
         * the host itself — once per track, because answering again
         * would make the server rebroadcast buffer_wait in a loop.
         */
        private var hostBufferReadyTrackId: String? = null
        private var pingJob: Job? = null
        private var reconnectAttempts = 0
        private var backgroundDisconnectJob: Job? = null

        // Session info for reconnection
        private var sessionToken: String? = null
        private var storedUsername: String? = null
        private var storedRoomCode: String? = null
        private var wasHost: Boolean = false
        private var sessionStartTime: Long = 0

        // Pending actions to execute when connected
        private var pendingAction: PendingAction? = null

        // Wake lock to keep connection alive when in a room
        private var wakeLock: PowerManager.WakeLock? = null

        // Track notification IDs for join requests to dismiss them from both UI and notification actions
        private val joinRequestNotifications = mutableMapOf<String, Int>()

        // Track notification IDs for suggestions to dismiss them similarly
        private val suggestionNotifications = mutableMapOf<String, Int>()

        // Network connectivity monitoring - use lazy to avoid initialization order issues
        private val connectivityObserver: NetworkConnectivityObserver? by lazy {
            try {
                NetworkConnectivityObserver(context)
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to create NetworkConnectivityObserver")
                null
            }
        }
        private var isNetworkAvailable =
            try {
                connectivityObserver?.isCurrentlyConnected() ?: true
            } catch (e: Exception) {
                true
            }

        private val client =
            OkHttpClient
                .Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .pingInterval(60, TimeUnit.SECONDS) // Match server ping interval
                .build()

        private fun getServerUrl(): String {
            val configuredUrl = context.dataStore.get(ListenTogetherServerUrlKey, DEFAULT_SERVER_URL)
            return ListenTogetherServers.normalizeServerUrl(configuredUrl)
        }

        /** Collapses whitespace and caps at the server's 24-char username limit. */
        private fun sanitizeUsername(raw: String): String =
            raw.replace(Regex("\\s+"), " ").trim().take(LocalProfile.MAX_PARTICIPANT_NAME_LENGTH).trim()

        /**
         * Percent-encodes a guest name for the X-Username header.
         * HTTP headers cannot carry raw non-ASCII safely, so the name
         * goes as UTF-8 bytes with every byte outside printable ASCII
         * (0x20-0x7E) written as %XX (uppercase hex). A literal "%"
         * is always %25 so it can never be mistaken for an escape.
         * Printable ASCII, including spaces and "#", stays as-is, so
         * plain names and the RYVN#xxxx default reach the server
         * byte-identical to before this encoding existed. The server
         * decodes with decodeGuestUsernameHeader (room.js); the host
         * path needs none of this because its name rides in JSON.
         */
        private fun encodeGuestUsernameHeader(username: String): String {
            val hex = "0123456789ABCDEF"
            val out = StringBuilder(username.length)
            for (byte in username.toByteArray(Charsets.UTF_8)) {
                val value = byte.toInt() and 0xFF
                if (value in 0x20..0x7E && value != '%'.code) {
                    out.append(value.toChar())
                } else {
                    out.append('%')
                    out.append(hex[value shr 4])
                    out.append(hex[value and 0x0F])
                }
            }
            return out.toString()
        }

        /**
         * The name shown in the room. The local profile name wins when
         * one is set; otherwise a name typed for this room is used, and
         * when that is blank too the stable RYVN#xxxx default from the
         * profile. Always within the server's username limit.
         */
        private fun resolveParticipantName(requested: String): String {
            LocalProfile.nameOrNull(context)?.let { return sanitizeUsername(it) }
            sanitizeUsername(requested).takeIf { it.isNotEmpty() }?.let { return it }
            return LocalProfile.participantName(context)
        }

        /**
         * Calculate exponential backoff delay with jitter
         */
        private fun calculateBackoffDelay(attempt: Int): Long {
            val exponentialDelay = INITIAL_RECONNECT_DELAY_MS * (2 shl (minOf(attempt - 1, 4)))
            val cappedDelay = minOf(exponentialDelay, MAX_RECONNECT_DELAY_MS)
            // Add 0-20% jitter to prevent thundering herd
            val jitter = (cappedDelay * 0.2 * Math.random()).toLong()
            return cappedDelay + jitter
        }

        private fun log(
            level: LogLevel,
            message: String,
            details: String? = null,
        ) {
            val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss.SSS"))
            val entry = LogEntry(timestamp, level, message, details)

            _logs.value = (_logs.value + entry).takeLast(MAX_LOG_ENTRIES)

            when (level) {
                LogLevel.ERROR -> Timber.tag(TAG).e("$message ${details ?: ""}")
                LogLevel.WARNING -> Timber.tag(TAG).w("$message ${details ?: ""}")
                LogLevel.DEBUG -> Timber.tag(TAG).d("$message ${details ?: ""}")
                LogLevel.INFO -> Timber.tag(TAG).i("$message ${details ?: ""}")
            }
        }

        fun clearLogs() {
            _logs.value = emptyList()
        }

        /**
         * Connect to the Listen Together server.
         *
         * The JSON v2 server has no idle socket: a WebSocket only
         * exists inside a room. So connecting means, in order of what
         * is pending: finish creating a room, (re)join as a guest,
         * resume a saved session with its token, or — when there is
         * no room at all — just check the server is reachable so the
         * status card can say so honestly.
         */
        fun connect() {
            // No server contact at all (not even the health check
            // or a session resume) before Privacy & Policy consent
            // for the current policy version.
            if (!socketOpen && !LocalProfile.hasPrivacyConsent(context)) {
                log(LogLevel.WARNING, "Connect blocked: no privacy consent")
                _connectionState.value = ConnectionState.ERROR
                emitEvent(
                    ListenTogetherEvent.ConnectionError(
                        context.getString(R.string.privacy_consent_required),
                    ),
                )
                return
            }
            if (socketOpen || _connectionState.value == ConnectionState.CONNECTING) {
                log(LogLevel.WARNING, "Already connected or connecting")
                return
            }
            serverClock.reset()
            evaluateBackgroundDisconnectPolicy("connect")

            val action = pendingAction
            val token = sessionToken
            val roomCode = storedRoomCode
            when {
                action is PendingAction.CreateRoom && token == null -> startCreateRoom(action.username)
                action is PendingAction.JoinRoom -> openGuestSocket(action.roomCode, action.username)
                token != null && roomCode != null -> openSessionSocket(roomCode, token)
                action is PendingAction.CreateRoom -> startCreateRoom(action.username)
                else -> checkServerReachable()
            }
        }

        /** No room pending: GET /health so CONNECTED means "server reachable". */
        private fun checkServerReachable() {
            val generation = healthCheckGeneration.incrementAndGet()
            _connectionState.value = ConnectionState.CONNECTING
            val baseUrl = getServerUrl()
            log(LogLevel.INFO, "Checking Listen Together server", baseUrl)
            scope.launch {
                val reachable =
                    runCatching {
                        val request =
                            Request
                                .Builder()
                                .url("$baseUrl/health")
                                .header("User-Agent", context.packageName)
                                .build()
                        client.newCall(request).execute().use { it.isSuccessful }
                    }.getOrElse { e ->
                        log(LogLevel.WARNING, "Server check failed", e.message)
                        false
                    }
                if (generation != healthCheckGeneration.get()) return@launch
                if (reachable) {
                    _connectionState.value = ConnectionState.CONNECTED
                    log(LogLevel.INFO, "Listen Together server reachable", baseUrl)
                } else {
                    _connectionState.value = ConnectionState.ERROR
                    emitEvent(
                        ListenTogetherEvent.ConnectionError(
                            context.getString(R.string.listen_together_server_unreachable),
                        ),
                    )
                }
                evaluateBackgroundDisconnectPolicy("health_check")
            }
        }

        /**
         * Host step one: sync the server profile best-effort (see
         * ServerProfile; a failure never blocks the room, it just
         * shows the logo — an unchecked photo never enters a room),
         * then POST /rooms {username, avatar?, user_id} with the
         * X-Owner-Secret header creates the room and returns its
         * code plus the host session token. The user id + secret
         * let the server attach the stored profile; the avatar
         * field is omitted when that profile already covers this
         * phone. Step two is opening the room
         * socket with that token; the server's `reconnected`
         * message then confirms membership and is reported to the
         * UI as RoomCreated (see handleMessage).
         */
        private fun startCreateRoom(username: String) {
            _connectionState.value = ConnectionState.CONNECTING
            evaluateBackgroundDisconnectPolicy("create_room")
            val baseUrl = getServerUrl()
            log(LogLevel.INFO, "Creating room", baseUrl)
            scope.launch {
                // Consent is checked again here (createRoom gates
                // too): without it Listen Together stays off and
                // nothing — no id, name, or photo — is sent.
                if (!LocalProfile.hasPrivacyConsent(context)) {
                    pendingAction = null
                    _connectionState.value = ConnectionState.ERROR
                    emitEvent(
                        ListenTogetherEvent.ConnectionError(
                            context.getString(R.string.privacy_consent_required),
                        ),
                    )
                    return@launch
                }
                val syncOutcome = ServerProfile.sync(context, baseUrl, username)
                log(LogLevel.DEBUG, "Server profile sync before create", syncOutcome.status.name)
                // The user may have cancelled while syncing; do not
                // create an orphan room behind their back.
                if (pendingAction !is PendingAction.CreateRoom) return@launch
                val anonymousUserId = LocalProfile.userId(context)
                val ownerSecret = LocalProfile.ownerSecret(context)
                val result =
                    runCatching {
                        fun postRoom(avatar: String?) =
                            run {
                                val body =
                                    buildJsonObject {
                                        put("username", username)
                                        avatar?.let { put("avatar", it) }
                                        if (anonymousUserId.isNotEmpty()) {
                                            put("user_id", anonymousUserId)
                                        }
                                    }.toString()
                                        .toRequestBody("application/json".toMediaType())
                                val request =
                                    Request
                                        .Builder()
                                        .url("$baseUrl/rooms")
                                        .header("User-Agent", context.packageName)
                                        .apply {
                                            if (ownerSecret.isNotEmpty()) {
                                                header("X-Owner-Secret", ownerSecret)
                                            }
                                        }.post(body)
                                        .build()
                                client.newCall(request).execute().use { response ->
                                    val text = response.body?.string().orEmpty()
                                    val parsed =
                                        runCatching {
                                            json.parseToJsonElement(text).jsonObject
                                        }.getOrNull()
                                    Triple(response.code, parsed, text)
                                }
                            }
                        val first = postRoom(syncOutcome.roomAvatarField)
                        val firstError =
                            first.second?.get("error")?.jsonPrimitive?.contentOrNull
                        if (first.first == 400 && firstError == "invalid_avatar") {
                            // An avatar must never block creating the
                            // room (an older server may not know the
                            // default-logo marker yet): retry once
                            // without the avatar.
                            log(
                                LogLevel.WARNING,
                                "Server rejected room avatar, retrying without it",
                            )
                            postRoom(null)
                        } else {
                            first
                        }
                    }
                // The user may have cancelled or started something else
                // while the request was in flight.
                if (pendingAction !is PendingAction.CreateRoom) return@launch
                result
                    .onSuccess { (code, parsed, _) ->
                        val roomCode = parsed?.get("room_code")?.jsonPrimitive?.contentOrNull
                        val userId = parsed?.get("user_id")?.jsonPrimitive?.contentOrNull
                        val token = parsed?.get("session_token")?.jsonPrimitive?.contentOrNull
                        if (code in 200..299 && roomCode != null && userId != null && token != null) {
                            sessionToken = token
                            storedRoomCode = roomCode
                            _userId.value = userId
                            wasHost = true
                            sessionStartTime = System.currentTimeMillis()
                            savePersistedSession()
                            log(LogLevel.INFO, "Room created on server, opening socket", "Code: $roomCode")
                            openSessionSocket(roomCode, token)
                        } else {
                            val errorCode = parsed?.get("error")?.jsonPrimitive?.contentOrNull
                            log(LogLevel.ERROR, "Create room failed", "HTTP $code ${errorCode ?: ""}")
                            pendingAction = null
                            _connectionState.value = ConnectionState.ERROR
                            emitEvent(
                                ListenTogetherEvent.ConnectionError(
                                    context.getString(R.string.listen_together_create_room_failed),
                                ),
                            )
                        }
                    }.onFailure { e ->
                        log(LogLevel.ERROR, "Create room request failed", e.message)
                        handleConnectionFailure(e)
                    }
            }
        }

        /** Opens the room socket with a saved/host session token. */
        private fun openSessionSocket(
            roomCode: String,
            token: String,
        ) {
            openRoomSocket(roomCode) { builder ->
                builder.header("Authorization", "Bearer $token")
            }
        }

        /**
         * Opens the room socket as a new guest asking to join.
         * The server profile syncs best-effort first (any failure
         * just shows the logo; an unchecked photo never enters a
         * room), then the socket carries `X-Username` plus
         * `X-User-Id` and `X-Owner-Secret` so the server can
         * attach the stored profile to the join request.
         */
        private fun openGuestSocket(
            roomCode: String,
            username: String,
        ) {
            awaitingJoinApproval = true
            _connectionState.value = ConnectionState.CONNECTING
            evaluateBackgroundDisconnectPolicy("join_room")
            scope.launch {
                if (!LocalProfile.hasPrivacyConsent(context)) {
                    awaitingJoinApproval = false
                    pendingAction = null
                    _connectionState.value = ConnectionState.ERROR
                    emitEvent(
                        ListenTogetherEvent.JoinRejected(
                            context.getString(R.string.privacy_consent_required),
                        ),
                    )
                    return@launch
                }
                val syncOutcome = ServerProfile.sync(context, getServerUrl(), username)
                log(LogLevel.DEBUG, "Server profile sync before join", syncOutcome.status.name)
                // Cancelled (or superseded) while syncing: do not
                // open a socket the user no longer asked for.
                val pending = pendingAction as? PendingAction.JoinRoom
                if (pending == null || pending.roomCode != roomCode) return@launch
                val anonymousUserId = LocalProfile.userId(context)
                val ownerSecret = LocalProfile.ownerSecret(context)
                openRoomSocket(roomCode, avatarOnOpen = syncOutcome.roomAvatarField) { builder ->
                    builder.header("X-Username", encodeGuestUsernameHeader(username))
                    if (anonymousUserId.isNotEmpty()) {
                        builder.header("X-User-Id", anonymousUserId)
                    }
                    if (ownerSecret.isNotEmpty()) {
                        builder.header("X-Owner-Secret", ownerSecret)
                    }
                }
            }
        }

        private fun openRoomSocket(
            roomCode: String,
            avatarOnOpen: String? = null,
            addAuthHeader: (Request.Builder) -> Unit,
        ) {
            val generation = socketGeneration.incrementAndGet()
            healthCheckGeneration.incrementAndGet()
            _connectionState.value = ConnectionState.CONNECTING
            serverClock.reset()
            evaluateBackgroundDisconnectPolicy("socket_connecting")
            val url = ListenTogetherServers.roomWebSocketUrl(getServerUrl(), roomCode)
            log(LogLevel.INFO, "Opening room socket", url)

            val builder =
                Request
                    .Builder()
                    .url(url)
                    .header("User-Agent", context.packageName)
            addAuthHeader(builder)

            webSocket =
                client.newWebSocket(
                    builder.build(),
                    object : WebSocketListener() {
                        override fun onOpen(
                            webSocket: WebSocket,
                            response: Response,
                        ) {
                            if (generation != socketGeneration.get()) {
                                webSocket.close(1000, null)
                                return
                            }
                            log(LogLevel.INFO, "Room socket open", "Room: $roomCode")
                            socketOpen = true
                            _connectionState.value = ConnectionState.CONNECTED
                            avatarOnOpen?.let { sendOwnAvatar(webSocket, it) }
                            startPingJob()
                            evaluateBackgroundDisconnectPolicy("socket_open")
                            // Apart from the guest avatar above there
                            // is nothing to send: the server pushes
                            // reconnected / join_pending / join_approved
                            // based on the auth header alone.
                        }

                        override fun onMessage(
                            webSocket: WebSocket,
                            text: String,
                        ) {
                            if (generation != socketGeneration.get()) return
                            handleMessage(text)
                        }

                        override fun onMessage(
                            webSocket: WebSocket,
                            bytes: okio.ByteString,
                        ) {
                            // JSON v2 is text-only; a binary frame can
                            // only come from a wrong-protocol server.
                            log(LogLevel.WARNING, "Ignoring binary frame", "${bytes.size} bytes")
                        }

                        override fun onClosing(
                            webSocket: WebSocket,
                            code: Int,
                            reason: String,
                        ) {
                            log(LogLevel.INFO, "Server closing connection", "Code: $code, Reason: $reason")
                            webSocket.close(1000, null)
                        }

                        override fun onClosed(
                            webSocket: WebSocket,
                            code: Int,
                            reason: String,
                        ) {
                            if (generation != socketGeneration.get()) return
                            log(LogLevel.INFO, "Connection closed", "Code: $code, Reason: $reason")
                            handleSocketClosed(code, reason)
                        }

                        override fun onFailure(
                            webSocket: WebSocket,
                            t: Throwable,
                            response: Response?,
                        ) {
                            if (generation != socketGeneration.get()) return
                            log(LogLevel.ERROR, "Connection failure", t.message)
                            handleSocketFailure(t, response)
                        }
                    },
                )
        }

        /**
         * Sends this phone's legacy avatar field to the room as
         * `set_avatar` (guest path; the host sends it in the
         * POST /rooms body instead): only the default-logo marker
         * while there is no checked server photo — never the logo
         * as an image, and never a photo data URL. When the server
         * profile covers this guest, nothing is sent here at all.
         * The socket is passed in directly so this cannot race the
         * `webSocket` field assignment.
         */
        private fun sendOwnAvatar(
            socket: WebSocket,
            avatar: String,
        ) {
            scope.launch {
                val sent =
                    runCatching {
                        socket.send(codec.encode(MessageTypes.SET_AVATAR, SetAvatarPayload(avatar)))
                    }.getOrDefault(false)
                log(
                    if (sent) LogLevel.DEBUG else LogLevel.WARNING,
                    if (sent) "Room avatar sent" else "Room avatar not sent",
                )
            }
        }

        /**
         * Closes the current socket on purpose. The generation bump
         * makes every late callback from it a no-op, so a deliberate
         * close can never trigger the reconnect machinery.
         */
        private fun closeSocket() {
            socketGeneration.incrementAndGet()
            healthCheckGeneration.incrementAndGet()
            pingJob?.cancel()
            pingJob = null
            socketOpen = false
            webSocket?.close(1000, "Client closing")
            webSocket = null
        }

        /**
         * Disconnect from the server. Inside a room this also leaves
         * the room, so the other participants are not left staring at
         * a disconnected ghost for the server's grace period.
         */
        fun disconnect() {
            log(LogLevel.INFO, "Disconnecting from server")
            backgroundDisconnectJob?.cancel()
            backgroundDisconnectJob = null
            releaseWakeLock()
            if (_roomState.value != null) {
                sendMessageNoPayload(MessageTypes.LEAVE_ROOM)
            }
            closeSocket()
            serverClock.reset()
            lastPlaybackRevision.set(0L)
            _connectionState.value = ConnectionState.DISCONNECTED

            sessionToken = null
            storedRoomCode = null
            storedUsername = null
            pendingAction = null
            awaitingJoinApproval = false
            hostBufferReadyTrackId = null
            _roomState.value = null
            _role.value = RoomRole.NONE
            _userId.value = null
            _pendingJoinRequests.value = emptyList()
            _pendingSuggestions.value = emptyList()
            _bufferingUsers.value = emptyList()

            clearPersistedSession()
            reconnectAttempts = 0

            emitEvent(ListenTogetherEvent.Disconnected)
        }

        private fun startPingJob() {
            pingJob?.cancel()
            pingJob =
                scope.launch {
                    repeat(3) {
                        sendTimeSyncPing()
                        delay(INITIAL_PING_INTERVAL_MS)
                    }
                    while (true) {
                        // Refresh the WakeLock on every ping cycle so it never expires while the
                        // connection is active. Without this, the 10-minute timeout can lapse during
                        // long sessions with the screen off, allowing the CPU to throttle and
                        // causing the WebSocket to degrade, resulting in choppy audio.
                        acquireWakeLock()
                        sendTimeSyncPing()
                        delay(PING_INTERVAL_MS)
                    }
                }
        }

        private fun sendTimeSyncPing() {
            sendMessage(
                MessageTypes.PING,
                PingPayload(
                    clientTime = SystemClock.elapsedRealtime(),
                    sequence = pingSequence.incrementAndGet(),
                ),
            )
        }

        internal fun serverTimeNow(): Long? = serverClock.now()

        internal fun positionAtServerTime(
            position: Long,
            effectiveAtServerTime: Long?,
            isPlaying: Boolean,
        ): Long = serverClock.positionAt(position, effectiveAtServerTime, isPlaying)

        private fun acceptPlaybackRevision(revision: Long): Boolean {
            if (revision <= 0L) return true
            while (true) {
                val current = lastPlaybackRevision.get()
                if (revision < current) return false
                if (revision == current || lastPlaybackRevision.compareAndSet(current, revision)) return true
            }
        }

        @Suppress("DEPRECATION")
        private fun acquireWakeLock() {
            if (wakeLock == null) {
                val powerManager = context.getSystemService<PowerManager>()
                wakeLock =
                    powerManager?.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "Metrolist:ListenTogether",
                    )
            }
            // Always release before acquiring so that the timeout is reset on each call.
            // This is safe because the ping job calls acquireWakeLock() every PING_INTERVAL_MS
            // (25 s), ensuring the lock is refreshed well before the 10-minute window elapses.
            // Without the release-and-reacquire pattern the first acquire() sets the countdown
            // and subsequent calls while isHeld is true are no-ops, so the lock would still
            // expire after 10 minutes of continuous screen-off sessions.
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
            wakeLock?.acquire(10 * 60 * 1000L)
            log(LogLevel.DEBUG, "Wake lock acquired")
        }

        private fun releaseWakeLock() {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                log(LogLevel.DEBUG, "Wake lock released")
            }
        }

        private fun ensureNotificationChannel() {
            try {
                val nm = context.getSystemService(NotificationManager::class.java)
                val existing = nm?.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
                if (existing == null) {
                    val channel =
                        NotificationChannel(
                            NOTIFICATION_CHANNEL_ID,
                            context.getString(R.string.listen_together_notification_channel_name),
                            NotificationManager.IMPORTANCE_HIGH,
                        )
                    channel.description = context.getString(R.string.listen_together_notification_channel_desc)
                    PagaskaNotificationSound.applyTo(channel, context)
                    nm?.createNotificationChannel(channel)
                    // The shipped v1 channel cannot change its sound; remove it
                    // so settings show one Listen Together channel, with the
                    // signature sound.
                    nm?.deleteNotificationChannel("listen_together_channel")
                }
            } catch (e: Exception) {
                log(LogLevel.WARNING, "Failed to create notification channel", e.message)
            }
        }

        @RequiresPermission(Manifest.permission.POST_NOTIFICATIONS)
        private fun showJoinRequestNotification(payload: JoinRequestPayload) {
            val notifId = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()

            // Store notification ID for this user so we can dismiss it from UI actions
            joinRequestNotifications[payload.userId] = notifId

            val approveIntent =
                Intent(context, ListenTogetherActionReceiver::class.java).apply {
                    action = ACTION_APPROVE_JOIN
                    putExtra(EXTRA_USER_ID, payload.userId)
                    putExtra(EXTRA_NOTIFICATION_ID, notifId)
                }
            val rejectIntent =
                Intent(context, ListenTogetherActionReceiver::class.java).apply {
                    action = ACTION_REJECT_JOIN
                    putExtra(EXTRA_USER_ID, payload.userId)
                    putExtra(EXTRA_NOTIFICATION_ID, notifId)
                }

            val approvePI =
                PendingIntent.getBroadcast(
                    context,
                    payload.userId.hashCode(),
                    approveIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val rejectPI =
                PendingIntent.getBroadcast(
                    context,
                    payload.userId.hashCode().inv(),
                    rejectIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            val content = context.getString(R.string.listen_together_join_request_notification, payload.username)

            val builder =
                NotificationCompat
                    .Builder(context, NOTIFICATION_CHANNEL_ID)
                    .setSmallIcon(R.drawable.share)
                    .setContentTitle(context.getString(R.string.listen_together))
                    .setContentText(content)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .addAction(0, context.getString(R.string.approve), approvePI)
                    .addAction(0, context.getString(R.string.reject), rejectPI)

            if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                NotificationManagerCompat.from(context).notify(notifId, builder.build())
            }
        }

        @RequiresPermission(Manifest.permission.POST_NOTIFICATIONS)
        private fun showSuggestionNotification(payload: SuggestionReceivedPayload) {
            val notifId = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()

            // Store notification ID for this suggestion so we can dismiss it from UI actions
            suggestionNotifications[payload.suggestionId] = notifId

            val approveIntent =
                Intent(context, ListenTogetherActionReceiver::class.java).apply {
                    action = ACTION_APPROVE_SUGGESTION
                    putExtra(EXTRA_SUGGESTION_ID, payload.suggestionId)
                    putExtra(EXTRA_NOTIFICATION_ID, notifId)
                }
            val rejectIntent =
                Intent(context, ListenTogetherActionReceiver::class.java).apply {
                    action = ACTION_REJECT_SUGGESTION
                    putExtra(EXTRA_SUGGESTION_ID, payload.suggestionId)
                    putExtra(EXTRA_NOTIFICATION_ID, notifId)
                }

            val approvePI =
                PendingIntent.getBroadcast(
                    context,
                    payload.suggestionId.hashCode(),
                    approveIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val rejectPI =
                PendingIntent.getBroadcast(
                    context,
                    payload.suggestionId.hashCode().inv(),
                    rejectIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            val content = context.getString(R.string.listen_together_suggestion_received, payload.fromUsername, payload.trackInfo.title)

            val builder =
                NotificationCompat
                    .Builder(context, NOTIFICATION_CHANNEL_ID)
                    .setSmallIcon(R.drawable.share)
                    .setContentTitle(context.getString(R.string.listen_together))
                    .setContentText(content)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .addAction(0, context.getString(R.string.approve), approvePI)
                    .addAction(0, context.getString(R.string.reject), rejectPI)

            if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                NotificationManagerCompat.from(context).notify(notifId, builder.build())
            }
        }

        /**
         * The socket closed without us asking. Close code 4003 is the
         * server ending this membership (kicked, join rejected, join
         * request timed out) — those arrive as a message first and are
         * handled there, so reaching here with 4003 means that message
         * was missed and reconnecting would only ask again. Anything
         * else is treated as a dropped connection worth resuming.
         */
        private fun handleSocketClosed(
            code: Int,
            reason: String,
        ) {
            pingJob?.cancel()
            pingJob = null
            socketOpen = false
            webSocket = null
            serverClock.reset()
            _pendingJoinRequests.value = emptyList()
            _bufferingUsers.value = emptyList()

            if (code == 4003) {
                val wasAwaiting = awaitingJoinApproval
                clearRoomSession()
                _connectionState.value = ConnectionState.DISCONNECTED
                if (wasAwaiting) {
                    emitEvent(
                        ListenTogetherEvent.JoinRejected(
                            context.getString(R.string.listen_together_join_timed_out),
                        ),
                    )
                } else {
                    emitEvent(ListenTogetherEvent.Disconnected)
                }
                evaluateBackgroundDisconnectPolicy("socket_closed_terminal")
                return
            }

            if (sessionToken != null || pendingAction != null || _roomState.value != null) {
                log(LogLevel.INFO, "Connection lost, will attempt to reconnect", "Code: $code $reason")
                handleConnectionFailure(Exception("Connection lost"))
            } else {
                _connectionState.value = ConnectionState.DISCONNECTED
                emitEvent(ListenTogetherEvent.Disconnected)
            }
            evaluateBackgroundDisconnectPolicy("socket_disconnected")
        }

        /**
         * The socket failed to open or died. An HTTP answer from the
         * upgrade request is the server saying no for a reason that
         * retrying cannot fix — 404 room not found, 401 session no
         * longer known, 403 room full, 400 bad username — so those
         * end the attempt with an honest message instead of looping.
         * Everything else (no network, timeout, 5xx) goes through the
         * reconnect backoff while there is a room to resume.
         */
        private fun handleSocketFailure(
            t: Throwable,
            response: Response?,
        ) {
            pingJob?.cancel()
            pingJob = null
            socketOpen = false
            webSocket = null

            val httpCode = response?.code
            if (httpCode != null && httpCode in listOf(400, 401, 403, 404)) {
                val wasJoining = pendingAction is PendingAction.JoinRoom
                val message =
                    context.getString(
                        when (httpCode) {
                            404 -> R.string.listen_together_room_not_found
                            401 -> R.string.listen_together_session_expired
                            403 -> R.string.listen_together_room_full
                            else -> R.string.listen_together_invalid_username
                        },
                    )
                log(LogLevel.ERROR, "Server refused the room socket", "HTTP $httpCode")
                clearRoomSession()
                _connectionState.value = ConnectionState.ERROR
                if (wasJoining) {
                    emitEvent(ListenTogetherEvent.JoinRejected(message))
                } else {
                    emitEvent(ListenTogetherEvent.ConnectionError(message))
                }
                evaluateBackgroundDisconnectPolicy("socket_refused")
                return
            }
            handleConnectionFailure(t)
        }

        /** Drops every trace of the current room without touching the socket. */
        private fun clearRoomSession() {
            sessionToken = null
            storedRoomCode = null
            pendingAction = null
            awaitingJoinApproval = false
            hostBufferReadyTrackId = null
            _roomState.value = null
            _role.value = RoomRole.NONE
            _pendingJoinRequests.value = emptyList()
            _pendingSuggestions.value = emptyList()
            _bufferingUsers.value = emptyList()
            lastPlaybackRevision.set(0L)
            releaseWakeLock()
            clearPersistedSession()
        }

        private fun handleConnectionFailure(t: Throwable) {
            pingJob?.cancel()
            pingJob = null
            socketOpen = false

            val shouldReconnect = sessionToken != null || _roomState.value != null || pendingAction != null

            if (!isNetworkAvailable) {
                log(LogLevel.WARNING, "Connection failure, waiting for network", t.message)
                _connectionState.value = ConnectionState.DISCONNECTED
                evaluateBackgroundDisconnectPolicy("connection_failure_no_network")
                return
            }

            if (reconnectAttempts < MAX_RECONNECT_ATTEMPTS && shouldReconnect) {
                reconnectAttempts++
                _connectionState.value = ConnectionState.RECONNECTING

                val delayMs = calculateBackoffDelay(reconnectAttempts)
                val delaySeconds = delayMs / 1000

                log(
                    LogLevel.INFO,
                    "Attempting reconnect",
                    "Attempt $reconnectAttempts/$MAX_RECONNECT_ATTEMPTS, waiting ${delaySeconds}s, reason: ${t.message}",
                )

                emitEvent(ListenTogetherEvent.Reconnecting(reconnectAttempts, MAX_RECONNECT_ATTEMPTS))
                scope.launch {
                    delay(delayMs)
                    if (_connectionState.value == ConnectionState.RECONNECTING ||
                        _connectionState.value == ConnectionState.DISCONNECTED
                    ) {
                        log(LogLevel.INFO, "Reconnecting after backoff", "Delay was ${delaySeconds}s")
                        connect()
                    }
                }
                evaluateBackgroundDisconnectPolicy("connection_failure_retrying")
            } else {
                _connectionState.value = ConnectionState.ERROR
                if (sessionToken != null || pendingAction != null) {
                    log(
                        LogLevel.ERROR,
                        "Reconnection failed",
                        "Max attempts reached, but session preserved for manual reconnect",
                    )
                    emitEvent(
                        ListenTogetherEvent.ConnectionError(
                            context.getString(R.string.listen_together_reconnect_failed),
                        ),
                    )
                } else {
                    clearRoomSession()
                    emitEvent(ListenTogetherEvent.ConnectionError(t.message ?: "Unknown error"))
                }
                evaluateBackgroundDisconnectPolicy("connection_failure_exhausted")
            }
        }

        private fun handleMessage(text: String) {
            try {
                val (msgType, payloadBytes) = codec.decode(text)
                log(LogLevel.DEBUG, "Received message", msgType)

                when (msgType) {
                    MessageTypes.ROOM_CREATED -> {
                        // Not sent by the JSON v2 server (room creation
                        // is confirmed by `reconnected`); kept so the
                        // event path stays identical if it ever is.
                        val payload = codec.decodePayload(msgType, payloadBytes) as? RoomCreatedPayload ?: return
                        pendingAction = null
                        reconnectAttempts = 0
                        _userId.value = payload.userId
                        _role.value = RoomRole.HOST
                        lastPlaybackRevision.set(0L)
                        sessionToken = payload.sessionToken
                        storedRoomCode = payload.roomCode
                        wasHost = true
                        sessionStartTime = System.currentTimeMillis()

                        _roomState.value =
                            RoomState(
                                roomCode = payload.roomCode,
                                hostId = payload.userId,
                                users = listOf(UserInfo(payload.userId, storedUsername ?: "", true)),
                                isPlaying = false,
                                position = 0,
                                lastUpdate = System.currentTimeMillis(),
                                volume = 1f,
                            )

                        // Save session to persistent storage
                        savePersistedSession()
                        evaluateBackgroundDisconnectPolicy("room_created")

                        acquireWakeLock() // Keep connection alive while in room
                        log(LogLevel.INFO, "Room created", "Code: ${payload.roomCode}")
                        emitEvent(ListenTogetherEvent.RoomCreated(payload.roomCode, payload.userId))
                        // Global toast for room creation so the host sees it regardless of UI
                        scope.launch(Dispatchers.Main) {
                            Toast
                                .makeText(
                                    context,
                                    context.getString(R.string.listen_together_room_created, payload.roomCode),
                                    Toast.LENGTH_LONG,
                                ).show()
                        }
                    }

                    MessageTypes.JOIN_PENDING -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? JoinPendingPayload ?: return
                        _userId.value = payload.userId
                        awaitingJoinApproval = true
                        log(LogLevel.INFO, "Join request sent, waiting for host approval")
                        emitEvent(ListenTogetherEvent.JoinPending(payload.userId))
                    }

                    MessageTypes.JOIN_REQUEST -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? JoinRequestPayload ?: return

                        // Check if user is blocked
                        if (isUserBlocked(payload.username)) {
                            log(LogLevel.INFO, "Join request from blocked user ignored", "User: ${payload.username}")
                            // Silently reject blocked users
                            rejectJoin(payload.userId, "You are blocked")
                            return
                        }

                        // Replace, never duplicate: a guest whose
                        // socket dropped while waiting can ask again
                        // under the same user id, and the newer
                        // request carries the fresher avatar.
                        _pendingJoinRequests.value =
                            _pendingJoinRequests.value.filter { it.userId != payload.userId } + payload
                        log(LogLevel.INFO, "Join request received", "User: ${payload.username}")

                        // Check if auto-approval is enabled
                        val autoApprovalEnabled = context.dataStore.get(ListenTogetherAutoApprovalKey, false)

                        if (_role.value == RoomRole.HOST) {
                            if (autoApprovalEnabled) {
                                // Automatically approve the join request
                                log(LogLevel.INFO, "Auto-approving join request", "User: ${payload.username}")
                                approveJoin(payload.userId)
                            } else {
                                // Notify host with Approve/Reject actions
                                if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                                    PackageManager.PERMISSION_GRANTED
                                ) {
                                    showJoinRequestNotification(payload)
                                }
                            }
                        }
                        emitEvent(ListenTogetherEvent.JoinRequestReceived(payload.userId, payload.username))
                    }

                    MessageTypes.JOIN_APPROVED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? JoinApprovedPayload ?: return
                        pendingAction = null
                        awaitingJoinApproval = false
                        reconnectAttempts = 0
                        _userId.value = payload.userId
                        _role.value = RoomRole.GUEST
                        sessionToken = payload.sessionToken
                        storedRoomCode = payload.roomCode
                        wasHost = false
                        sessionStartTime = System.currentTimeMillis()

                        _roomState.value = payload.state
                        lastPlaybackRevision.set(payload.state.revision)

                        // Save session to persistent storage
                        savePersistedSession()
                        evaluateBackgroundDisconnectPolicy("join_approved")

                        acquireWakeLock() // Keep connection alive while in room
                        log(LogLevel.INFO, "Joined room", "Code: ${payload.roomCode}")
                        emitEvent(ListenTogetherEvent.JoinApproved(payload.roomCode, payload.userId, payload.state))
                    }

                    MessageTypes.JOIN_REJECTED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? JoinRejectedPayload ?: return
                        log(LogLevel.WARNING, "Join rejected", payload.reason)
                        // The server closes the socket right after
                        // this; close our side first so the close is
                        // never mistaken for a dropped connection.
                        clearRoomSession()
                        closeSocket()
                        _connectionState.value = ConnectionState.DISCONNECTED
                        emitEvent(
                            ListenTogetherEvent.JoinRejected(
                                payload.reason.ifBlank {
                                    context.getString(R.string.listen_together_join_rejected)
                                },
                            ),
                        )
                    }

                    MessageTypes.USER_JOINED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? UserJoinedPayload ?: return
                        _roomState.value =
                            _roomState.value?.let { state ->
                                if (state.users.any { it.userId == payload.userId }) {
                                    // Already listed (e.g. from the room
                                    // state): refresh name/avatar instead
                                    // of keeping the stale copy.
                                    state.copy(
                                        users =
                                            state.users.map { user ->
                                                if (user.userId == payload.userId) {
                                                    user.copy(
                                                        username = payload.username,
                                                        isConnected = true,
                                                        avatar = payload.avatar ?: user.avatar,
                                                        publicId =
                                                            payload.publicId
                                                                ?: user.publicId,
                                                        avatarUrl =
                                                            payload.avatarUrl ?: user.avatarUrl,
                                                        avatarKind =
                                                            payload.avatarKind ?: user.avatarKind,
                                                    )
                                                } else {
                                                    user
                                                }
                                            },
                                    )
                                } else {
                                    state.copy(
                                        users =
                                            state.users +
                                                UserInfo(
                                                    payload.userId,
                                                    payload.username,
                                                    false,
                                                    avatar = payload.avatar,
                                                    publicId = payload.publicId,
                                                    avatarUrl = payload.avatarUrl,
                                                    avatarKind = payload.avatarKind,
                                                ),
                                    )
                                }
                            }
                        _pendingJoinRequests.value = _pendingJoinRequests.value.filter { it.userId != payload.userId }

                        // Dismiss notification if it exists
                        joinRequestNotifications.remove(payload.userId)?.let { notifId ->
                            NotificationManagerCompat.from(context).cancel(notifId)
                        }

                        log(LogLevel.INFO, "User joined", payload.username)
                        emitEvent(ListenTogetherEvent.UserJoined(payload.userId, payload.username))
                    }

                    MessageTypes.USER_LEFT -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? UserLeftPayload ?: return
                        _roomState.value =
                            _roomState.value?.copy(
                                users = _roomState.value!!.users.filter { it.userId != payload.userId },
                            )
                        log(LogLevel.INFO, "User left", payload.username)
                        emitEvent(ListenTogetherEvent.UserLeft(payload.userId, payload.username))
                    }

                    MessageTypes.HOST_CHANGED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? HostChangedPayload ?: return
                        _roomState.value =
                            _roomState.value?.copy(
                                hostId = payload.newHostId,
                                users =
                                    _roomState.value!!.users.map {
                                        it.copy(isHost = it.userId == payload.newHostId)
                                    },
                            )
                        if (payload.newHostId == _userId.value) {
                            _role.value = RoomRole.HOST
                            wasHost = true
                            savePersistedSession()
                            sendAutoApprovalIfHost()
                        } else if (_role.value == RoomRole.HOST) {
                            // Lost host role
                            _role.value = RoomRole.GUEST
                            wasHost = false
                            savePersistedSession()
                        }
                        log(LogLevel.INFO, "Host changed", "New host: ${payload.newHostName}")
                        emitEvent(ListenTogetherEvent.HostChanged(payload.newHostId, payload.newHostName))
                    }

                    MessageTypes.KICKED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? KickedPayload ?: return
                        log(LogLevel.WARNING, "Kicked from room", payload.reason)
                        // Server closes with 4003 next; closing our
                        // side first keeps that from looking like a
                        // dropped connection worth reconnecting.
                        clearRoomSession()
                        closeSocket()
                        _connectionState.value = ConnectionState.DISCONNECTED
                        evaluateBackgroundDisconnectPolicy("kicked")
                        emitEvent(
                            ListenTogetherEvent.Kicked(
                                payload.reason.ifBlank {
                                    context.getString(R.string.listen_together_kicked)
                                },
                            ),
                        )
                    }

                    MessageTypes.SYNC_PLAYBACK -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? PlaybackActionPayload ?: return
                        if (!acceptPlaybackRevision(payload.revision)) {
                            log(LogLevel.DEBUG, "Discarding stale playback event", "Revision: ${payload.revision}")
                            return
                        }
                        log(LogLevel.DEBUG, "Playback sync", "Action: ${payload.action}")

                        // Update room state based on action
                        when (payload.action) {
                            PlaybackActions.PLAY -> {
                                _roomState.value =
                                    _roomState.value?.copy(
                                        currentTrack = payload.trackInfo ?: _roomState.value!!.currentTrack,
                                        isPlaying = true,
                                        position = payload.position ?: _roomState.value!!.position,
                                        lastUpdate = payload.serverTime ?: _roomState.value!!.lastUpdate,
                                        revision = maxOf(_roomState.value!!.revision, payload.revision),
                                    )
                            }

                            PlaybackActions.PAUSE -> {
                                _roomState.value =
                                    _roomState.value?.copy(
                                        currentTrack = payload.trackInfo ?: _roomState.value!!.currentTrack,
                                        isPlaying = false,
                                        position = payload.position ?: _roomState.value!!.position,
                                        lastUpdate = payload.serverTime ?: _roomState.value!!.lastUpdate,
                                        revision = maxOf(_roomState.value!!.revision, payload.revision),
                                    )
                            }

                            PlaybackActions.SEEK -> {
                                _roomState.value =
                                    _roomState.value?.copy(
                                        currentTrack = payload.trackInfo ?: _roomState.value!!.currentTrack,
                                        position = payload.position ?: _roomState.value!!.position,
                                        lastUpdate = payload.serverTime ?: _roomState.value!!.lastUpdate,
                                        revision = maxOf(_roomState.value!!.revision, payload.revision),
                                    )
                            }

                            PlaybackActions.CHANGE_TRACK -> {
                                hostBufferReadyTrackId = null
                                _roomState.value =
                                    _roomState.value?.copy(
                                        currentTrack = payload.trackInfo,
                                        // The host client asks the server
                                        // to start paused and follows with
                                        // PLAY when actually playing; trust
                                        // the server's word either way.
                                        isPlaying = payload.isPlaying ?: false,
                                        position = payload.position ?: 0,
                                        lastUpdate = payload.serverTime ?: _roomState.value!!.lastUpdate,
                                        queue = if (payload.revision > 0L) payload.queue.orEmpty() else _roomState.value!!.queue,
                                        revision = maxOf(_roomState.value!!.revision, payload.revision),
                                    )
                            }

                            PlaybackActions.QUEUE_ADD -> {
                                val ti = payload.trackInfo
                                if (ti != null || payload.queue != null) {
                                    val currentQueue = _roomState.value?.queue ?: emptyList()
                                    _roomState.value =
                                        _roomState.value?.copy(
                                            queue =
                                                if (payload.revision > 0L) {
                                                    payload.queue.orEmpty()
                                                } else if (ti == null) {
                                                    currentQueue
                                                } else if (payload.insertNext == true) {
                                                    listOf(ti) + currentQueue
                                                } else {
                                                    currentQueue + ti
                                                },
                                        )
                                }
                            }

                            PlaybackActions.QUEUE_REMOVE -> {
                                val id = payload.trackId
                                if (!id.isNullOrEmpty()) {
                                    val currentQueue = _roomState.value?.queue ?: emptyList()
                                    _roomState.value =
                                        _roomState.value?.copy(
                                            queue = if (payload.revision > 0L) payload.queue.orEmpty() else currentQueue.filter { it.id != id },
                                        )
                                }
                            }

                            PlaybackActions.QUEUE_CLEAR -> {
                                _roomState.value =
                                    _roomState.value?.copy(
                                        queue = if (payload.revision > 0L) payload.queue.orEmpty() else emptyList(),
                                    )
                            }

                            PlaybackActions.SYNC_QUEUE -> {
                                _roomState.value = _roomState.value?.copy(queue = payload.queue.orEmpty())
                            }

                            PlaybackActions.SET_VOLUME -> {
                                val vol = payload.volume
                                if (vol != null) {
                                    _roomState.value = _roomState.value?.copy(volume = vol.coerceIn(0f, 1f))
                                }
                            }
                        }

                        _roomState.value =
                            _roomState.value?.copy(
                                revision = maxOf(_roomState.value!!.revision, payload.revision),
                            )

                        emitEvent(ListenTogetherEvent.PlaybackSync(payload))
                    }

                    MessageTypes.BUFFER_WAIT -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? BufferWaitPayload ?: return
                        _bufferingUsers.value = payload.waitingFor
                        log(LogLevel.DEBUG, "Waiting for buffering", "Users: ${payload.waitingFor.size}")
                        // The server waits for everyone including the
                        // host, but only guests signal buffer-ready
                        // through the manager. Answer for the host
                        // here, once per track (see hostBufferReadyTrackId).
                        if (_role.value == RoomRole.HOST && hostBufferReadyTrackId != payload.trackId) {
                            hostBufferReadyTrackId = payload.trackId
                            sendBufferReady(payload.trackId)
                        }
                        emitEvent(ListenTogetherEvent.BufferWait(payload.trackId, payload.waitingFor))
                    }

                    MessageTypes.BUFFER_COMPLETE -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? BufferCompletePayload ?: return
                        if (hostBufferReadyTrackId == payload.trackId) hostBufferReadyTrackId = null
                        _bufferingUsers.value = emptyList()
                        log(LogLevel.INFO, "All users buffered", "Track: ${payload.trackId}")
                        emitEvent(ListenTogetherEvent.BufferComplete(payload.trackId))
                    }

                    MessageTypes.SYNC_STATE -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? SyncStatePayload ?: return
                        if (!acceptPlaybackRevision(payload.revision)) {
                            log(LogLevel.DEBUG, "Discarding stale sync state", "Revision: ${payload.revision}")
                            return
                        }
                        _roomState.value =
                            _roomState.value?.copy(
                                currentTrack = payload.currentTrack,
                                isPlaying = payload.isPlaying,
                                position = payload.position,
                                lastUpdate = payload.lastUpdate,
                                volume = payload.volume ?: _roomState.value!!.volume,
                                queue = payload.queue ?: _roomState.value!!.queue,
                                revision = maxOf(_roomState.value!!.revision, payload.revision),
                                users = payload.users.ifEmpty { _roomState.value!!.users },
                            )
                        log(LogLevel.INFO, "Sync state received", "Playing: ${payload.isPlaying}, Position: ${payload.position}")
                        emitEvent(ListenTogetherEvent.SyncStateReceived(payload))
                    }

                    MessageTypes.SUGGESTION_RECEIVED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? SuggestionReceivedPayload ?: return
                        // Only host should receive suggestions
                        if (_role.value == RoomRole.HOST) {
                            // Check if user is blocked
                            if (isUserBlocked(payload.fromUsername)) {
                                log(LogLevel.INFO, "Suggestion from blocked user ignored", "User: ${payload.fromUsername}")
                                return
                            }

                            log(LogLevel.INFO, "Suggestion received", "${payload.fromUsername}: ${payload.trackInfo.title}")

                            // Check if auto-approval of suggestions is enabled
                            val autoApproveSuggestionsEnabled = context.dataStore.get(ListenTogetherAutoApproveSuggestionsKey, false)

                            if (autoApproveSuggestionsEnabled) {
                                // Automatically approve the suggestion
                                log(LogLevel.INFO, "Auto-approving suggestion", "${payload.fromUsername}: ${payload.trackInfo.title}")
                                approveSuggestion(payload.suggestionId)
                            } else {
                                // Add to pending list and show notification
                                _pendingSuggestions.value += payload
                                // Notify the host with actionable notification
                                if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                                    PackageManager.PERMISSION_GRANTED
                                ) {
                                    showSuggestionNotification(payload)
                                }
                            }
                        }
                    }

                    MessageTypes.SUGGESTION_APPROVED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? SuggestionApprovedPayload ?: return
                        log(LogLevel.INFO, "Suggestion approved", payload.trackInfo.title)

                        // Dismiss notification if it exists (for host who approved via another device/modal)
                        suggestionNotifications.remove(payload.suggestionId)?.let { notifId ->
                            NotificationManagerCompat.from(context).cancel(notifId)
                        }

                        emitEvent(ListenTogetherEvent.SuggestionApproved(payload.suggestionId, payload.trackInfo.title))
                    }

                    MessageTypes.SUGGESTION_REJECTED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? SuggestionRejectedPayload ?: return
                        log(LogLevel.WARNING, "Suggestion rejected", payload.reason ?: "")

                        // Dismiss notification if it exists
                        suggestionNotifications.remove(payload.suggestionId)?.let { notifId ->
                            NotificationManagerCompat.from(context).cancel(notifId)
                        }

                        emitEvent(ListenTogetherEvent.SuggestionRejected(payload.suggestionId, payload.reason))
                    }

                    MessageTypes.AUTO_APPROVAL_CHANGED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? AutoApprovalChangedPayload ?: return
                        log(LogLevel.INFO, "Auto-approval changed", "Enabled: ${payload.enabled}")
                        emitEvent(ListenTogetherEvent.AutoApprovalChanged(payload.enabled))
                    }

                    MessageTypes.ERROR -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? ErrorPayload ?: return
                        log(LogLevel.ERROR, "Server error", "${payload.code}: ${payload.message}")

                        when (payload.code) {
                            // The JSON v2 server normally refuses a dead
                            // session at the socket upgrade (HTTP 401,
                            // handled in handleSocketFailure); if it
                            // ever arrives as a message instead, the
                            // session is just as gone. There is no
                            // silent rejoin: the user rejoins with the
                            // room code, so the host sees the request.
                            "session_not_found", "not_member" -> {
                                clearRoomSession()
                                closeSocket()
                                _connectionState.value = ConnectionState.ERROR
                                emitEvent(
                                    ListenTogetherEvent.ConnectionError(
                                        context.getString(R.string.listen_together_session_expired),
                                    ),
                                )
                            }

                            // Avatar problems never disturb the room:
                            // the participant simply shows the default
                            // logo or an initial.
                            "invalid_avatar", "avatar_already_set" ->
                                log(LogLevel.WARNING, "Room avatar not accepted", payload.code)

                            else -> emitEvent(ListenTogetherEvent.ServerError(payload.code, payload.message))
                        }
                    }

                    MessageTypes.PONG -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? PongPayload
                        if (payload != null) {
                            val firstSample =
                                serverClock.recordPong(
                                    payload.clientTime,
                                    payload.serverReceiveTime,
                                    payload.serverSendTime,
                                )
                            if (firstSample && _role.value == RoomRole.GUEST && _roomState.value != null) requestSync()
                        }
                        log(LogLevel.DEBUG, "Pong received")
                    }

                    MessageTypes.RECONNECTED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? ReconnectedPayload ?: return
                        val confirmingCreate = pendingAction is PendingAction.CreateRoom
                        pendingAction = null
                        awaitingJoinApproval = false
                        _userId.value = payload.userId
                        _role.value = if (payload.isHost) RoomRole.HOST else RoomRole.GUEST
                        _roomState.value = payload.state
                        storedRoomCode = payload.roomCode
                        lastPlaybackRevision.set(payload.state.revision)

                        wasHost = payload.isHost
                        sessionStartTime = System.currentTimeMillis()
                        savePersistedSession()
                        evaluateBackgroundDisconnectPolicy("reconnected")
                        reconnectAttempts = 0
                        acquireWakeLock()
                        if (payload.isHost) sendAutoApprovalIfHost()

                        if (confirmingCreate) {
                            // First socket of a room this phone just
                            // created: the server calls it a reconnect
                            // (the host existed since POST /rooms), the
                            // UI and manager expect RoomCreated.
                            log(LogLevel.INFO, "Room created", "Code: ${payload.roomCode}")
                            emitEvent(ListenTogetherEvent.RoomCreated(payload.roomCode, payload.userId))
                            scope.launch(Dispatchers.Main) {
                                Toast
                                    .makeText(
                                        context,
                                        context.getString(R.string.listen_together_room_created, payload.roomCode),
                                        Toast.LENGTH_LONG,
                                    ).show()
                            }
                        } else {
                            log(
                                LogLevel.INFO,
                                "Successfully reconnected to room",
                                "Code: ${payload.roomCode}, isHost: ${payload.isHost}",
                            )
                            emitEvent(
                                ListenTogetherEvent.Reconnected(
                                    payload.roomCode,
                                    payload.userId,
                                    payload.state,
                                    payload.isHost,
                                ),
                            )
                        }
                    }

                    MessageTypes.USER_AVATAR, MessageTypes.AVATAR_UPDATED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? AvatarUpdatedPayload ?: return
                        // An update carrying any avatar field replaces
                        // all of them (switching to the logo clears
                        // the photo URL, and vice versa); an empty
                        // update keeps what is already shown.
                        val hasAvatarFields =
                            payload.avatar != null || payload.avatarUrl != null ||
                                payload.avatarKind != null
                        if (hasAvatarFields) {
                            _roomState.value =
                                _roomState.value?.copy(
                                    users =
                                        _roomState.value!!.users.map { user ->
                                            if (user.userId == payload.userId) {
                                                user.copy(
                                                    avatar = payload.avatar,
                                                    publicId =
                                                        payload.publicId
                                                            ?: user.publicId,
                                                    avatarUrl = payload.avatarUrl,
                                                    avatarKind = payload.avatarKind,
                                                )
                                            } else {
                                                user
                                            }
                                        },
                                )
                            _pendingJoinRequests.value =
                                _pendingJoinRequests.value.map { request ->
                                    if (request.userId == payload.userId) {
                                        request.copy(
                                            avatar = payload.avatar,
                                            publicId =
                                                payload.publicId
                                                    ?: request.publicId,
                                            avatarUrl = payload.avatarUrl,
                                            avatarKind = payload.avatarKind,
                                        )
                                    } else {
                                        request
                                    }
                                }
                        }
                        log(LogLevel.DEBUG, "Room avatar updated", payload.userId)
                    }

                    MessageTypes.USER_RECONNECTED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? UserReconnectedPayload ?: return
                        // Mark user as connected in the room state
                        _roomState.value =
                            _roomState.value?.copy(
                                users =
                                    _roomState.value!!.users.map { user ->
                                        if (user.userId == payload.userId) user.copy(isConnected = true) else user
                                    },
                            )
                        log(LogLevel.INFO, "User reconnected", payload.username)
                        emitEvent(ListenTogetherEvent.UserReconnected(payload.userId, payload.username))
                    }

                    MessageTypes.USER_DISCONNECTED -> {
                        val payload = codec.decodePayload(msgType, payloadBytes) as? UserDisconnectedPayload ?: return
                        // Mark user as disconnected in the room state
                        _roomState.value =
                            _roomState.value?.copy(
                                users =
                                    _roomState.value!!.users.map { user ->
                                        if (user.userId == payload.userId) user.copy(isConnected = false) else user
                                    },
                            )
                        log(LogLevel.INFO, "User temporarily disconnected", payload.username)
                        emitEvent(ListenTogetherEvent.UserDisconnected(payload.userId, payload.username))
                    }

                    else -> {
                        log(LogLevel.WARNING, "Unknown message type", msgType)
                    }
                }
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Error parsing message", e.message)
            }
        }

        private fun sendMessage(
            type: String,
            payload: Any?,
        ): Boolean {
            val socket = webSocket
            if (socket == null || !socketOpen) {
                log(LogLevel.WARNING, "Not sending, socket not open", type)
                return false
            }
            return try {
                val text = codec.encode(type, payload)
                log(LogLevel.DEBUG, "Sending message", type)
                val success = socket.send(text)
                if (!success) {
                    log(LogLevel.ERROR, "Failed to send message", type)
                }
                success
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Error encoding message", "$type: ${e.message}")
                false
            }
        }

        private fun sendMessageNoPayload(type: String): Boolean = sendMessage(type, null)

        /**
         * Pushes the auto-approval preference to the server (host
         * only). Server-side auto-approval would also wave through
         * blocked usernames before this client ever sees the request,
         * so while the block list is non-empty the server switch
         * stays off and join requests keep arriving here, where the
         * blocked check and the preference are applied locally.
         */
        private fun sendAutoApprovalIfHost() {
            if (_role.value != RoomRole.HOST || _roomState.value == null) return
            val preferred = context.dataStore.get(ListenTogetherAutoApprovalKey, false)
            val effective = preferred && _blockedUsernames.value.isEmpty()
            if (preferred && !effective) {
                log(
                    LogLevel.INFO,
                    "Server auto-approval held off",
                    "Blocked users exist; approving locally instead",
                )
            }
            sendMessage(MessageTypes.SET_AUTO_APPROVAL, SetAutoApprovalPayload(effective))
        }

        /** Host-only public switch; persists the preference and pushes it. */
        fun setAutoApproval(enabled: Boolean) {
            scope.launch {
                context.safeDataStoreEdit { preferences ->
                    preferences[ListenTogetherAutoApprovalKey] = enabled
                }
            }
            if (_role.value == RoomRole.HOST && _roomState.value != null) {
                val effective = enabled && _blockedUsernames.value.isEmpty()
                sendMessage(MessageTypes.SET_AUTO_APPROVAL, SetAutoApprovalPayload(effective))
            }
        }

        private fun observeAutoApprovalPreference() {
            scope.launch {
                try {
                    context.dataStore.data
                        .map { it[ListenTogetherAutoApprovalKey] ?: false }
                        .distinctUntilChanged()
                        .collect { sendAutoApprovalIfHost() }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error observing auto-approval preference")
                }
            }
        }

        // Public API methods

        /**
         * Create a new listening room on the Pagaska server. Any room
         * this phone is currently in is left first; the participant
         * name comes from the local profile (see resolveParticipantName).
         */
        fun createRoom(username: String) {
            // Listen Together runs on the Pagaska server, so it
            // stays off until Privacy & Policy consent: no room is
            // created and no id, name, or photo is sent. The UI
            // offers the consent dialog; this is the backstop for
            // every entry point (including invite links).
            if (!LocalProfile.hasPrivacyConsent(context)) {
                log(LogLevel.WARNING, "Create room blocked: no privacy consent")
                emitEvent(
                    ListenTogetherEvent.ConnectionError(
                        context.getString(R.string.privacy_consent_required),
                    ),
                )
                return
            }
            sessionApplyGeneration.incrementAndGet()
            healthCheckGeneration.incrementAndGet()
            reconnectAttempts = 0
            lastPlaybackRevision.set(0L)
            if (_roomState.value != null) {
                sendMessageNoPayload(MessageTypes.LEAVE_ROOM)
            }
            closeSocket()
            clearPersistedSession()
            sessionToken = null
            storedRoomCode = null
            wasHost = false
            awaitingJoinApproval = false
            _roomState.value = null
            _role.value = RoomRole.NONE

            val participantName = resolveParticipantName(username)
            storedUsername = participantName
            pendingAction = PendingAction.CreateRoom(participantName)
            evaluateBackgroundDisconnectPolicy("create_room_queued")
            startCreateRoom(participantName)
        }

        /**
         * Join an existing room by code. The guest socket carries the
         * participant name in a header; the host then approves or
         * rejects the request (JoinPending, then JoinApproved or
         * JoinRejected).
         */
        fun joinRoom(
            roomCode: String,
            username: String,
        ) {
            if (!LocalProfile.hasPrivacyConsent(context)) {
                log(LogLevel.WARNING, "Join room blocked: no privacy consent")
                emitEvent(
                    ListenTogetherEvent.JoinRejected(
                        context.getString(R.string.privacy_consent_required),
                    ),
                )
                return
            }
            val normalizedCode = roomCode.trim().uppercase()
            if (normalizedCode.length != 8 || !normalizedCode.all { it.isLetterOrDigit() }) {
                log(LogLevel.WARNING, "Invalid room code", roomCode)
                emitEvent(
                    ListenTogetherEvent.JoinRejected(
                        context.getString(R.string.listen_together_room_not_found),
                    ),
                )
                return
            }
            sessionApplyGeneration.incrementAndGet()
            healthCheckGeneration.incrementAndGet()
            reconnectAttempts = 0
            lastPlaybackRevision.set(0L)
            if (_roomState.value != null) {
                sendMessageNoPayload(MessageTypes.LEAVE_ROOM)
            }
            closeSocket()
            clearPersistedSession()
            sessionToken = null
            wasHost = false
            _roomState.value = null
            _role.value = RoomRole.NONE

            val participantName = resolveParticipantName(username)
            storedUsername = participantName
            storedRoomCode = normalizedCode
            pendingAction = PendingAction.JoinRoom(normalizedCode, participantName)
            evaluateBackgroundDisconnectPolicy("join_room_queued")
            openGuestSocket(normalizedCode, participantName)
        }

        /**
         * Leave the current room (or withdraw a pending join request).
         * The socket only exists inside a room, so leaving also
         * disconnects; creating or joining again reconnects.
         */
        fun leaveRoom() {
            if (_roomState.value != null) {
                sendMessageNoPayload(MessageTypes.LEAVE_ROOM)
            }
            closeSocket()
            clearRoomSession()
            storedUsername = null
            _userId.value = null
            _connectionState.value = ConnectionState.DISCONNECTED
            evaluateBackgroundDisconnectPolicy("leave_room")
        }

        /**
         * Approve a join request (host only)
         */
        fun approveJoin(userId: String) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot approve join", "Not host")
                return
            }
            sendMessage(MessageTypes.APPROVE_JOIN, ApproveJoinPayload(userId))

            // Dismiss notification immediately when approved from UI
            joinRequestNotifications.remove(userId)?.let { notifId ->
                NotificationManagerCompat.from(context).cancel(notifId)
            }
        }

        /**
         * Reject a join request (host only)
         */
        fun rejectJoin(
            userId: String,
            reason: String? = null,
        ) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot reject join", "Not host")
                return
            }
            sendMessage(MessageTypes.REJECT_JOIN, RejectJoinPayload(userId, reason))
            _pendingJoinRequests.value = _pendingJoinRequests.value.filter { it.userId != userId }

            // Dismiss notification immediately when rejected from UI
            joinRequestNotifications.remove(userId)?.let { notifId ->
                NotificationManagerCompat.from(context).cancel(notifId)
            }
        }

        /**
         * Kick a user from the room (host only)
         */
        fun kickUser(
            userId: String,
            reason: String? = null,
        ) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot kick user", "Not host")
                return
            }
            sendMessage(MessageTypes.KICK_USER, KickUserPayload(userId, reason))
        }

        /**
         * Transfer host role to another user (host only)
         */
        fun transferHost(newHostId: String) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot transfer host", "Not host")
                return
            }
            sendMessage(MessageTypes.TRANSFER_HOST, TransferHostPayload(newHostId))
        }

        /**
         * Send a playback action (host only)
         */
        fun sendPlaybackAction(
            action: String,
            trackId: String? = null,
            position: Long? = null,
            trackInfo: TrackInfo? = null,
            insertNext: Boolean? = null,
            queue: List<TrackInfo>? = null,
            queueTitle: String? = null,
            volume: Float? = null,
        ) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot control playback", "Not host")
                return
            }
            // The server caps the room queue at 200 and one message at
            // 256 KB; a longer host queue is trimmed to what the room
            // can hold instead of failing the whole sync.
            val cappedQueue = queue?.take(MAX_QUEUE_TRACKS)
            sendMessage(
                MessageTypes.PLAYBACK_ACTION,
                PlaybackActionPayload(
                    action = action,
                    trackId = trackId,
                    position = position,
                    trackInfo = trackInfo,
                    insertNext = insertNext,
                    // change_track carries no queue on this server;
                    // it is sent as sync_queue right below.
                    queue = if (action == PlaybackActions.CHANGE_TRACK) null else cappedQueue,
                    queueTitle = queueTitle,
                    volume = volume,
                    capturedAtServerTime =
                        serverTimeNow().takeIf {
                            position != null &&
                                (action == PlaybackActions.PLAY || action == PlaybackActions.PAUSE || action == PlaybackActions.SEEK)
                        },
                    // Start the new track paused, like the old
                    // server did; the manager follows with PLAY when
                    // the host is actually playing.
                    isPlaying = if (action == PlaybackActions.CHANGE_TRACK) false else null,
                ),
            )
            if (action == PlaybackActions.CHANGE_TRACK && cappedQueue != null) {
                sendMessage(
                    MessageTypes.PLAYBACK_ACTION,
                    PlaybackActionPayload(
                        action = PlaybackActions.SYNC_QUEUE,
                        queue = cappedQueue,
                        queueTitle = queueTitle,
                    ),
                )
            }
        }

        /**
         * Signal that buffering is complete for the current track
         */
        fun sendBufferReady(trackId: String) {
            val sanitizedTrackId = trackId.trim()
            if (sanitizedTrackId.isEmpty()) {
                log(LogLevel.WARNING, "Skipping buffer ready", "Track ID is blank")
                return
            }
            sendMessage(MessageTypes.BUFFER_READY, BufferReadyPayload(sanitizedTrackId))
        }

        /**
         * Suggest a track to the host (guest only)
         */
        fun suggestTrack(trackInfo: TrackInfo) {
            if (!isInRoom) {
                log(LogLevel.ERROR, "Cannot suggest track", "Not in room")
                return
            }
            if (_role.value == RoomRole.HOST) {
                log(LogLevel.WARNING, "Host should not suggest tracks")
                return
            }
            sendMessage(MessageTypes.SUGGEST_TRACK, SuggestTrackPayload(trackInfo, UUID.randomUUID().toString()))
            scope.launch(Dispatchers.Main) {
                Toast.makeText(context, context.getString(R.string.listen_together_suggestion_sent), Toast.LENGTH_SHORT).show()
            }
        }

        /**
         * Approve a suggestion (host only)
         */
        fun approveSuggestion(suggestionId: String) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot approve suggestion", "Not host")
                return
            }
            sendMessage(MessageTypes.APPROVE_SUGGESTION, ApproveSuggestionPayload(suggestionId))
            // Remove locally from pending list
            _pendingSuggestions.value = _pendingSuggestions.value.filter { it.suggestionId != suggestionId }

            // Dismiss notification immediately when approved from UI
            suggestionNotifications.remove(suggestionId)?.let { notifId ->
                NotificationManagerCompat.from(context).cancel(notifId)
            }
        }

        /**
         * Reject a suggestion (host only)
         */
        fun rejectSuggestion(
            suggestionId: String,
            reason: String? = null,
        ) {
            if (_role.value != RoomRole.HOST) {
                log(LogLevel.ERROR, "Cannot reject suggestion", "Not host")
                return
            }
            sendMessage(MessageTypes.REJECT_SUGGESTION, RejectSuggestionPayload(suggestionId, reason))
            _pendingSuggestions.value = _pendingSuggestions.value.filter { it.suggestionId != suggestionId }

            // Dismiss notification immediately when rejected from UI
            suggestionNotifications.remove(suggestionId)?.let { notifId ->
                NotificationManagerCompat.from(context).cancel(notifId)
            }
        }

        /**
         * Request current playback state from server (for guest re-sync)
         */
        fun requestSync() {
            if (_roomState.value == null) {
                log(LogLevel.ERROR, "Cannot request sync", "Not in room")
                return
            }
            log(LogLevel.INFO, "Requesting sync state from server")
            sendMessageNoPayload(MessageTypes.REQUEST_SYNC)
        }

        /**
         * Block a user permanently (internal list). Prevents their join requests and suggestions from appearing.
         */
        fun blockUser(username: String) {
            val updated = _blockedUsernames.value.toMutableSet()
            updated.add(username)
            _blockedUsernames.value = updated

            // Filter out blocked users from pending requests and suggestions
            _pendingJoinRequests.value =
                _pendingJoinRequests.value
                    .filter { it.username !in _blockedUsernames.value }
            _pendingSuggestions.value =
                _pendingSuggestions.value
                    .filter { it.fromUsername !in _blockedUsernames.value }

            // Save to storage
            scope.launch {
                saveBlockedUsernames()
            }

            // A non-empty block list holds server auto-approval off.
            sendAutoApprovalIfHost()
            log(LogLevel.INFO, "User blocked", username)
        }

        /**
         * Unblock a previously blocked user
         */
        fun unblockUser(username: String) {
            val updated = _blockedUsernames.value.toMutableSet()
            updated.remove(username)
            _blockedUsernames.value = updated

            // Save to storage
            scope.launch {
                saveBlockedUsernames()
            }

            sendAutoApprovalIfHost()
            log(LogLevel.INFO, "User unblocked", username)
        }

        /**
         * Check if a user is blocked
         */
        fun isUserBlocked(username: String): Boolean = username in _blockedUsernames.value

        /**
         * Check if currently in a room
         */
        val isInRoom: Boolean
            get() = _roomState.value != null

        /**
         * Check if current user is host
         */
        val isHost: Boolean
            get() = _role.value == RoomRole.HOST

        /**
         * Force reconnection to server (useful for manual recovery)
         */
        fun forceReconnect() {
            log(LogLevel.INFO, "Forcing reconnection to server")
            reconnectAttempts = 0
            // Close without leaving: the session token (or the pending
            // join) is what connect() resumes from, and the server
            // keeps the seat during its disconnect grace period.
            closeSocket()
            _connectionState.value = ConnectionState.DISCONNECTED
            evaluateBackgroundDisconnectPolicy("force_reconnect")
            scope.launch {
                delay(500)
                connect()
            }
        }

        /**
         * Check if there's a persisted session available for recovery
         */
        val hasPersistedSession: Boolean
            get() = sessionToken != null && storedRoomCode != null

        /**
         * Get the persisted room code if available
         */
        fun getPersistedRoomCode(): String? = storedRoomCode

        /**
         * Get current session age in milliseconds
         */
        fun getSessionAge(): Long =
            if (sessionStartTime > 0) {
                System.currentTimeMillis() - sessionStartTime
            } else {
                0L
            }
    }
