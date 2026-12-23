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
 * Identity is split three ways: the user id and the owner secret
 * stay on this phone (the secret travels only as the
 * `X-Owner-Secret` header to the server, which stores its hash),
 * while rooms only ever see the server-issued `public_id` and the
 * `avatar_url` built from it. Knowing a participant's public id or
 * avatar link gives no control over their profile.
 *
 * Worker contract:
 * - `PUT /profile {user_id, display_name, avatar}` with the
 *   `X-Owner-Secret` header, where `avatar` is a small JPEG data
 *   URL, the exact `pagaska-logo` marker, or null. Success is
 *   `200 {public_id, avatar_url, avatar_kind, avatar_expires_at,
 *   nsfw{verdict, checked}}`. A photo the server check rejects is
 *   `422 {error:"nsfw_explicit"|"nsfw_suggestive"}` — suggestive is
 *   refused outright, there is no confirmation that lets it
 *   through. A photo that could not be checked at all is
 *   `503 {error:"nsfw_unavailable"}` (fail-closed): it is not
 *   stored and must not appear in a room until a check succeeds.
 * - `DELETE /profile/{user_id}` (same header) removes the server
 *   profile.
 * - Rooms carry `user_id` + `X-Owner-Secret` (host/guest headers)
 *   and the server broadcasts each participant's `public_id`,
 *   `avatar_url`, and `avatar_kind`; peers fetch
 *   `GET /avatars/{public_id}/{hash}.jpg` (see RoomAvatar).
 *
 * Consent gate: nothing here runs before the user agrees to the
 * Privacy & Policy ([LocalProfile.hasPrivacyConsent]). Before
 * consent no anonymous id is created or sent and no name or photo
 * leaves the phone; Listen Together itself is also off (enforced
 * in ListenTogetherClient).
 *
 * Freshness: the last sync's public id, avatar hash/URL/kind/
 * expiry, checked verdict, the local photo content hash, and the
 * synced display name are kept in `profile.json`. An unchanged
 * profile whose server photo has not expired (7 days) and whose
 * photo check actually ran is not uploaded again. A changed
 * name/photo, an expired or never-checked photo, a deleted server
 * profile, or a fresh consent uploads again.
 *
 * Photo checking happens on the server only. There is
 * deliberately no on-device NSFW model: the available models are
 * roughly 9–22 MB with licensing/size terms that do not fit this
 * app's ~22 MB APK. A rejected or unchecked photo stays on this
 * phone exactly as it was — only the server copy is refused, and
 * rooms then show the Pagaska logo. There is deliberately no
 * data-URL room fallback anymore: an unchecked photo must never
 * reach a room, whatever the sync failure was.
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

        /** Server refused the photo as suggestive (422). No confirmation lets it through. */
        SUGGESTIVE_WARNING,

        /** Photo could not be checked (503); fail-closed, rooms show the logo. */
        UNCHECKED,

        /** Network/server failure; the profile may be stale. */
        FAILED,
    }

    /**
     * Sync result plus what a room should carry as its legacy
     * `avatar` field: null when the server profile already covers
     * this phone (rooms use the public id + avatar_url), or the
     * logo marker whenever the photo must not be shown — rejected,
     * unchecked, or sync failed. Never a data URL: an unchecked
     * photo must not reach a room. [nsfwChecked]/[nsfwVerdict]
     * carry the server check result so the UI can show it honestly
     * instead of leaving a silent pass indistinguishable from a
     * checked one.
     */
    data class Outcome(
        val status: Status,
        val roomAvatarField: String?,
        val nsfwChecked: Boolean = false,
        val nsfwVerdict: String = "",
        val publicId: String = "",
    )

    /**
     * Syncs the current display name and photo to the server at
     * [baseUrl], unless already fresh and checked. [displayName]
     * is the name rooms show (profile name or the RYVN starting
     * name), capped at the server username limit.
     * A suggestive photo is refused outright; there is no
     * confirmation that lets it through.
     */
    fun sync(
        context: Context,
        baseUrl: String,
        displayName: String,
    ): Outcome {
        if (!LocalProfile.hasPrivacyConsent(context)) {
            // Nothing is created or sent before consent.
            return Outcome(Status.NOT_CONSENTED, RoomAvatar.DEFAULT_AVATAR_MARKER)
        }
        val userId = LocalProfile.userId(context)
        val ownerSecret = LocalProfile.ownerSecret(context)
        if (userId.isEmpty() || ownerSecret.isEmpty()) {
            return Outcome(Status.FAILED, RoomAvatar.DEFAULT_AVATAR_MARKER)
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

        // The same rejected photo is not uploaded again on every
        // room join; a different photo (different hash) or deleting
        // the server profile re-opens it. The local photo itself is
        // never touched — rooms just show the logo.
        if (hasCustomPhoto && contentHash.isNotEmpty()) {
            if (existing?.rejectedContentHash == contentHash) {
                return Outcome(
                    Status.EXPLICIT_REJECTED,
                    RoomAvatar.DEFAULT_AVATAR_MARKER,
                    nsfwChecked = true,
                    nsfwVerdict = "explicit",
                    publicId = existing.publicId,
                )
            }
            if (existing?.suggestiveContentHash == contentHash) {
                return Outcome(
                    Status.SUGGESTIVE_WARNING,
                    RoomAvatar.DEFAULT_AVATAR_MARKER,
                    nsfwChecked = true,
                    nsfwVerdict = "suggestive",
                    publicId = existing.publicId,
                )
            }
        }

        if (isFresh(existing, contentHash, name, hasCustomPhoto)) {
            return Outcome(
                Status.ALREADY_FRESH,
                null,
                nsfwChecked = existing?.nsfwChecked ?: false,
                nsfwVerdict = existing?.nsfwVerdict.orEmpty(),
                publicId = existing?.publicId.orEmpty(),
            )
        }

        val avatarField = RoomAvatar.encodeOwnAvatar(context)
        val base = ListenTogetherServers.normalizeServerUrl(baseUrl)
        val result =
            putProfile(context, base, userId, ownerSecret, name, avatarField)
                ?: return Outcome(Status.FAILED, RoomAvatar.DEFAULT_AVATAR_MARKER)

        val (code, json) = result
        val error = json?.optString("error")?.takeIf { it.isNotEmpty() }
        val nsfw = json?.optJSONObject("nsfw")
        val nsfwChecked = nsfw?.optBoolean("checked") ?: false
        val nsfwVerdict = nsfw?.optString("verdict")?.trim()?.take(32).orEmpty()
        return when {
            code in 200..299 -> {
                val avatarUrl =
                    RoomAvatar.sanitizedAvatarPath(json?.optString("avatar_url")).orEmpty()
                val avatarKind = json?.optString("avatar_kind")?.trim()?.take(32).orEmpty()
                val publicId = json?.optString("public_id")?.trim()?.take(64).orEmpty()
                val avatarHash =
                    json?.optString("avatar_hash")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: avatarUrl.substringAfterLast('/').removeSuffix(".jpg")
                val expiresAt =
                    parseExpiresAt(json?.opt("avatar_expires_at"))
                        .takeIf { it > 0L }
                        ?: (System.currentTimeMillis() + AVATAR_TTL_MS)
                // A custom photo only counts as synced when the
                // server says the check ran; anything else is
                // treated as unchecked and rooms show the logo.
                val checked = !hasCustomPhoto || nsfwChecked
                LocalProfile.saveServerSync(
                    context = context,
                    avatarHash = avatarHash,
                    avatarUrl = avatarUrl,
                    avatarKind = avatarKind,
                    avatarExpiresAt = expiresAt,
                    avatarContentHash = contentHash,
                    syncedDisplayName = name,
                    publicId = publicId,
                    nsfwChecked = checked,
                    nsfwVerdict = nsfwVerdict.ifEmpty { if (hasCustomPhoto) "safe" else "logo" },
                )
                Timber.tag("ListenTogether").d("Server profile synced")
                if (checked) {
                    Outcome(Status.SYNCED, null, true, nsfwVerdict, publicId)
                } else {
                    Outcome(
                        Status.UNCHECKED,
                        RoomAvatar.DEFAULT_AVATAR_MARKER,
                        nsfwChecked = false,
                        nsfwVerdict = "unchecked",
                        publicId = publicId,
                    )
                }
            }

            error == "nsfw_explicit" || error == "nsfw_suggestive" -> {
                // Only the server copy is refused. The local photo
                // stays untouched; make sure no earlier (possibly
                // never-checked) copy of it stays in rooms either
                // by clearing the server photo to the logo.
                val suggestive = error == "nsfw_suggestive"
                if (contentHash.isNotEmpty()) {
                    if (suggestive) {
                        LocalProfile.markAvatarSuggestive(context, contentHash)
                    } else {
                        LocalProfile.markAvatarRejected(context, contentHash)
                    }
                }
                clearServerPhoto(context, base, userId, ownerSecret, name, contentHash)
                if (contentHash.isNotEmpty()) {
                    if (suggestive) {
                        LocalProfile.markAvatarSuggestive(context, contentHash)
                    } else {
                        LocalProfile.markAvatarRejected(context, contentHash)
                    }
                }
                Outcome(
                    if (suggestive) Status.SUGGESTIVE_WARNING else Status.EXPLICIT_REJECTED,
                    RoomAvatar.DEFAULT_AVATAR_MARKER,
                    nsfwChecked = true,
                    nsfwVerdict = if (suggestive) "suggestive" else "explicit",
                    publicId = LocalProfile.load(context)?.publicId.orEmpty(),
                )
            }

            error == "nsfw_unavailable" -> {
                // Fail-closed: not stored, not shown in rooms until
                // a check succeeds. If the server still holds this
                // same photo from before checks were enforced,
                // clear it to the logo as well.
                if (existing != null && !existing.nsfwChecked &&
                    existing.avatarContentHash == contentHash &&
                    existing.avatarUrl.isNotEmpty()
                ) {
                    clearServerPhoto(context, base, userId, ownerSecret, name, contentHash)
                }
                Outcome(
                    Status.UNCHECKED,
                    RoomAvatar.DEFAULT_AVATAR_MARKER,
                    nsfwChecked = false,
                    nsfwVerdict = "unchecked",
                    publicId = existing?.publicId.orEmpty(),
                )
            }

            else -> {
                Timber
                    .tag("ListenTogether")
                    .w("Profile sync rejected: HTTP $code ${error.orEmpty()}")
                Outcome(Status.FAILED, RoomAvatar.DEFAULT_AVATAR_MARKER)
            }
        }
    }

    /** One PUT /profile; null on network failure. */
    private fun putProfile(
        context: Context,
        base: String,
        userId: String,
        ownerSecret: String,
        name: String,
        avatarField: String?,
    ): Pair<Int, JSONObject?>? =
        runCatching {
            val body =
                JSONObject()
                    .put("user_id", userId)
                    .put("display_name", name)
                    .put("avatar", avatarField ?: JSONObject.NULL)
                    .toString()
                    .toRequestBody("application/json".toMediaType())
            val request =
                Request
                    .Builder()
                    .url("$base/profile")
                    .header("User-Agent", context.packageName)
                    .header("X-Owner-Secret", ownerSecret)
                    .put(body)
                    .build()
            httpClient.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val json = runCatching { JSONObject(text) }.getOrNull()
                response.code to json
            }
        }.onFailure { Timber.tag("ListenTogether").w(it, "Profile sync failed") }
            .getOrNull()

    /**
     * Replaces the server photo with the logo marker (name kept),
     * so a rejected or never-checked photo cannot stay visible in
     * rooms through an older server copy. Best-effort.
     */
    private fun clearServerPhoto(
        context: Context,
        base: String,
        userId: String,
        ownerSecret: String,
        name: String,
        contentHash: String,
    ) {
        val (code, json) =
            putProfile(
                context,
                base,
                userId,
                ownerSecret,
                name,
                RoomAvatar.DEFAULT_AVATAR_MARKER,
            ) ?: return
        if (code !in 200..299) return
        LocalProfile.saveServerSync(
            context = context,
            avatarHash = "",
            avatarUrl = "",
            avatarKind = "logo",
            avatarExpiresAt =
                parseExpiresAt(json?.opt("avatar_expires_at"))
                    .takeIf { it > 0L }
                    ?: (System.currentTimeMillis() + AVATAR_TTL_MS),
            avatarContentHash = contentHash,
            syncedDisplayName = name,
            publicId = json?.optString("public_id")?.trim()?.take(64).orEmpty(),
            nsfwChecked = false,
            nsfwVerdict = "logo",
        )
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
        val ownerSecret = LocalProfile.ownerSecret(context)
        if (userId.isEmpty() || ownerSecret.isEmpty()) return false
        val base = ListenTogetherServers.normalizeServerUrl(baseUrl)
        val code =
            runCatching {
                val request =
                    Request
                        .Builder()
                        .url("$base/profile/$userId")
                        .header("User-Agent", context.packageName)
                        .header("X-Owner-Secret", ownerSecret)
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
        hasCustomPhoto: Boolean,
    ): Boolean {
        if (existing == null || existing.serverNeedsSync) return false
        // A custom photo synced before checks were enforced (or by a
        // fail-open server) must sync again so the check actually runs.
        if (hasCustomPhoto && !existing.nsfwChecked) return false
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
