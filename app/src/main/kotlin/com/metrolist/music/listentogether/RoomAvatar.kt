/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import com.metrolist.music.profile.LocalProfile
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * The small profile-photo copy Listen Together shows.
 *
 * The bio, pins, and stats stay local (see [LocalProfile]). After
 * Privacy & Policy consent, the display name and a square JPEG of
 * at most [MAX_DIMENSION]px made from `profile_photo.jpg` are
 * stored on the Pagaska server as this phone's server profile
 * (see ServerProfile); the photo copy expires after 7 days.
 * Rooms then broadcast only the participant's `avatar_url` path
 * and `avatar_kind`, and peers download that small JPEG once and
 * cache it on disk ([loadRemoteAvatar]). The older data-URL form
 * (`data:image/jpeg;base64,…`, base64 payload at most 32 KiB
 * characters) remains as the fallback when the profile sync
 * fails for network reasons — in the `avatar` field of the
 * host's `POST /rooms` body, or in a guest's `set_avatar`
 * message — and for participants on older clients. It is never
 * used to bypass a server photo rejection, and never before
 * consent.
 *
 * Without a custom profile photo the avatar is the Pagaska logo,
 * sent only as the exact [DEFAULT_AVATAR_MARKER] string — never as
 * an image. Every phone renders its own bundled logo for that
 * marker (or a logo `avatar_kind`), so the logo itself never
 * travels to or from the server and is never downloaded. The
 * bundled logo also has no save/download/share path anywhere:
 * the save functions refuse the marker outright, and the UI only
 * offers saving for a custom photo.
 *
 * Avatars arriving from other participants are untrusted input, so
 * decoding bounds everything before allocating a bitmap: the
 * base64/download length, the decoded byte count, the JPEG magic
 * bytes, and the image dimensions (decoded with sampling down to
 * avatar size). An `avatar_url` is only ever fetched when it is a
 * strict `/avatars/<id>/<hash>.jpg` path on the configured
 * Listen Together server — never an arbitrary URL.
 */
object RoomAvatar {
    /**
     * The exact avatar field for the default Pagaska logo. Sent
     * instead of an image while the user has no custom profile
     * photo; peers render their own bundled logo for it.
     */
    const val DEFAULT_AVATAR_MARKER = "pagaska-logo"

    /** Longest edge of the avatar copy sent to a room. */
    const val MAX_DIMENSION = 128

    /** Data-URL prefix the Worker contract requires. */
    private const val DATA_URL_PREFIX = "data:image/jpeg;base64,"

    /** Base64 payload characters the Worker accepts at most. */
    private const val MAX_BASE64_LENGTH = 32 * 1024

    /** Whole avatar field; anything longer is not one of our avatars. */
    const val MAX_ENCODED_LENGTH = DATA_URL_PREFIX.length + MAX_BASE64_LENGTH

    /** Decoded JPEG bytes accepted from another participant. */
    private const val MAX_DECODED_BYTES = 32 * 1024

    /** JPEG bytes whose base64 stays inside the Worker's cap. */
    private const val MAX_JPEG_BYTES = MAX_BASE64_LENGTH / 4 * 3 - 64

    /** Source dimensions accepted from another participant. */
    private const val MAX_SOURCE_DIMENSION = 512

    /** Target size for our own encoded copy, well under the caps. */
    private const val TARGET_BYTES = 20 * 1024

    /** Downloaded avatar JPEG bytes accepted from the server. */
    private const val MAX_REMOTE_BYTES = 256 * 1024

    /** Cached participant avatars kept on disk, oldest pruned first. */
    private const val MAX_CACHED_AVATARS = 64

    /** Strict server avatar path: `/avatars/<id>/<hash>.jpg`. */
    private val AVATAR_PATH_REGEX =
        Regex("^/avatars/[A-Za-z0-9_-]{1,64}/[A-Za-z0-9_-]{1,128}\.jpg$")

    /** `avatar_kind` values that mean the default Pagaska logo. */
    private val LOGO_KINDS =
        setOf(DEFAULT_AVATAR_MARKER, "logo", "default", "default-logo", "pagaska_logo")

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient
            .Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /** An avatar field worth keeping, or null when absent/oversized. */
    fun sanitized(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_ENCODED_LENGTH }

    /** True when [raw] is the default-logo marker, exactly as sent. */
    fun isDefaultLogo(raw: String?): Boolean = sanitized(raw) == DEFAULT_AVATAR_MARKER

    /**
     * True only for a custom profile photo carried as a JPEG data
     * URL — the one avatar kind that may be saved to the gallery.
     * The default logo, an absent avatar, and anything else are not
     * custom photos and must never get a save action.
     */
    fun isCustomPhoto(raw: String?): Boolean {
        val field = sanitized(raw) ?: return false
        return field != DEFAULT_AVATAR_MARKER && field.startsWith(DATA_URL_PREFIX)
    }

    /**
     * A participant `avatar_url` worth fetching, or null. Only a
     * strict `/avatars/<id>/<hash>.jpg` path is accepted (an
     * absolute URL on any host is reduced to its path only when
     * the path itself matches, and is then fetched from the
     * configured server, never from the named host), so a hostile
     * room cannot make this phone fetch arbitrary URLs.
     */
    fun sanitizedAvatarPath(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 512 } ?: return null
        val path =
            if (trimmed.startsWith("/")) {
                trimmed.substringBefore('?').substringBefore('#')
            } else {
                // Absolute or relative-without-slash form: keep only
                // a matching /avatars/... suffix, drop any host.
                val index = trimmed.indexOf("/avatars/")
                if (index < 0) return null
                trimmed.substring(index).substringBefore('?').substringBefore('#')
            }
        return path.takeIf { AVATAR_PATH_REGEX.matches(it) }
    }

    /** True when an `avatar_kind` means the default Pagaska logo. */
    fun isDefaultLogoKind(kind: String?): Boolean =
        kind?.trim()?.lowercase() in LOGO_KINDS

    /**
     * True only for a participant's custom photo — a legacy data
     * URL, or a server `avatar_url` whose kind is not the logo.
     * This is the one avatar kind that may be saved to the
     * gallery; the default logo never qualifies.
     */
    fun isCustomParticipantPhoto(
        avatar: String?,
        avatarUrl: String?,
        avatarKind: String?,
    ): Boolean {
        if (isDefaultLogo(avatar) || isDefaultLogoKind(avatarKind)) return false
        return isCustomPhoto(avatar) || sanitizedAvatarPath(avatarUrl) != null
    }

    /**
     * Stable local content hash of this phone's current avatar:
     * the profile photo file's bytes, or the logo marker while
     * there is no custom photo. Compared against the last synced
     * hash so an unchanged photo is not uploaded again, and so a
     * rejected/suggestive photo is recognised without re-uploading
     * it. Hashing the source file (not the re-encoded JPEG) keeps
     * the value stable across encodes.
     */
    fun ownAvatarContentHash(context: Context): String =
        runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            if (LocalProfile.hasPhoto(context)) {
                LocalProfile.photoFile(context).inputStream().use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                    }
                }
            } else {
                digest.update(DEFAULT_AVATAR_MARKER.toByteArray(Charsets.UTF_8))
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.onFailure { Timber.tag("ListenTogether").w(it, "Could not hash profile photo") }
            .getOrDefault("")

    /**
     * This phone's avatar field for a room: a JPEG data URL of the
     * custom profile photo, or [DEFAULT_AVATAR_MARKER] while there
     * is no custom photo (or it cannot be read — the profile page
     * shows the logo then too). Never throws and never returns the
     * logo as an image: a room must still open when the photo file
     * is damaged.
     */
    fun encodeOwnAvatar(context: Context): String =
        runCatching {
            val bitmap = ownPhotoBitmap(context) ?: return DEFAULT_AVATAR_MARKER
            try {
                // Lower quality first, then smaller edges: the copy
                // must fit the Worker's 32 KiB base64 cap, and a
                // busy photo at 128px can exceed it at high quality.
                var bytes: ByteArray? = null
                var current = bitmap
                for (edge in intArrayOf(MAX_DIMENSION, 96, 64)) {
                    if (current.width > edge) {
                        val scaled = Bitmap.createScaledBitmap(current, edge, edge, true)
                        if (scaled !== current) current.recycle()
                        current = scaled
                    }
                    for (quality in intArrayOf(78, 64, 50, 38, 28)) {
                        val stream = ByteArrayOutputStream()
                        if (!current.compress(Bitmap.CompressFormat.JPEG, quality, stream)) break
                        bytes = stream.toByteArray()
                        if (bytes.size <= TARGET_BYTES) break
                    }
                    if ((bytes?.size ?: Int.MAX_VALUE) <= MAX_JPEG_BYTES) break
                }
                if (current !== bitmap) current.recycle()
                val jpeg = bytes?.takeIf { it.size <= MAX_JPEG_BYTES }
                    ?: return DEFAULT_AVATAR_MARKER
                val encoded = DATA_URL_PREFIX + Base64.encodeToString(jpeg, Base64.NO_WRAP)
                encoded.takeIf { it.length <= MAX_ENCODED_LENGTH } ?: DEFAULT_AVATAR_MARKER
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }.onFailure { Timber.tag("ListenTogether").w(it, "Could not encode room avatar") }
            .getOrDefault(DEFAULT_AVATAR_MARKER)

    /**
     * This phone's profile photo as a small square bitmap, or null
     * when there is none. Also used to show our own avatar in the
     * participant list without waiting for the server to echo it.
     * The caller owns the returned bitmap.
     */
    fun ownPhotoBitmap(context: Context): Bitmap? =
        runCatching {
            if (!LocalProfile.hasPhoto(context)) return null
            val path = LocalProfile.photoFile(context).absolutePath
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options =
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
                }
            val decoded = BitmapFactory.decodeFile(path, options) ?: return null
            squareScaled(decoded)
        }.onFailure { Timber.tag("ListenTogether").w(it, "Could not read profile photo") }
            .getOrNull()

    /**
     * Another participant's avatar, decoded within strict bounds, or
     * null when the field is absent, oversized, not a JPEG, or has
     * implausible dimensions. The caller owns the returned bitmap.
     */
    fun decode(raw: String?): Bitmap? =
        runCatching {
            val field = sanitized(raw) ?: return null
            // The default logo is a marker, not an image: there is
            // nothing to decode, peers render the bundled logo.
            if (field == DEFAULT_AVATAR_MARKER) return null
            // Contract shape is a data URL; bare base64 is accepted
            // too so a differently-shaped sender still renders.
            val encoded = field.removePrefix(DATA_URL_PREFIX)
            if (encoded.length > MAX_BASE64_LENGTH) return null
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            if (bytes.size < 4 || bytes.size > MAX_DECODED_BYTES) return null
            // JPEG magic: FF D8 FF. Anything else is not an avatar
            // this protocol carries, whatever the sender claims.
            if (bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte() || bytes[2] != 0xFF.toByte()) {
                return null
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            if (bounds.outWidth > MAX_SOURCE_DIMENSION || bounds.outHeight > MAX_SOURCE_DIMENSION) {
                return null
            }
            val options =
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
                }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }.onFailure { Timber.tag("ListenTogether").w(it, "Could not decode room avatar") }
            .getOrNull()

    /**
     * Another participant's server avatar, downloaded once from
     * [baseUrl] + [avatarPath] and cached in
     * `cacheDir/room_avatars/` (the file name is the avatar path's
     * id+hash, so a changed photo is a different cache entry and
     * an unchanged one is never downloaded again). Bounds match
     * [decode]: byte cap, JPEG magic, dimension cap, sampled
     * decode. Null when the path is not a strict avatar path or
     * the download/decode fails — the UI then shows an initial.
     * The caller owns the returned bitmap. Call from a background
     * dispatcher.
     */
    fun loadRemoteAvatar(
        context: Context,
        baseUrl: String,
        avatarPath: String?,
    ): Bitmap? =
        runCatching {
            val path = sanitizedAvatarPath(avatarPath) ?: return null
            val cacheFile = avatarCacheFile(context, path)
            val cached = cacheFile?.takeIf { it.isFile && it.length() > 0L }
            val bytes =
                if (cached != null) {
                    cached.readBytes().takeIf { it.size <= MAX_REMOTE_BYTES }
                } else {
                    downloadAvatar(baseUrl, path)?.also { downloaded ->
                        cacheFile?.let { file ->
                            runCatching {
                                file.parentFile?.mkdirs()
                                val temp = File(file.parentFile, file.name + ".tmp")
                                temp.writeBytes(downloaded)
                                if (!temp.renameTo(file)) {
                                    file.delete()
                                    temp.renameTo(file)
                                }
                                pruneAvatarCache(file.parentFile)
                            }
                        }
                    }
                } ?: return null
            decodeJpegBytes(bytes)
        }.onFailure { Timber.tag("ListenTogether").w(it, "Could not load room avatar") }
            .getOrNull()

    /** Downloads one avatar JPEG within strict bounds, or null. */
    private fun downloadAvatar(
        baseUrl: String,
        path: String,
    ): ByteArray? {
        val base = ListenTogetherServers.normalizeServerUrl(baseUrl)
        val request =
            Request
                .Builder()
                .url(base + path)
                .header("User-Agent", "Pagaska Music")
                .build()
        return httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            if (body.contentLength() > MAX_REMOTE_BYTES) return null
            val bytes = body.bytes()
            bytes.takeIf { it.size in 4..MAX_REMOTE_BYTES && isJpeg(it) }
        }
    }

    /** Cache file for one avatar path, named by its id and hash. */
    private fun avatarCacheFile(
        context: Context,
        path: String,
    ): File? {
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.size != 3) return null
        val name = segments[1] + "_" + segments[2]
        if (!name.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) {
            return null
        }
        return File(File(context.cacheDir, "room_avatars"), name)
    }

    /** Keeps at most [MAX_CACHED_AVATARS] cached avatars, oldest first out. */
    private fun pruneAvatarCache(dir: File?) {
        val files =
            dir?.listFiles()?.filter { it.isFile && it.name.endsWith(".jpg") } ?: return
        if (files.size <= MAX_CACHED_AVATARS) return
        files
            .sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHED_AVATARS)
            .forEach { runCatching { it.delete() } }
    }

    private fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()

    /** Bounded JPEG decode shared by downloaded avatars. */
    private fun decodeJpegBytes(bytes: ByteArray): Bitmap? {
        if (!isJpeg(bytes)) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (bounds.outWidth > MAX_SOURCE_DIMENSION || bounds.outHeight > MAX_SOURCE_DIMENSION) {
            return null
        }
        val options =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /**
     * Saves another participant's custom photo to the gallery
     * (`Pictures/Pagaska Music`) as a JPEG. Returns false without
     * writing anything for the default logo, an absent avatar, or
     * any field that is not a custom-photo data URL — the bundled
     * logo deliberately has no save path. Also false when the photo
     * cannot be decoded or the gallery write fails (including
     * Android versions before scoped storage, where writing to the
     * gallery would need a broad storage permission this app does
     * not ask for). Call from a background dispatcher.
     */
    fun saveCustomPhotoToGallery(
        context: Context,
        avatar: String?,
        username: String,
    ): Boolean {
        if (!isCustomPhoto(avatar)) return false
        val bitmap = decode(avatar) ?: return false
        return try {
            saveBitmapToGallery(context, bitmap, "pagaska_avatar_${galleryFileStem(username)}")
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * Saves a participant's custom photo to the gallery, whichever
     * form it arrived in: a server `avatar_url` (downloaded/cached
     * via [loadRemoteAvatar]) or a legacy data URL. Returns false
     * without writing anything for the default logo in any form.
     * Call from a background dispatcher.
     */
    fun saveParticipantPhotoToGallery(
        context: Context,
        baseUrl: String,
        avatar: String?,
        avatarUrl: String?,
        avatarKind: String?,
        username: String,
    ): Boolean {
        if (!isCustomParticipantPhoto(avatar, avatarUrl, avatarKind)) return false
        val path = sanitizedAvatarPath(avatarUrl)
        if (path != null) {
            val bitmap = loadRemoteAvatar(context, baseUrl, path) ?: return false
            return try {
                saveBitmapToGallery(
                    context,
                    bitmap,
                    "pagaska_avatar_${galleryFileStem(username)}",
                )
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
        return saveCustomPhotoToGallery(context, avatar, username)
    }

    /**
     * Saves this phone's own custom profile photo to the gallery
     * (`Pictures/Pagaska Music`) as a JPEG, at the photo's stored
     * size. Returns false without writing anything while there is
     * no custom photo — the default logo shown instead has no save
     * path. Call from a background dispatcher.
     */
    fun saveOwnCustomPhotoToGallery(context: Context): Boolean =
        runCatching {
            if (!LocalProfile.hasPhoto(context)) return false
            val file = LocalProfile.photoFile(context)
            val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return false
            try {
                saveBitmapToGallery(context, bitmap, "pagaska_profile_photo")
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }.onFailure { Timber.tag("ListenTogether").w(it, "Could not save profile photo") }
            .getOrDefault(false)

    /** Writes [bitmap] as a JPEG into `Pictures/Pagaska Music`. */
    private fun saveBitmapToGallery(
        context: Context,
        bitmap: Bitmap,
        fileStem: String,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return runCatching {
            val values =
                ContentValues().apply {
                    put(
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        "${fileStem}_${System.currentTimeMillis()}.jpg",
                    )
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/Pagaska Music",
                    )
                }
            val uri =
                context.contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    values,
                ) ?: return false
            val written =
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)
                } ?: false
            if (!written) {
                // Do not leave an empty gallery entry behind.
                runCatching { context.contentResolver.delete(uri, null, null) }
            }
            written
        }.onFailure { Timber.tag("ListenTogether").w(it, "Could not save photo to gallery") }
            .getOrDefault(false)
    }

    /** A filesystem-safe stem from a participant name. */
    private fun galleryFileStem(username: String): String =
        username
            .trim()
            .replace(Regex("[^A-Za-z0-9_-]+"), "_")
            .trim('_')
            .take(32)
            .ifEmpty { "participant" }

    /** Power-of-two sampling so decoding lands near avatar size. */
    private fun sampleSize(
        width: Int,
        height: Int,
    ): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= MAX_DIMENSION) {
            sample *= 2
        }
        return sample
    }

    /** Centre-crops to a square and scales to at most [MAX_DIMENSION]. */
    private fun squareScaled(source: Bitmap): Bitmap {
        val side = min(source.width, source.height)
        val cropped =
            Bitmap.createBitmap(
                source,
                (source.width - side) / 2,
                (source.height - side) / 2,
                side,
                side,
            )
        if (cropped !== source) source.recycle()
        if (side <= MAX_DIMENSION) return cropped
        val scaled = Bitmap.createScaledBitmap(cropped, MAX_DIMENSION, MAX_DIMENSION, true)
        if (scaled !== cropped) cropped.recycle()
        return scaled
    }
}
