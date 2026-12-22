/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import timber.log.Timber

/**
 * Codec for the Pagaska Listen Together JSON protocol v2.
 *
 * Every WebSocket frame is one JSON text message with the envelope
 * `{ "type": "...", "payload": { ... } }`. Outgoing payloads are the
 * model classes in Protocol.kt serialized directly (their serial
 * names already match the wire). Incoming payloads are mapped field
 * by field onto those same model classes, because a few server
 * shapes differ from the models the manager and UI were built
 * against:
 *
 * - a room state arrives as `room_state` with `position_ms`, and its
 *   users carry `id` instead of `user_id`;
 * - `join_approved` / `reconnected` carry no top-level room code —
 *   it is read out of the embedded room state;
 * - `user_joined` nests the whole user object;
 * - `host_changed` and `suggestion_received` call the name
 *   `username`, not `new_host_name` / `from_username`;
 * - `sync_state` wraps a full room state instead of flat fields;
 * - users (room state, `user_joined`, `join_request`,
 *   `avatar_updated`) may carry a legacy `avatar` field (a small
 *   base64 JPEG profile-photo copy, or the exact default-logo
 *   marker; see RoomAvatar) and/or the server-profile fields
 *   `persistent_user_id`, `avatar_url` (a strict
 *   `/avatars/<id>/<hash>.jpg` path), and `avatar_kind` — all
 *   size/shape-capped here before they reach the UI;
 * - `sync_playback` reports `position_ms` / `is_playing`, and the
 *   queue-add broadcast after an approved suggestion omits
 *   `track_id`, `position_ms`, `is_playing`, and `volume` entirely.
 *
 * Unknown fields are ignored everywhere, and missing optional fields
 * read as null/empty instead of failing the whole message, so a
 * server that adds fields later does not break this client.
 */
class MessageCodec {
    companion object {
        private const val TAG = "MessageCodec"
    }

    private val json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = false
        }

    /** Encodes one envelope ready to send as a WebSocket text frame. */
    fun encode(
        msgType: String,
        payload: Any?,
    ): String =
        buildJsonObject {
            put("type", msgType)
            put("payload", encodePayload(payload))
        }.toString()

    private fun encodePayload(payload: Any?): JsonObject =
        when (payload) {
            null -> JsonObject(emptyMap())
            is CreateRoomPayload -> json.encodeToJsonElement(CreateRoomPayload.serializer(), payload) as JsonObject
            is JoinRoomPayload -> json.encodeToJsonElement(JoinRoomPayload.serializer(), payload) as JsonObject
            is ApproveJoinPayload -> json.encodeToJsonElement(ApproveJoinPayload.serializer(), payload) as JsonObject
            is RejectJoinPayload -> json.encodeToJsonElement(RejectJoinPayload.serializer(), payload) as JsonObject
            is PlaybackActionPayload -> json.encodeToJsonElement(PlaybackActionPayload.serializer(), payload) as JsonObject
            is PingPayload -> json.encodeToJsonElement(PingPayload.serializer(), payload) as JsonObject
            is BufferReadyPayload -> json.encodeToJsonElement(BufferReadyPayload.serializer(), payload) as JsonObject
            is KickUserPayload -> json.encodeToJsonElement(KickUserPayload.serializer(), payload) as JsonObject
            is TransferHostPayload -> json.encodeToJsonElement(TransferHostPayload.serializer(), payload) as JsonObject
            is SetAutoApprovalPayload -> json.encodeToJsonElement(SetAutoApprovalPayload.serializer(), payload) as JsonObject
            is SetAvatarPayload -> json.encodeToJsonElement(SetAvatarPayload.serializer(), payload) as JsonObject
            is SuggestTrackPayload -> json.encodeToJsonElement(SuggestTrackPayload.serializer(), payload) as JsonObject
            is ApproveSuggestionPayload -> json.encodeToJsonElement(ApproveSuggestionPayload.serializer(), payload) as JsonObject
            is RejectSuggestionPayload -> json.encodeToJsonElement(RejectSuggestionPayload.serializer(), payload) as JsonObject
            else -> throw IllegalArgumentException("Unsupported payload type: ${payload::class.simpleName}")
        }

    /**
     * Splits one incoming text frame into its type and payload object.
     * A payload that is missing or not an object reads as empty; the
     * per-type mapping below then decides whether that is usable.
     */
    fun decode(text: String): Pair<String, JsonObject> {
        val root = json.parseToJsonElement(text) as? JsonObject
            ?: throw IllegalArgumentException("Message is not a JSON object")
        val type = root.str("type") ?: throw IllegalArgumentException("Message has no type")
        val payload = root["payload"] as? JsonObject ?: JsonObject(emptyMap())
        return type to payload
    }

    /** Maps an incoming payload onto the model class for [msgType]. */
    fun decodePayload(
        msgType: String,
        payload: JsonObject,
    ): Any? =
        when (msgType) {
            MessageTypes.ROOM_CREATED ->
                RoomCreatedPayload(
                    roomCode = payload.str("room_code") ?: return null,
                    userId = payload.str("user_id") ?: return null,
                    sessionToken = payload.str("session_token") ?: return null,
                )

            MessageTypes.JOIN_PENDING ->
                JoinPendingPayload(userId = payload.str("user_id") ?: return null)

            MessageTypes.JOIN_REQUEST -> {
                // Flat fields, or a nested user object like
                // user_joined; accept both shapes.
                val user = payload.obj("user")?.let { userInfo(it) }
                JoinRequestPayload(
                    userId = payload.str("user_id") ?: user?.userId ?: return null,
                    username = payload.str("username") ?: user?.username ?: return null,
                    avatar = RoomAvatar.sanitized(payload.str("avatar")) ?: user?.avatar,
                    persistentUserId =
                        payload.str("persistent_user_id")?.take(64) ?: user?.persistentUserId,
                    avatarUrl =
                        RoomAvatar.sanitizedAvatarPath(payload.str("avatar_url"))
                            ?: user?.avatarUrl,
                    avatarKind =
                        payload.str("avatar_kind")?.trim()?.take(32) ?: user?.avatarKind,
                )
            }

            MessageTypes.JOIN_APPROVED -> {
                val state = payload.obj("room_state")?.let { roomState(it) } ?: return null
                JoinApprovedPayload(
                    roomCode = state.roomCode,
                    userId = payload.str("user_id") ?: return null,
                    sessionToken = payload.str("session_token") ?: return null,
                    state = state,
                )
            }

            MessageTypes.JOIN_REJECTED ->
                JoinRejectedPayload(reason = payload.str("reason").orEmpty())

            MessageTypes.USER_JOINED -> {
                val user = payload.obj("user")?.let { userInfo(it) } ?: return null
                UserJoinedPayload(
                    userId = user.userId,
                    username = user.username,
                    avatar = user.avatar ?: RoomAvatar.sanitized(payload.str("avatar")),
                    persistentUserId =
                        user.persistentUserId ?: payload.str("persistent_user_id")?.take(64),
                    avatarUrl =
                        user.avatarUrl
                            ?: RoomAvatar.sanitizedAvatarPath(payload.str("avatar_url")),
                    avatarKind =
                        user.avatarKind ?: payload.str("avatar_kind")?.trim()?.take(32),
                )
            }

            MessageTypes.USER_AVATAR, MessageTypes.AVATAR_UPDATED -> {
                val user = payload.obj("user")?.let { userInfo(it) }
                AvatarUpdatedPayload(
                    userId = payload.str("user_id") ?: user?.userId ?: return null,
                    avatar = RoomAvatar.sanitized(payload.str("avatar")) ?: user?.avatar,
                    persistentUserId =
                        payload.str("persistent_user_id")?.take(64) ?: user?.persistentUserId,
                    avatarUrl =
                        RoomAvatar.sanitizedAvatarPath(payload.str("avatar_url"))
                            ?: user?.avatarUrl,
                    avatarKind =
                        payload.str("avatar_kind")?.trim()?.take(32) ?: user?.avatarKind,
                )
            }

            MessageTypes.USER_LEFT ->
                UserLeftPayload(
                    userId = payload.str("user_id") ?: return null,
                    username = payload.str("username").orEmpty(),
                    reason = payload.str("reason"),
                )

            MessageTypes.HOST_CHANGED ->
                HostChangedPayload(
                    newHostId = payload.str("new_host_id") ?: return null,
                    newHostName = payload.str("username").orEmpty(),
                )

            MessageTypes.KICKED ->
                KickedPayload(reason = payload.str("reason").orEmpty())

            MessageTypes.SYNC_PLAYBACK ->
                PlaybackActionPayload(
                    action = payload.str("action") ?: return null,
                    trackId = payload.str("track_id")?.takeIf { it.isNotEmpty() },
                    position = payload.long("position_ms") ?: payload.long("position"),
                    trackInfo = payload.obj("track_info")?.let { trackInfo(it) },
                    queue = payload.arr("queue")?.mapNotNull { (it as? JsonObject)?.let { track -> trackInfo(track) } },
                    volume = payload.float("volume"),
                    serverTime = payload.long("server_time")?.takeIf { it > 0L },
                    revision = payload.long("revision") ?: 0L,
                    isPlaying = payload.bool("is_playing"),
                )

            MessageTypes.BUFFER_WAIT ->
                BufferWaitPayload(
                    trackId = payload.str("track_id") ?: return null,
                    waitingFor =
                        payload.arr("waiting_for")
                            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                            .orEmpty(),
                )

            MessageTypes.BUFFER_COMPLETE ->
                BufferCompletePayload(trackId = payload.str("track_id") ?: return null)

            MessageTypes.SYNC_STATE -> {
                val state = payload.obj("room_state")?.let { roomState(it) } ?: return null
                SyncStatePayload(
                    currentTrack = state.currentTrack,
                    isPlaying = state.isPlaying,
                    position = state.position,
                    lastUpdate = state.lastUpdate,
                    queue = state.queue,
                    volume = state.volume,
                    revision = state.revision,
                    users = state.users,
                )
            }

            MessageTypes.SUGGESTION_RECEIVED ->
                SuggestionReceivedPayload(
                    suggestionId = payload.str("suggestion_id") ?: return null,
                    fromUserId = payload.str("from_user_id") ?: return null,
                    fromUsername = payload.str("username").orEmpty(),
                    trackInfo = payload.obj("track_info")?.let { trackInfo(it) } ?: return null,
                )

            MessageTypes.SUGGESTION_APPROVED ->
                SuggestionApprovedPayload(
                    suggestionId = payload.str("suggestion_id") ?: return null,
                    trackInfo = payload.obj("track_info")?.let { trackInfo(it) } ?: return null,
                )

            MessageTypes.SUGGESTION_REJECTED ->
                SuggestionRejectedPayload(
                    suggestionId = payload.str("suggestion_id") ?: return null,
                    reason = payload.str("reason")?.takeIf { it.isNotEmpty() },
                )

            MessageTypes.AUTO_APPROVAL_CHANGED ->
                AutoApprovalChangedPayload(enabled = payload.bool("enabled") ?: false)

            MessageTypes.ERROR ->
                ErrorPayload(
                    code = payload.str("code") ?: "unknown",
                    message = payload.str("message").orEmpty(),
                )

            MessageTypes.PONG ->
                PongPayload(
                    clientTime = payload.long("client_time") ?: return null,
                    serverReceiveTime = payload.long("server_receive_time") ?: return null,
                    serverSendTime = payload.long("server_send_time") ?: return null,
                    sequence = payload.long("sequence") ?: 0L,
                )

            MessageTypes.RECONNECTED -> {
                val state = payload.obj("room_state")?.let { roomState(it) } ?: return null
                ReconnectedPayload(
                    roomCode = state.roomCode,
                    userId = payload.str("user_id") ?: return null,
                    state = state,
                    isHost = payload.bool("is_host") ?: (state.hostId == payload.str("user_id")),
                )
            }

            MessageTypes.USER_RECONNECTED ->
                UserReconnectedPayload(
                    userId = payload.str("user_id") ?: return null,
                    username = payload.str("username").orEmpty(),
                )

            MessageTypes.USER_DISCONNECTED ->
                UserDisconnectedPayload(
                    userId = payload.str("user_id") ?: return null,
                    username = payload.str("username").orEmpty(),
                )

            else -> {
                Timber.tag(TAG).w("Unknown message type: $msgType")
                null
            }
        }

    private fun trackInfo(obj: JsonObject): TrackInfo? {
        val id = obj.str("id")?.takeIf { it.isNotEmpty() } ?: return null
        return TrackInfo(
            id = id,
            title = obj.str("title").orEmpty(),
            artist = obj.str("artist").orEmpty(),
            album = obj.str("album")?.takeIf { it.isNotEmpty() },
            duration = obj.long("duration_ms") ?: obj.long("duration") ?: 0L,
            thumbnail = obj.str("thumbnail")?.takeIf { it.isNotEmpty() },
            suggestedBy = obj.str("suggested_by")?.takeIf { it.isNotEmpty() },
        )
    }

    private fun userInfo(obj: JsonObject): UserInfo? {
        // Room-state users carry `id`; accept `user_id` too so a server
        // that renames it later does not silently empty the user list.
        val id = obj.str("id") ?: obj.str("user_id") ?: return null
        return UserInfo(
            userId = id,
            username = obj.str("username").orEmpty(),
            isHost = obj.bool("is_host") ?: false,
            isConnected = obj.bool("is_connected") ?: true,
            avatar = RoomAvatar.sanitized(obj.str("avatar")),
            persistentUserId = obj.str("persistent_user_id")?.take(64),
            avatarUrl = RoomAvatar.sanitizedAvatarPath(obj.str("avatar_url")),
            avatarKind = obj.str("avatar_kind")?.trim()?.take(32),
        )
    }

    private fun roomState(obj: JsonObject): RoomState =
        RoomState(
            roomCode = obj.str("room_code").orEmpty(),
            hostId = obj.str("host_id").orEmpty(),
            users =
                obj.arr("users")
                    ?.mapNotNull { (it as? JsonObject)?.let { user -> userInfo(user) } }
                    .orEmpty(),
            currentTrack = obj.obj("current_track")?.let { trackInfo(it) },
            isPlaying = obj.bool("is_playing") ?: false,
            position = obj.long("position_ms") ?: obj.long("position") ?: 0L,
            lastUpdate = obj.long("last_update") ?: 0L,
            volume = obj.float("volume") ?: 1f,
            queue =
                obj.arr("queue")
                    ?.mapNotNull { (it as? JsonObject)?.let { track -> trackInfo(track) } }
                    .orEmpty(),
            revision = obj.long("revision") ?: 0L,
        )

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.float(key: String): Float? =
        (this[key] as? JsonPrimitive)?.doubleOrNull?.toFloat()

    private fun JsonObject.obj(key: String): JsonObject? =
        this[key] as? JsonObject

    private fun JsonObject.arr(key: String): JsonArray? =
        this[key] as? JsonArray
}
