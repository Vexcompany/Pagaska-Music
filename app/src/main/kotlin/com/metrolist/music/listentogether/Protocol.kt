/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Message types for Listen Together protocol
 */
object MessageTypes {
    // Client -> Server
    const val CREATE_ROOM = "create_room"
    const val JOIN_ROOM = "join_room"
    const val LEAVE_ROOM = "leave_room"
    const val APPROVE_JOIN = "approve_join"
    const val REJECT_JOIN = "reject_join"
    const val PLAYBACK_ACTION = "playback_action"
    const val BUFFER_READY = "buffer_ready"
    const val KICK_USER = "kick_user"
    const val TRANSFER_HOST = "transfer_host"
    const val PING = "ping"
    const val CHAT = "chat"
    const val REQUEST_SYNC = "request_sync"
    const val RECONNECT = "reconnect"
    const val SET_AUTO_APPROVAL = "set_auto_approval"
    const val SET_AVATAR = "set_avatar"
    const val SUGGEST_TRACK = "suggest_track"
    const val APPROVE_SUGGESTION = "approve_suggestion"
    const val REJECT_SUGGESTION = "reject_suggestion"

    // Server -> Client
    const val ROOM_CREATED = "room_created"
    const val JOIN_REQUEST = "join_request"
    const val JOIN_APPROVED = "join_approved"
    const val JOIN_REJECTED = "join_rejected"
    const val USER_JOINED = "user_joined"
    const val USER_LEFT = "user_left"
    const val SYNC_PLAYBACK = "sync_playback"
    const val BUFFER_WAIT = "buffer_wait"
    const val BUFFER_COMPLETE = "buffer_complete"
    const val ERROR = "error"
    const val PONG = "pong"
    const val HOST_CHANGED = "host_changed"
    const val KICKED = "kicked"
    const val SYNC_STATE = "sync_state"
    const val RECONNECTED = "reconnected"
    const val USER_RECONNECTED = "user_reconnected"
    const val USER_DISCONNECTED = "user_disconnected"
    const val SUGGESTION_RECEIVED = "suggestion_received"
    const val SUGGESTION_APPROVED = "suggestion_approved"
    const val SUGGESTION_REJECTED = "suggestion_rejected"
    const val JOIN_PENDING = "join_pending"
    const val AUTO_APPROVAL_CHANGED = "auto_approval_changed"
    const val USER_AVATAR = "user_avatar"
    const val AVATAR_UPDATED = "avatar_updated"
}

/**
 * Playback action types
 */
object PlaybackActions {
    const val PLAY = "play"
    const val PAUSE = "pause"
    const val SEEK = "seek"
    const val SKIP_NEXT = "skip_next"
    const val SKIP_PREV = "skip_prev"
    const val CHANGE_TRACK = "change_track"
    const val QUEUE_ADD = "queue_add"
    const val QUEUE_REMOVE = "queue_remove"
    const val QUEUE_CLEAR = "queue_clear"
    const val SYNC_QUEUE = "sync_queue"
    const val SET_VOLUME = "set_volume"
}

/**
 * Track information
 */
@Serializable
data class TrackInfo(
    val id: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    @SerialName("duration_ms") val duration: Long, // milliseconds
    val thumbnail: String? = null,
    @SerialName("suggested_by") val suggestedBy: String? = null
)

/**
 * User information
 */
@Serializable
data class UserInfo(
    @SerialName("user_id") val userId: String,
    val username: String,
    @SerialName("is_host") val isHost: Boolean,
    @SerialName("is_connected") val isConnected: Boolean = true,
    // Legacy room avatar (see RoomAvatar): a small base64 JPEG copy
    // of a custom profile photo, or the exact default-logo marker
    // while they have none (the UI renders its bundled Pagaska
    // logo). Still sent as a fallback when a profile sync fails,
    // and by older clients. Null when the server profile below
    // covers this participant, or from very old clients (the UI
    // then shows an initial).
    val avatar: String? = null,
    // The participant's anonymous persistent id (their server
    // profile identity, stable across rooms; not the room-scoped
    // user_id above). Null from older servers/clients.
    @SerialName("persistent_user_id") val persistentUserId: String? = null,
    // Server avatar path (`/avatars/<id>/<hash>.jpg`) for a custom
    // photo stored on the Pagaska server (expires after 7 days);
    // peers download/cache that small JPEG. Null for the logo.
    @SerialName("avatar_url") val avatarUrl: String? = null,
    // Server avatar kind: a custom photo kind, or a logo kind while
    // the participant has no accepted custom photo.
    @SerialName("avatar_kind") val avatarKind: String? = null
)

/**
 * Room state
 */
@Serializable
data class RoomState(
    @SerialName("room_code") val roomCode: String,
    @SerialName("host_id") val hostId: String,
    val users: List<UserInfo>,
    @SerialName("current_track") val currentTrack: TrackInfo? = null,
    @SerialName("is_playing") val isPlaying: Boolean,
    val position: Long, // milliseconds
    @SerialName("last_update") val lastUpdate: Long, // unix timestamp ms
    val volume: Float = 1f,
    val queue: List<TrackInfo> = emptyList(),
    val revision: Long = 0L,
)

// Request payloads

@Serializable
data class CreateRoomPayload(
    val username: String,
    // Host legacy avatar fallback, sent in the POST /rooms body
    // (see RoomAvatar). Omitted when the server profile covers the
    // host; the logo marker when the photo must not be shown.
    val avatar: String? = null,
    // Host anonymous persistent id, so the server can attach the
    // stored server profile (name/photo) to the room participant.
    @SerialName("user_id") val userId: String? = null
)

/**
 * Guest legacy avatar fallback, sent as `set_avatar` right after
 * the guest socket opens, before the host decides on the join
 * request, so the host sees the avatar on the request itself: a
 * small custom-photo copy, or the exact default-logo marker
 * (never the logo as an image). Only sent when the guest's server
 * profile does not already cover them (sync failure fallback, or
 * a photo the server rejected, which sends the marker instead).
 * The guest's anonymous id travels in the `X-User-Id` header.
 */
@Serializable
data class SetAvatarPayload(
    val avatar: String? = null
)

/** A participant's avatar changed while the room is running. */
@Serializable
data class AvatarUpdatedPayload(
    @SerialName("user_id") val userId: String,
    val avatar: String? = null,
    @SerialName("persistent_user_id") val persistentUserId: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("avatar_kind") val avatarKind: String? = null
)

@Serializable
data class JoinRoomPayload(
    @SerialName("room_code") val roomCode: String,
    val username: String
)

@Serializable
data class ApproveJoinPayload(
    @SerialName("user_id") val userId: String
)

@Serializable
data class RejectJoinPayload(
    @SerialName("user_id") val userId: String,
    val reason: String? = null
)

@Serializable
data class PlaybackActionPayload(
    val action: String,
    @SerialName("track_id") val trackId: String? = null,
    val position: Long? = null, // milliseconds
    @SerialName("track_info") val trackInfo: TrackInfo? = null,
    @SerialName("insert_next") val insertNext: Boolean? = null,
    val queue: List<TrackInfo>? = null,
    @SerialName("queue_title") val queueTitle: String? = null,
    val volume: Float? = null,
    @SerialName("server_time") val serverTime: Long? = null,
    val revision: Long = 0L,
    @SerialName("captured_at_server_time") val capturedAtServerTime: Long? = null,
    // Only meaningful on change_track: the JSON v2 server starts the new
    // track playing unless this is explicitly false. The manager sends a
    // separate PLAY right after when the host is actually playing, which
    // is the behaviour the old server had built in.
    @SerialName("is_playing") val isPlaying: Boolean? = null,
)

@Serializable
data class PingPayload(
    @SerialName("client_time") val clientTime: Long,
    val sequence: Long,
)

@Serializable
data class BufferReadyPayload(
    @SerialName("track_id") val trackId: String
)

@Serializable
data class KickUserPayload(
    @SerialName("user_id") val userId: String,
    val reason: String? = null
)

@Serializable
data class TransferHostPayload(
    @SerialName("new_host_id") val newHostId: String
)

@Serializable
data class ChatPayload(
    val message: String
)

// Suggestions payloads

@Serializable
data class SuggestTrackPayload(
    @SerialName("track_info") val trackInfo: TrackInfo,
    // Client-generated so the guest can recognise the approval/rejection
    // of its own suggestion; the server echoes it back unchanged.
    @SerialName("suggestion_id") val suggestionId: String? = null
)

@Serializable
data class SetAutoApprovalPayload(
    val enabled: Boolean
)

@Serializable
data class JoinPendingPayload(
    @SerialName("user_id") val userId: String
)

@Serializable
data class AutoApprovalChangedPayload(
    val enabled: Boolean
)

@Serializable
data class SuggestionReceivedPayload(
    @SerialName("suggestion_id") val suggestionId: String,
    @SerialName("from_user_id") val fromUserId: String,
    @SerialName("from_username") val fromUsername: String,
    @SerialName("track_info") val trackInfo: TrackInfo
)

@Serializable
data class ApproveSuggestionPayload(
    @SerialName("suggestion_id") val suggestionId: String
)

@Serializable
data class RejectSuggestionPayload(
    @SerialName("suggestion_id") val suggestionId: String,
    val reason: String? = null
)

@Serializable
data class SuggestionApprovedPayload(
    @SerialName("suggestion_id") val suggestionId: String,
    @SerialName("track_info") val trackInfo: TrackInfo
)

@Serializable
data class SuggestionRejectedPayload(
    @SerialName("suggestion_id") val suggestionId: String,
    val reason: String? = null
)

// Response payloads

@Serializable
data class RoomCreatedPayload(
    @SerialName("room_code") val roomCode: String,
    @SerialName("user_id") val userId: String,
    @SerialName("session_token") val sessionToken: String
)

@Serializable
data class JoinRequestPayload(
    @SerialName("user_id") val userId: String,
    val username: String,
    val avatar: String? = null,
    @SerialName("persistent_user_id") val persistentUserId: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("avatar_kind") val avatarKind: String? = null
)

@Serializable
data class JoinApprovedPayload(
    @SerialName("room_code") val roomCode: String,
    @SerialName("user_id") val userId: String,
    @SerialName("session_token") val sessionToken: String,
    val state: RoomState
)

@Serializable
data class JoinRejectedPayload(
    val reason: String
)

@Serializable
data class UserJoinedPayload(
    @SerialName("user_id") val userId: String,
    val username: String,
    val avatar: String? = null,
    @SerialName("persistent_user_id") val persistentUserId: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("avatar_kind") val avatarKind: String? = null
)

@Serializable
data class UserLeftPayload(
    @SerialName("user_id") val userId: String,
    val username: String,
    val reason: String? = null
)

@Serializable
data class BufferWaitPayload(
    @SerialName("track_id") val trackId: String,
    @SerialName("waiting_for") val waitingFor: List<String>
)

@Serializable
data class BufferCompletePayload(
    @SerialName("track_id") val trackId: String
)

@Serializable
data class ErrorPayload(
    val code: String,
    val message: String
)

@Serializable
data class ChatMessagePayload(
    @SerialName("user_id") val userId: String,
    val username: String,
    val message: String,
    val timestamp: Long
)

@Serializable
data class HostChangedPayload(
    @SerialName("new_host_id") val newHostId: String,
    @SerialName("new_host_name") val newHostName: String
)

@Serializable
data class KickedPayload(
    val reason: String
)

/**
 * Sync state payload - sent to guest when they request current state
 */
@Serializable
data class SyncStatePayload(
    @SerialName("current_track") val currentTrack: TrackInfo?,
    @SerialName("is_playing") val isPlaying: Boolean,
    val position: Long,
    @SerialName("last_update") val lastUpdate: Long,
    val queue: List<TrackInfo>? = null,
    val volume: Float? = null,
    val revision: Long = 0L,
    // Participants from the wrapped room state, so a sync also
    // refreshes names/avatars, not only playback.
    val users: List<UserInfo> = emptyList(),
)

@Serializable
data class PongPayload(
    @SerialName("client_time") val clientTime: Long,
    @SerialName("server_receive_time") val serverReceiveTime: Long,
    @SerialName("server_send_time") val serverSendTime: Long,
    val sequence: Long,
)

// Reconnection payloads

@Serializable
data class ReconnectPayload(
    @SerialName("session_token") val sessionToken: String
)

@Serializable
data class ReconnectedPayload(
    @SerialName("room_code") val roomCode: String,
    @SerialName("user_id") val userId: String,
    val state: RoomState,
    @SerialName("is_host") val isHost: Boolean
)

@Serializable
data class UserReconnectedPayload(
    @SerialName("user_id") val userId: String,
    val username: String
)

@Serializable
data class UserDisconnectedPayload(
    @SerialName("user_id") val userId: String,
    val username: String
)
