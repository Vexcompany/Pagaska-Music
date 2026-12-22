/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.content.Context
import com.metrolist.music.profile.LocalProfile
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import timber.log.Timber
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit

/**
 * Syncs this phone's Listen Together profile (display name + small
 * photo copy) to the Pagaska server, under the anonymous random
 * user id from [LocalProfile] — no account, no Google login.
 *
 * Worker contract:
 * - `PUT /profile {user_id, display_name, avatar, confirm_suggestive?}`
 *   where `avatar` is a small JPEG data URL, the exact
 *   `pagaska-logo` marker, or null. Success is
 *   `200 {avatar_url, avatar_kind, avatar_expires_at, nsfw{…}}`;
 *   an explicit photo is `422 {error:"nsfw_explicit"}` and a
 *   possibly-suggestive one is
 *   `409 {error:"nsfw_suggestive_warning"}` until the user
 *   confirms with `confirm_suggestive:true`.
 * - `DELETE /profile/{user_id}` removes the server profile.
 * - Rooms carry `user_id` (host body / guest header) and the
 *   server broadcasts each participant's `persistent_user_id`,
 *   `avatar_url`, and `avatar_kind`; peers fetch
 *   `GET /avatars/{user_id}/{hash}.jpg` (see RoomAvatar). The
 *   `GET /profile/{user_id}` endpoint is not needed by this
 *   client: room broadcasts already carry what the UI renders.
 *
 * Consent gate: nothing here runs before the user agrees to the
 * Privacy & Policy ([LocalProfile.hasPrivacyConsent]). Before
 * consent no anonymous id is created or sent and no name or photo
 * leaves the phone; Listen Together itself is also off (enforced
 * in ListenTogetherClient).
 *
 * Freshness: the last sync's avatar hash/URL/kind/expiry, the
 * local photo content hash, and the synced display name are kept
 * in `profile.json`. An unchanged profile whose server photo has
 * not expired (7 days) is not uploaded again — friends are served
 * from the server-side cache. A changed name/photo, an expired
 * photo, a deleted server profile, or a fresh consent uploads
 * again.
 *
 * Photo checking happens on the server only. There is
 * deliberately no on-device NSFW model: the available models are
 * roughly 9–22 MB with licensing/size terms that do not fit this
 * app's ~22 MB APK. A rejected photo stays on this phone exactly
 * as it was — only the server copy is refused, and rooms then
 * show the Pagaska logo. The legacy data-URL room avatar is a
 * fallback for network failure only, never a way around a
 * rejection or the consent gate.
 *
 * All calls are blocking and best-effort: call from a background
 * dispatcher. A failed sync never blocks creating or joining a
 * room (see [Outcome.roomAvatarField]).
 */
object ServerProfile {
    /** How long the server photo copy lives before re-upload. */
    private const val AVATAR_TTL_MS = 7L * 24 * 60 * 60 * 1000

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient
            .Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    enum class Status {
        /** Uploaded (or confirmed) just now; server holds the profile. */
        SYNCED,

        /** Unchanged and unexpired; nothing was uploaded. */
        ALREADY_FRESH,

        /** No Privacy & Policy consent yet; nothing was sent. */
        NOT_CONSENTED,

        /** Server refused the photo as explicit (422). */
        EXPLICIT_REJECTED,

        /** Server flagged the photo as possibly suggestive (409). */
        SUGGESTIVE_WARNING,

        /** Network/server failure; the profile may be stale. */
        FAILED,
    }

    /**
     * Sync result plus what a room should carry as its legacy
     * `avatar` field: null when the server profile already covers
     * this phone (rooms use `user_id`), the logo marker when the
     * photo must not be shown, or the data-URL fallback when the
     * sync failed for network reasons.
     */
    data class Outcome(
        val status: Status,
        val roomAvatarField: String?,
    )

    /**
     * Syncs the current display name and photo to the server at
     * [baseUrl], unless already fresh. [displayName] is the name
     * rooms show (profile name or the RYVN starting name), capped
     * at the server username limit. [confirmSuggestive] re-sends a
     * flagged photo with the user's explicit confirmation.
     */
    fun sync(
        context: Context,
        baseUrl: String,
        displayName: String,
        confirmSuggestive: Boolean = false,
    ): Outcome {
        if (!LocalProfile.hasPrivacyConsent(context)) {
            // Nothing is created or sent before consent — not even
            // the legacy data-URL avatar.
            return Outcome(Status.NOT_CONSENTED, RoomAvatar.DEFAULT_AVATAR_MARKER)
        }
        val userId = LocalProfile.userId(context)
        if (userId.isEmpty()) {
            return Outcome(Status.FAILED, RoomAvatar.encodeOwnAvatar(context))
        }
        val name =
            displayName
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(LocalProfile.MAX_PARTICIPANT_NAME_LENGTH)
                .trim()
                .ifEmpty { LocalProfile.participantName(context) }
        val contentHash = RoomAvatar.ownAvatarContentHash(context)
        val hasCustomPhoto = LocalProfile.hasPhoto(context)
        val existing = LocalProfile.load(context)

        // The same rejected/flagged photo is not uploaded again on
        // every room join; a different photo (different hash), a
        // confirmation, or deleting the server profile re-opens it.
        if (hasCustomPhoto && contentHash.isNotEmpty()) {
            if (existing?.rejectedContentHash == contentHash) {
                return Outcome(Status.EXPLICIT_REJECTED, RoomAvatar.DEFAULT_AVATAR_MARKER)
            }
            if (!confirmSuggestive && existing?.suggestiveContentHash == contentHash) {
                return Outcome(Status.SUGGESTIVE_WARNING, RoomAvatar.DEFAULT_AVATAR_MARKER)
            }
        }

        if (!confirmSuggestive && isFresh(existing, contentHash, name)) {
            return Outcome(Status.ALREADY_FRESH, null)
        }

        val avatarField = RoomAvatar.encodeOwnAvatar(context)
        val base = ListenTogetherServers.normalizeServerUrl(baseUrl)
        val result =
            runCatching {
                val body =
                    JSONObject()
                        .put("user_id", userId)
                        .put("display_name", name)
                        .put("avatar", avatarField)
                        .apply {
                            if (confirmSuggestive) put("confirm_suggestive", true)
                        }.toString()
                        .toRequestBody("application/json".toMediaType())
                val request =
                    Request
                        .Builder()
                        .url("$base/profile")
                        .header("User-Agent", context.packageName)
                        .put(body)
                        .build()
                httpClient.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    val json = runCatching { JSONObject(text) }.getOrNull()
                    response.code to json
                }
            }.onFailure { Timber.tag("ListenTogether").w(it, "Profile sync failed") }
                .getOrNull()
                ?: return Outcome(Status.FAILED, avatarField)

        val (code, json) = result
        val error = json?.optString("error")?.takeIf { it.isNotEmpty() }
        return when {
            code in 200..299 -> {
                val avatarUrl =
                    RoomAvatar.sanitizedAvatarPath(json?.optString("avatar_url")).orEmpty()
                val avatarKind = json?.optString("avatar_kind")?.trim()?.take(32).orEmpty()
                val avatarHash =
                    json?.optString("avatar_hash")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: avatarUrl.substringAfterLast('/').removeSuffix(".jpg")
                val expiresAt =
                    parseExpiresAt(json?.opt("avatar_expires_at"))
                        .takeIf { it > 0L }
                        ?: (System.currentTimeMillis() + AVATAR_TTL_MS)
                LocalProfile.saveServerSync(
                    context = context,
                    avatarHash = avatarHash,
                    avatarUrl = avatarUrl,
                    avatarKind = avatarKind,
                    avatarExpiresAt = expiresAt,
                    avatarContentHash = contentHash,
                    syncedDisplayName = name,
                )
                Timber.tag("ListenTogether").d("Server profile synced")
                Outcome(Status.SYNCED, null)
            }

            code == 422 || error == "nsfw_explicit" -> {
                // Only the server copy is refused. The local photo
                // stays untouched; rooms show the logo, never the
                // data-URL fallback for this photo.
                if (contentHash.isNotEmpty()) {
                    LocalProfile.markAvatarRejected(context, contentHash)
                }
                Outcome(Status.EXPLICIT_REJECTED, RoomAvatar.DEFAULT_AVATAR_MARKER)
            }

            code == 409 || error == "nsfw_suggestive_warning" -> {
                if (contentHash.isNotEmpty()) {
                    LocalProfile.markAvatarSuggestive(context, contentHash)
                }
                Outcome(Status.SUGGESTIVE_WARNING, RoomAvatar.DEFAULT_AVATAR_MARKER)
            }

            else -> {
                Timber
                    .tag("ListenTogether")
                    .w("Profile sync rejected: HTTP $code ${error.orEmpty()}")
                Outcome(Status.FAILED, avatarField)
            }
        }
    }

    /**
     * Deletes this phone's profile from the server and marks the
     * local profile as needing a fresh sync next time. The local
     * name, bio, photo, and pins stay. True when the server
     * profile is gone (including "already gone"); false when the
     * request could not be completed, so the UI can say so
     * honestly instead of claiming deletion.
     */
    fun deleteServerProfile(
        context: Context,
        baseUrl: String,
    ): Boolean {
        if (!LocalProfile.hasPrivacyConsent(context)) return false
        val userId = LocalProfile.userId(context)
        if (userId.isEmpty()) return false
        val base = ListenTogetherServers.normalizeServerUrl(baseUrl)
        val code =
            runCatching {
                val request =
                    Request
                        .Builder()
                        .url("$base/profile/$userId")
                        .header("User-Agent", context.packageName)
                        .delete()
                        .build()
                httpClient.newCall(request).execute().use { it.code }
            }.onFailure { Timber.tag("ListenTogether").w(it, "Server profile delete failed") }
                .getOrNull()
                ?: return false
        val deleted = code in 200..299 || code == 404
        if (deleted) {
            LocalProfile.markServerProfileDeleted(context)
        }
        return deleted
    }

    /**
     * True when the server already holds exactly this name+photo
     * and the photo copy has not expired, so uploading again would
     * only waste the server-side cache friends are served from.
     */
    private fun isFresh(
        existing: LocalProfile.Profile?,
        contentHash: String,
        displayName: String,
    ): Boolean {
        if (existing == null || existing.serverNeedsSync) return false
        if (contentHash.isEmpty() || existing.avatarContentHash != contentHash) return false
        if (existing.syncedDisplayName != displayName) return false
        if (existing.rejectedContentHash == contentHash) return false
        if (existing.suggestiveContentHash == contentHash) return false
        val now = System.currentTimeMillis()
        val expiresAt =
            existing.avatarExpiresAt.takeIf { it > 0L }
                ?: existing.lastSyncedAt.takeIf { it > 0L }?.plus(AVATAR_TTL_MS)
                ?: return false
        return expiresAt > now
    }

    /**
     * Parses `avatar_expires_at` in whichever shape the Worker
     * sends: epoch milliseconds, epoch seconds, a numeric string,
     * or an ISO-8601 instant. 0 when absent/unparseable (the
     * caller then assumes the 7-day TTL from now).
     */
    private fun parseExpiresAt(raw: Any?): Long =
        when (raw) {
            is Number -> epochToMillis(raw.toLong())
            is String -> {
                val trimmed = raw.trim()
                trimmed.toLongOrNull()?.let { epochToMillis(it) }
                    ?: runCatching { Instant.parse(trimmed).toEpochMilli() }.getOrNull()
                    ?: runCatching {
                        OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
                    }.getOrNull()
                    ?: 0L
            }

            else -> 0L
        }

    private fun epochToMillis(value: Long): Long =
        when {
            value <= 0L -> 0L
            // Seconds since epoch are ~1.7e9, milliseconds ~1.7e12.
            value < 100_000_000_000L -> value * 1000L
            else -> value
        }
}
