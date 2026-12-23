/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.profile

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.security.SecureRandom
import java.util.UUID

/**
 * The local Pagaska profile: a display name, a short bio, a photo, and
 * three pinned favorite songs, stored in the app's private storage
 * (`filesDir/profile.json` plus `filesDir/profile_photo.jpg`).
 *
 * This is deliberately not an account. There is no login and no
 * Google account. The bio, pinned favorites, and listening stats
 * never leave the phone. The one exception is Listen Together: the
 * display name and a small (at most 128px) copy of the photo are
 * stored on the Pagaska server under an anonymous random [userId]
 * so people in a room can see them; the server photo copy expires
 * after 7 days and is uploaded again when needed (see ServerProfile
 * in the listentogether package). None of that happens before the
 * user agrees to the Privacy & Policy shown on first open: before
 * consent no anonymous id is created or sent, nothing is synced,
 * and Listen Together stays off, while the whole local app (and a
 * local-only profile) keeps working. The user can agree later in
 * My Profile, and can delete the server profile there at any time.
 * A policy version bump asks for consent again before any further
 * server sync. Without a custom photo, the
 * server profile carries only the default-logo marker and rooms
 * render their own bundled Pagaska logo; the logo image itself
 * never leaves the phone. The name also exists so Pagaska can
 * greet its owner personally — in the Recap and in the
 * listening-memory notification ("Hi Vex, …"); the bio and photo
 * are shown on the My Profile page. Leaving everything empty is
 * fully supported: every greeting falls back to the plain text and
 * the avatar falls back to the default Pagaska logo.
 *
 * File shape:
 * `{"name":"Vex","bio":"…","pinnedSongs":["<songId>",…],"defaultName":"RYVN#4821","userId":"<uuid>","avatarHash":"…","avatarUrl":"/avatars/<uuid>/<hash>.jpg","avatarKind":"custom","avatarExpiresAt":…,"avatarContentHash":"…","syncedDisplayName":"Vex","lastSyncedAt":…,"serverNeedsSync":false,"rejectedContentHash":"…","suggestiveContentHash":"…","createdAt":…,"updatedAt":…}`.
 * Keys were added over time, so reading is backward compatible: an
 * old file without a key simply reads as that field's empty value,
 * and the photo file's existence is its own marker (no key in the
 * JSON). The default name is the stable `RYVN#xxxx` participant
 * name Listen Together shows while no profile name is set (see
 * [participantName]); it is only a starting display name the user
 * can replace, never the identity — the identity is [userId], a
 * random UUID made once and kept across name/photo/bio/pin edits.
 * The avatar sync fields remember what the server already holds
 * (hash, URL path, kind, expiry, and a local content hash of the
 * photo) so an unchanged, unexpired photo is not uploaded again.
 * Pinned favorites are up to [MAX_PINNED_SONGS] song ids shown on
 * the My Profile page; only the ids are stored here, the songs
 * themselves stay in the local library database. Editing or
 * clearing the name/bio never touches the pins, the default name,
 * or the user id, and the other way round. Writes go through a
 * temp file + rename so a crash mid-write can never leave a
 * half-written profile behind, and any unreadable or corrupt file
 * simply reads as "no profile yet" instead of crashing.
 */
object LocalProfile {
    private const val FILE_NAME = "profile.json"
    private const val PHOTO_FILE_NAME = "profile_photo.jpg"
    private const val KEY_NAME = "name"
    private const val KEY_BIO = "bio"
    private const val KEY_PINNED_SONGS = "pinnedSongs"
    private const val KEY_DEFAULT_NAME = "defaultName"
    private const val KEY_USER_ID = "userId"
    private const val KEY_OWNER_SECRET = "ownerSecret"
    private const val KEY_PUBLIC_ID = "publicId"
    private const val KEY_NSFW_CHECKED = "nsfwChecked"
    private const val KEY_NSFW_VERDICT = "nsfwVerdict"
    private const val KEY_AVATAR_HASH = "avatarHash"
    private const val KEY_AVATAR_URL = "avatarUrl"
    private const val KEY_AVATAR_KIND = "avatarKind"
    private const val KEY_AVATAR_EXPIRES_AT = "avatarExpiresAt"
    private const val KEY_AVATAR_CONTENT_HASH = "avatarContentHash"
    private const val KEY_SYNCED_DISPLAY_NAME = "syncedDisplayName"
    private const val KEY_LAST_SYNCED_AT = "lastSyncedAt"
    private const val KEY_SERVER_NEEDS_SYNC = "serverNeedsSync"
    private const val KEY_REJECTED_CONTENT_HASH = "rejectedContentHash"
    private const val KEY_SUGGESTIVE_CONTENT_HASH = "suggestiveContentHash"
    private const val KEY_PRIVACY_CONSENT_VERSION = "privacyConsentVersion"
    private const val KEY_PRIVACY_CONSENT_AT = "privacyConsentAt"
    private const val KEY_PRIVACY_PROMPT_VERSION = "privacyPromptVersion"
    private const val KEY_CREATED_AT = "createdAt"
    private const val KEY_UPDATED_AT = "updatedAt"

    /** Serializes read-modify-write cycles so sync state cannot race edits. */
    private val lock = Any()

    /** Long enough for a nickname, short enough for a notification title. */
    const val MAX_NAME_LENGTH = 30

    /** A short one-or-two-line bio, like other profile pages. */
    const val MAX_BIO_LENGTH = 160

    /** Pinned favorite slots on the profile page, like spotif's three. */
    const val MAX_PINNED_SONGS = 3

    /** The Listen Together server caps usernames at 24 characters. */
    const val MAX_PARTICIPANT_NAME_LENGTH = 24

    /**
     * Current Privacy & Policy version. Bumping this asks every user
     * to agree again (first-open popup) before profile sync or
     * Listen Together can use the server again; local use and local
     * profile data are never affected.
     */
    const val PRIVACY_POLICY_VERSION = 1

    data class Profile(
        val name: String,
        val bio: String,
        val pinnedSongIds: List<String> = emptyList(),
        val defaultName: String = "",
        /** Anonymous random UUID identity for the server profile; "" until made. Never broadcast. */
        val userId: String = "",
        /** Owner secret proving this phone owns [userId]; "" until made. Never broadcast. */
        val ownerSecret: String = "",
        /** Server-issued public id rooms may see; "" until first sync. */
        val publicId: String = "",
        /** True when the server photo check actually ran for the synced photo. */
        val nsfwChecked: Boolean = false,
        /** Last server photo verdict: safe/explicit/suggestive/unchecked/logo. */
        val nsfwVerdict: String = "",
        /** Hash segment of the server avatar URL, "" when none/logo. */
        val avatarHash: String = "",
        /** Server avatar path (`/avatars/<userId>/<hash>.jpg`), "" when none. */
        val avatarUrl: String = "",
        /** Server avatar kind (`custom`, logo marker kind, …), "" when unknown. */
        val avatarKind: String = "",
        /** When the server photo copy expires (epoch ms), 0 when unknown. */
        val avatarExpiresAt: Long = 0L,
        /** Local content hash of the photo last synced to the server. */
        val avatarContentHash: String = "",
        /** Display name last synced to the server. */
        val syncedDisplayName: String = "",
        /** Last successful server sync (epoch ms), 0 when never. */
        val lastSyncedAt: Long = 0L,
        /** True after the server profile was deleted: sync again next time. */
        val serverNeedsSync: Boolean = false,
        /** Content hash of a photo the server rejected as explicit. */
        val rejectedContentHash: String = "",
        /** Content hash of a photo waiting on a suggestive confirmation. */
        val suggestiveContentHash: String = "",
        /** Privacy & Policy version the user agreed to, 0 when never. */
        val privacyConsentVersion: Int = 0,
        /** When consent was given (epoch ms), 0 when never. */
        val privacyConsentAt: Long = 0L,
        /** Policy version the first-open popup was last answered for. */
        val privacyPromptVersion: Int = 0,
        val createdAt: Long,
        val updatedAt: Long,
    )

    /** Trims, collapses inner whitespace, and caps the length. */
    fun sanitize(raw: String): String =
        raw
            .trim()
            .replace(Regex("\\s+"), " ")
            .take(MAX_NAME_LENGTH)
            .trim()

    /**
     * Trims the bio and caps its length. Line breaks the user typed are
     * kept (a bio may be two short lines), but runs of blank lines are
     * collapsed so the header sticker cannot be pushed apart.
     */
    fun sanitizeBio(raw: String): String =
        raw
            .replace("\r\n", "\n")
            .trim()
            .replace(Regex("\n{3,}"), "\n\n")
            .take(MAX_BIO_LENGTH)
            .trim()

    /**
     * The saved profile, or null when never set / empty / unreadable.
     * A profile with only a bio (no name) still counts as a profile;
     * greetings use [nameOrNull] and fall back to the plain text.
     */
    fun load(context: Context): Profile? {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.isFile) return null
        return runCatching {
            val json = JSONObject(file.readText())
            // optString defaults to "" for a missing key, which is what
            // makes name-only files from before the bio readable as-is.
            val name = sanitize(json.optString(KEY_NAME))
            val bio = sanitizeBio(json.optString(KEY_BIO))
            val pinnedSongIds = parsePinnedSongIds(json.optJSONArray(KEY_PINNED_SONGS))
            val defaultName = sanitizeDefaultName(json.optString(KEY_DEFAULT_NAME))
            val userId = sanitizeUserId(json.optString(KEY_USER_ID))
            if (
                name.isEmpty() && bio.isEmpty() && pinnedSongIds.isEmpty() &&
                defaultName.isEmpty() && userId.isEmpty() &&
                json.optInt(KEY_PRIVACY_CONSENT_VERSION) <= 0 &&
                json.optInt(KEY_PRIVACY_PROMPT_VERSION) <= 0
            ) {
                null
            } else {
                Profile(
                    name = name,
                    bio = bio,
                    pinnedSongIds = pinnedSongIds,
                    defaultName = defaultName,
                    userId = userId,
                    ownerSecret = sanitizeOwnerSecret(json.optString(KEY_OWNER_SECRET)),
                    publicId = sanitizeUserId(json.optString(KEY_PUBLIC_ID)),
                    nsfwChecked = json.optBoolean(KEY_NSFW_CHECKED),
                    nsfwVerdict = json.optString(KEY_NSFW_VERDICT).trim().take(32),
                    avatarHash = json.optString(KEY_AVATAR_HASH).trim().take(128),
                    avatarUrl = json.optString(KEY_AVATAR_URL).trim().take(512),
                    avatarKind = json.optString(KEY_AVATAR_KIND).trim().take(32),
                    avatarExpiresAt = json.optLong(KEY_AVATAR_EXPIRES_AT),
                    avatarContentHash = json.optString(KEY_AVATAR_CONTENT_HASH).trim().take(128),
                    syncedDisplayName = sanitize(json.optString(KEY_SYNCED_DISPLAY_NAME)),
                    lastSyncedAt = json.optLong(KEY_LAST_SYNCED_AT),
                    serverNeedsSync = json.optBoolean(KEY_SERVER_NEEDS_SYNC),
                    rejectedContentHash = json.optString(KEY_REJECTED_CONTENT_HASH).trim().take(128),
                    suggestiveContentHash =
                        json.optString(KEY_SUGGESTIVE_CONTENT_HASH).trim().take(128),
                    privacyConsentVersion = json.optInt(KEY_PRIVACY_CONSENT_VERSION),
                    privacyConsentAt = json.optLong(KEY_PRIVACY_CONSENT_AT),
                    privacyPromptVersion = json.optInt(KEY_PRIVACY_PROMPT_VERSION),
                    createdAt = json.optLong(KEY_CREATED_AT),
                    updatedAt = json.optLong(KEY_UPDATED_AT),
                )
            }
        }.onFailure { Timber.tag("Profile").w(it, "Could not read local profile") }
            .getOrNull()
    }

    /** Just the display name, or null when the user never set one. */
    fun nameOrNull(context: Context): String? = load(context)?.name?.takeIf { it.isNotEmpty() }

    /** Only a well-formed `RYVN#xxxx` default name is ever kept. */
    private fun sanitizeDefaultName(raw: String): String =
        raw.trim().takeIf { it.matches(Regex("RYVN#\\d{4}")) }.orEmpty()

    /**
     * The stable `RYVN#xxxx` default name, created and stored on first
     * use and then reused forever (four random digits, made once).
     * Name, bio, and pins already on file are preserved. If the write
     * fails the generated name is still returned for this session; it
     * will simply be generated again next time.
     */
    fun defaultName(context: Context): String {
        val existing = load(context)
        existing?.defaultName?.takeIf { it.isNotEmpty() }?.let { return it }
        val generated = "RYVN#" + (1000..9999).random()
        write(
            context,
            existing = existing,
            name = existing?.name.orEmpty(),
            bio = existing?.bio.orEmpty(),
            pinnedSongIds = existing?.pinnedSongIds.orEmpty(),
            defaultName = generated,
        )
        return generated
    }

    /**
     * The name this phone shows in a Listen Together room: the local
     * profile name when one is set, otherwise the stable
     * [defaultName]. Capped at the server's username limit, so a
     * 30-character profile name is shortened for the room only and
     * never changed on the profile itself.
     */
    fun participantName(context: Context): String =
        (nameOrNull(context) ?: defaultName(context))
            .take(MAX_PARTICIPANT_NAME_LENGTH)
            .trim()

    /** Only a well-formed UUID is ever kept as the anonymous identity. */
    private fun sanitizeUserId(raw: String): String =
        raw.trim().takeIf { runCatching { UUID.fromString(it) }.isSuccess }.orEmpty()

    /**
     * True only when the user agreed to the current Privacy &
     * Policy version. Before that, no anonymous id is created or
     * sent, no profile sync happens, and Listen Together (which
     * runs on the Pagaska server) stays off; everything local,
     * including a local-only profile, works as usual.
     */
    fun hasPrivacyConsent(context: Context): Boolean =
        (load(context)?.privacyConsentVersion ?: 0) >= PRIVACY_POLICY_VERSION

    /**
     * True when the first-open Privacy & Policy popup still has to
     * be shown: the user has not answered it for the current policy
     * version yet. Existing users with a local profile see it once
     * after updating; their local data is kept whatever they pick.
     * Declining ("use local only") answers the popup for this
     * version — it does not nag on every open — and consent can
     * still be given later in My Profile.
     */
    fun needsPrivacyPrompt(context: Context): Boolean {
        val profile = load(context)
        if ((profile?.privacyConsentVersion ?: 0) >= PRIVACY_POLICY_VERSION) return false
        return (profile?.privacyPromptVersion ?: 0) < PRIVACY_POLICY_VERSION
    }

    /**
     * Records consent to the current Privacy & Policy version, and
     * only then creates the anonymous [userId] (once) that the
     * server profile is stored under. Returns the user id, or ""
     * when the write failed. Local name/bio/photo/pins are kept
     * exactly as they are; syncing them to the server is the
     * caller's next step (see ServerProfile).
     */
    fun grantPrivacyConsent(context: Context): String =
        synchronized(lock) {
            val existing = load(context)
            // Legacy identity (user id but no owner secret): that id was
            // broadcast to rooms by older versions, so it can no longer
            // prove ownership. Rotate to a fresh id + secret; the old
            // server mapping is abandoned and expires on the server.
            val legacy = existing != null && existing.userId.isNotEmpty() && existing.ownerSecret.isEmpty()
            val id =
                if (legacy) {
                    UUID.randomUUID().toString()
                } else {
                    existing?.userId?.takeIf { it.isNotEmpty() }
                        ?: UUID.randomUUID().toString()
                }
            val secret =
                if (legacy) newOwnerSecret()
                else existing?.ownerSecret?.takeIf { it.isNotEmpty() } ?: newOwnerSecret()
            write(
                context,
                existing = existing,
                name = existing?.name.orEmpty(),
                bio = existing?.bio.orEmpty(),
                pinnedSongIds = existing?.pinnedSongIds.orEmpty(),
                defaultName = existing?.defaultName.orEmpty(),
                userId = id,
                ownerSecret = secret,
                publicId = if (legacy) "" else existing?.publicId.orEmpty(),
                avatarHash = if (legacy) "" else existing?.avatarHash.orEmpty(),
                avatarUrl = if (legacy) "" else existing?.avatarUrl.orEmpty(),
                avatarKind = if (legacy) "" else existing?.avatarKind.orEmpty(),
                avatarExpiresAt = if (legacy) 0L else existing?.avatarExpiresAt ?: 0L,
                avatarContentHash = if (legacy) "" else existing?.avatarContentHash.orEmpty(),
                syncedDisplayName = if (legacy) "" else existing?.syncedDisplayName.orEmpty(),
                nsfwChecked = if (legacy) false else existing?.nsfwChecked ?: false,
                nsfwVerdict = if (legacy) "" else existing?.nsfwVerdict.orEmpty(),
                privacyConsentVersion = PRIVACY_POLICY_VERSION,
                privacyConsentAt = System.currentTimeMillis(),
                privacyPromptVersion = PRIVACY_POLICY_VERSION,
                // Anything synced under an older policy version (or
                // deleted since) must sync again under this consent.
                serverNeedsSync = true,
            )
            id
        }

    /**
     * Records that the user answered the first-open popup by
     * choosing local-only use for the current policy version. No
     * anonymous id is created, nothing is sent anywhere, and local
     * profile data is untouched. Consent can still be given later
     * in My Profile (see [grantPrivacyConsent]).
     */
    fun declinePrivacyPrompt(context: Context) {
        synchronized(lock) {
            val existing = load(context)
            write(
                context,
                existing = existing,
                name = existing?.name.orEmpty(),
                bio = existing?.bio.orEmpty(),
                pinnedSongIds = existing?.pinnedSongIds.orEmpty(),
                defaultName = existing?.defaultName.orEmpty(),
                privacyPromptVersion = PRIVACY_POLICY_VERSION,
            )
        }
    }

    /**
     * The anonymous identity of this phone's server profile: a
     * random UUID made once — only after Privacy & Policy consent
     * (see [grantPrivacyConsent]) — stored in `profile.json`, and
     * kept across name, photo, bio, and pin edits. It is not an
     * account and is not tied to any login; it only tells the
     * Pagaska server which stored name/photo copy is this phone's.
     * The `RYVN#xxxx` name is just the starting display name, never
     * this identity. Before consent this returns "" and creates
     * nothing.
     */
    fun userId(context: Context): String =
        synchronized(lock) {
            val existing = load(context)
            if ((existing?.privacyConsentVersion ?: 0) < PRIVACY_POLICY_VERSION) {
                return@synchronized ""
            }
            if (existing != null && existing.userId.isNotEmpty() && existing.ownerSecret.isNotEmpty()) {
                return@synchronized existing.userId
            }
            // No id yet, or a legacy id without an owner secret (broadcast
            // by older versions, so it proves nothing): mint a fresh pair
            // and forget the old server mapping's sync state.
            val generated = UUID.randomUUID().toString()
            write(
                context,
                existing = existing,
                name = existing?.name.orEmpty(),
                bio = existing?.bio.orEmpty(),
                pinnedSongIds = existing?.pinnedSongIds.orEmpty(),
                defaultName = existing?.defaultName.orEmpty(),
                userId = generated,
                ownerSecret = newOwnerSecret(),
                publicId = "",
                avatarHash = "",
                avatarUrl = "",
                avatarKind = "",
                avatarExpiresAt = 0L,
                avatarContentHash = "",
                syncedDisplayName = "",
                serverNeedsSync = true,
                nsfwChecked = false,
                nsfwVerdict = "",
            )
            generated
        }

    /**
     * The owner secret paired with [userId], sent to the server as the
     * `X-Owner-Secret` header so only this phone can update, read, or
     * delete its server profile or attach it to a room. The server
     * stores only its hash. "" before consent; never shown in the UI
     * and never broadcast to a room.
     */
    fun ownerSecret(context: Context): String {
        if (userId(context).isEmpty()) return ""
        return load(context)?.ownerSecret.orEmpty()
    }

    private fun sanitizeOwnerSecret(raw: String): String =
        raw.trim().takeIf { it.matches(Regex("[A-Za-z0-9_-]{32,128}")) }.orEmpty()

    private fun newOwnerSecret(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * Short form of the server-issued public id for display, e.g.
     * `3f9a1c2e…`; "" until the first successful sync. The secret
     * [userId] itself is never displayed.
     */
    fun shortPublicId(context: Context): String =
        load(context)?.publicId?.takeIf { it.isNotEmpty() }?.let { it.take(8) + "…" }.orEmpty()

    /**
     * Revokes Privacy & Policy consent: Listen Together and profile
     * sync turn off, and the anonymous id + owner secret are forgotten
     * so nothing can be re-uploaded behind the user's back. The caller
     * deletes the server profile first (while the secret still
     * exists). Local name, bio, photo, and pins stay untouched, and
     * the popup does not nag again for this policy version; consent
     * can be given again later in My Profile (a fresh identity is
     * minted then).
     */
    fun revokePrivacyConsent(context: Context) {
        synchronized(lock) {
            val existing = load(context) ?: return
            write(
                context,
                existing = existing,
                name = existing.name,
                bio = existing.bio,
                pinnedSongIds = existing.pinnedSongIds,
                defaultName = existing.defaultName,
                userId = "",
                ownerSecret = "",
                publicId = "",
                avatarHash = "",
                avatarUrl = "",
                avatarKind = "",
                avatarExpiresAt = 0L,
                avatarContentHash = "",
                syncedDisplayName = "",
                lastSyncedAt = 0L,
                serverNeedsSync = false,
                nsfwChecked = false,
                nsfwVerdict = "",
                privacyConsentVersion = 0,
                privacyConsentAt = 0L,
                privacyPromptVersion = PRIVACY_POLICY_VERSION,
            )
        }
    }

    /**
     * Remembers a successful server sync: what the server holds now
     * (avatar hash/URL/kind/expiry) plus the local content hash and
     * display name it was synced from, so an unchanged, unexpired
     * profile is not uploaded again. Clears the needs-sync flag and
     * any rejected/suggestive markers for the old photo.
     */
    fun saveServerSync(
        context: Context,
        avatarHash: String,
        avatarUrl: String,
        avatarKind: String,
        avatarExpiresAt: Long,
        avatarContentHash: String,
        syncedDisplayName: String,
        publicId: String = "",
        nsfwChecked: Boolean = false,
        nsfwVerdict: String = "",
    ) {
        synchronized(lock) {
            val existing = load(context) ?: return
            write(
                context,
                existing = existing,
                name = existing.name,
                bio = existing.bio,
                pinnedSongIds = existing.pinnedSongIds,
                defaultName = existing.defaultName,
                avatarHash = avatarHash,
                avatarUrl = avatarUrl,
                avatarKind = avatarKind,
                avatarExpiresAt = avatarExpiresAt,
                avatarContentHash = avatarContentHash,
                syncedDisplayName = syncedDisplayName,
                lastSyncedAt = System.currentTimeMillis(),
                serverNeedsSync = false,
                rejectedContentHash = "",
                suggestiveContentHash = "",
                publicId = publicId.ifEmpty { existing.publicId },
                nsfwChecked = nsfwChecked,
                nsfwVerdict = nsfwVerdict,
            )
        }
    }

    /**
     * Forgets everything the server held after the user deleted the
     * server profile, and marks the local profile as needing a fresh
     * sync next time (name/photo change or room create/join). The
     * local name, bio, photo, pins, default name, and [userId] all
     * stay exactly as they are.
     */
    fun markServerProfileDeleted(context: Context) {
        synchronized(lock) {
            val existing = load(context) ?: return
            write(
                context,
                existing = existing,
                name = existing.name,
                bio = existing.bio,
                pinnedSongIds = existing.pinnedSongIds,
                defaultName = existing.defaultName,
                avatarHash = "",
                avatarUrl = "",
                avatarKind = "",
                avatarExpiresAt = 0L,
                avatarContentHash = "",
                syncedDisplayName = "",
                lastSyncedAt = 0L,
                serverNeedsSync = true,
                rejectedContentHash = "",
                suggestiveContentHash = "",
                publicId = "",
                nsfwChecked = false,
                nsfwVerdict = "",
            )
        }
    }

    /**
     * Remembers that the server rejected this exact photo as
     * explicit, so the same photo is not uploaded again on every
     * room join. The photo file on this phone is not touched; only
     * the server copy was refused. Picking a different photo (a
     * different content hash) clears the way automatically.
     */
    fun markAvatarRejected(
        context: Context,
        contentHash: String,
    ) {
        synchronized(lock) {
            val existing = load(context) ?: return
            write(
                context,
                existing = existing,
                name = existing.name,
                bio = existing.bio,
                pinnedSongIds = existing.pinnedSongIds,
                defaultName = existing.defaultName,
                rejectedContentHash = contentHash,
                nsfwChecked = true,
                nsfwVerdict = "explicit",
            )
        }
    }

    /**
     * Remembers that this exact photo is waiting on the user's
     * suggestive-photo confirmation, so it is not re-uploaded (and
     * re-flagged) on every room join before they decide in
     * My Profile. Confirming or picking a different photo clears it.
     */
    fun markAvatarSuggestive(
        context: Context,
        contentHash: String,
    ) {
        synchronized(lock) {
            val existing = load(context) ?: return
            write(
                context,
                existing = existing,
                name = existing.name,
                bio = existing.bio,
                pinnedSongIds = existing.pinnedSongIds,
                defaultName = existing.defaultName,
                suggestiveContentHash = contentHash,
                nsfwChecked = true,
                nsfwVerdict = "suggestive",
            )
        }
    }

    /**
     * Saves [rawName] and [rawBio] (both sanitized). Pinned songs,
     * the default name, the anonymous [userId], and the server sync
     * state are preserved as they are, so clearing the name and bio
     * never resets the identity. When name, bio, pins, default
     * name, and user id are all empty the profile file is deleted,
     * which is the same as never having set one; the photo is a
     * separate file and is not touched here.
     * Returns the stored profile, or null when fully cleared / the
     * write failed. `createdAt` survives edits.
     */
    fun save(
        context: Context,
        rawName: String,
        rawBio: String = "",
    ): Profile? {
        val existing = load(context)
        return write(
            context,
            existing = existing,
            name = sanitize(rawName),
            bio = sanitizeBio(rawBio),
            pinnedSongIds = existing?.pinnedSongIds.orEmpty(),
            defaultName = existing?.defaultName.orEmpty(),
        )
    }

    /**
     * Replaces the pinned favorite song ids (trimmed, de-duplicated,
     * capped at [MAX_PINNED_SONGS], order kept). Name and bio are
     * preserved as they are. Returns the stored profile, or null when
     * everything ended up empty / the write failed.
     */
    fun savePinnedSongs(
        context: Context,
        songIds: List<String>,
    ): Profile? {
        val existing = load(context)
        return write(
            context,
            existing = existing,
            name = existing?.name.orEmpty(),
            bio = existing?.bio.orEmpty(),
            pinnedSongIds = sanitizePinnedSongIds(songIds),
            defaultName = existing?.defaultName.orEmpty(),
        )
    }

    /** Just the pinned favorite song ids, empty when none are pinned. */
    fun pinnedSongIds(context: Context): List<String> = load(context)?.pinnedSongIds.orEmpty()

    private fun sanitizePinnedSongIds(songIds: List<String>): List<String> =
        songIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_PINNED_SONGS)

    private fun parsePinnedSongIds(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val ids = mutableListOf<String>()
        for (index in 0 until array.length()) {
            ids += array.optString(index)
        }
        return sanitizePinnedSongIds(ids)
    }

    /**
     * Writes the profile, preserving every field the caller did not
     * explicitly replace: identity and server sync fields default to
     * [existing]'s values, so a name/bio/pin edit can never wipe
     * them. The file is deleted only when there is truly nothing
     * left to remember (no name, bio, pins, default name, or id).
     */
    private fun write(
        context: Context,
        existing: Profile?,
        name: String,
        bio: String,
        pinnedSongIds: List<String>,
        defaultName: String,
        userId: String = existing?.userId.orEmpty(),
        avatarHash: String = existing?.avatarHash.orEmpty(),
        avatarUrl: String = existing?.avatarUrl.orEmpty(),
        avatarKind: String = existing?.avatarKind.orEmpty(),
        avatarExpiresAt: Long = existing?.avatarExpiresAt ?: 0L,
        avatarContentHash: String = existing?.avatarContentHash.orEmpty(),
        syncedDisplayName: String = existing?.syncedDisplayName.orEmpty(),
        lastSyncedAt: Long = existing?.lastSyncedAt ?: 0L,
        serverNeedsSync: Boolean = existing?.serverNeedsSync ?: false,
        rejectedContentHash: String = existing?.rejectedContentHash.orEmpty(),
        suggestiveContentHash: String = existing?.suggestiveContentHash.orEmpty(),
        ownerSecret: String = existing?.ownerSecret.orEmpty(),
        publicId: String = existing?.publicId.orEmpty(),
        nsfwChecked: Boolean = existing?.nsfwChecked ?: false,
        nsfwVerdict: String = existing?.nsfwVerdict.orEmpty(),
        privacyConsentVersion: Int = existing?.privacyConsentVersion ?: 0,
        privacyConsentAt: Long = existing?.privacyConsentAt ?: 0L,
        privacyPromptVersion: Int = existing?.privacyPromptVersion ?: 0,
    ): Profile? {
        val file = File(context.filesDir, FILE_NAME)
        if (
            name.isEmpty() && bio.isEmpty() && pinnedSongIds.isEmpty() &&
            defaultName.isEmpty() && userId.isEmpty() &&
            privacyConsentVersion <= 0 && privacyPromptVersion <= 0
        ) {
            runCatching { file.delete() }
            return null
        }
        val now = System.currentTimeMillis()
        val keptCreatedAt = existing?.createdAt?.takeIf { it > 0L } ?: now
        val json =
            JSONObject()
                .put(KEY_NAME, name)
                .put(KEY_BIO, bio)
                .put(KEY_PINNED_SONGS, JSONArray(pinnedSongIds))
                .put(KEY_DEFAULT_NAME, defaultName)
                .put(KEY_USER_ID, userId)
                .put(KEY_OWNER_SECRET, ownerSecret)
                .put(KEY_PUBLIC_ID, publicId)
                .put(KEY_NSFW_CHECKED, nsfwChecked)
                .put(KEY_NSFW_VERDICT, nsfwVerdict)
                .put(KEY_AVATAR_HASH, avatarHash)
                .put(KEY_AVATAR_URL, avatarUrl)
                .put(KEY_AVATAR_KIND, avatarKind)
                .put(KEY_AVATAR_EXPIRES_AT, avatarExpiresAt)
                .put(KEY_AVATAR_CONTENT_HASH, avatarContentHash)
                .put(KEY_SYNCED_DISPLAY_NAME, syncedDisplayName)
                .put(KEY_LAST_SYNCED_AT, lastSyncedAt)
                .put(KEY_SERVER_NEEDS_SYNC, serverNeedsSync)
                .put(KEY_REJECTED_CONTENT_HASH, rejectedContentHash)
                .put(KEY_SUGGESTIVE_CONTENT_HASH, suggestiveContentHash)
                .put(KEY_PRIVACY_CONSENT_VERSION, privacyConsentVersion)
                .put(KEY_PRIVACY_CONSENT_AT, privacyConsentAt)
                .put(KEY_PRIVACY_PROMPT_VERSION, privacyPromptVersion)
                .put(KEY_CREATED_AT, keptCreatedAt)
                .put(KEY_UPDATED_AT, now)
        val written =
            runCatching {
                val temp = File(context.filesDir, "$FILE_NAME.tmp")
                temp.writeText(json.toString())
                if (!temp.renameTo(file)) {
                    // Some filesystems refuse rename over an existing file.
                    file.delete()
                    check(temp.renameTo(file)) { "profile rename failed" }
                }
            }.onFailure { Timber.tag("Profile").w(it, "Could not save local profile") }
                .isSuccess
        return if (written) {
            Profile(
                name = name,
                bio = bio,
                pinnedSongIds = pinnedSongIds,
                defaultName = defaultName,
                userId = userId,
                ownerSecret = ownerSecret,
                publicId = publicId,
                nsfwChecked = nsfwChecked,
                nsfwVerdict = nsfwVerdict,
                avatarHash = avatarHash,
                avatarUrl = avatarUrl,
                avatarKind = avatarKind,
                avatarExpiresAt = avatarExpiresAt,
                avatarContentHash = avatarContentHash,
                syncedDisplayName = syncedDisplayName,
                lastSyncedAt = lastSyncedAt,
                serverNeedsSync = serverNeedsSync,
                rejectedContentHash = rejectedContentHash,
                suggestiveContentHash = suggestiveContentHash,
                privacyConsentVersion = privacyConsentVersion,
                privacyConsentAt = privacyConsentAt,
                privacyPromptVersion = privacyPromptVersion,
                createdAt = keptCreatedAt,
                updatedAt = now,
            )
        } else {
            null
        }
    }

    /** Where the profile photo lives; its existence is the marker. */
    fun photoFile(context: Context): File = File(context.filesDir, PHOTO_FILE_NAME)

    fun hasPhoto(context: Context): Boolean =
        photoFile(context).let { it.isFile && it.length() > 0L }

    /** Removes the profile photo; name and bio are not touched. */
    fun deletePhoto(context: Context) {
        runCatching { photoFile(context).delete() }
    }
}
