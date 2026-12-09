/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Gatekeeper for the lock screen activity (L1, research doc §2.1/§2.3).
 * Checks, in order, before LockScreenActivity is started:
 *   1. The feature toggle is on (cached flag — no DataStore I/O on the
 *      broadcast path; MusicService observes the preference and calls
 *      setEnabled()).
 *   2. Settings.canDrawOverlays() — the SYSTEM_ALERT_WINDOW gate. On
 *      Android 10+ a background activity start from the SCREEN_OFF receiver
 *      is blocked without it. If it is missing, any showing activity is
 *      finished and we return: the graceful fallback (L1) is the system
 *      media notification, which MusicService already provides. There is
 *      deliberately NO WindowManager overlay fallback.
 *   3. Not in a phone call (AudioManager.mode is MODE_IN_CALL or
 *      MODE_IN_COMMUNICATION).
 *   4. Playback gate (supplied by MusicService, which owns the ExoPlayer):
 *      not idle, not ended, and actually playing. See the comment on
 *      PlaybackGate — whether a PAUSED song should show the lock screen
 *      could not be proven from the Auvalys decompile and must be decided
 *      by a real phone test (TEST-CHECKLIST.md, case T-03).
 *   5. No lock screen activity is already showing (WeakReference guard —
 *      never start a second copy).
 *
 * No brand gate: per the L3 decision (release with a note) there is no
 * Pixel/Samsung-only check and no Xiaomi/Oppo/Vivo exclusion anywhere in
 * this file. On Chinese OEMs the feature may still not appear because the
 * OEM kills the receiver, blocks the activity over the keyguard, or needs
 * extra manual settings (autostart, battery optimisation off, the separate
 * "show on lock screen" permission) — that is documented in the Settings
 * hint text (see PATCHES.md), not worked around in code.
 */

package com.metrolist.music.playback.lockscreen

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import com.metrolist.music.ui.screens.lockscreen.LockScreenActivity
import timber.log.Timber
import java.lang.ref.WeakReference

object LockScreenLauncher {
    private const val TAG = "LockScreenLauncher"

    /**
     * Set by MusicService from its DataStore collector. Cached here so
     * maybeShow() never does I/O on the broadcast-receiver thread.
     */
    @Volatile
    var isEnabled: Boolean = false
        private set

    fun setEnabled(enabled: Boolean) {
        isEnabled = enabled
    }

    /**
     * Implemented by MusicService (it owns the ExoPlayer). Returning false
     * means "do not show the lock screen right now".
     *
     * Default implementation in MusicService:
     *   player.playbackState != Player.STATE_IDLE &&
     *   player.playbackState != Player.STATE_ENDED &&
     *   player.isPlaying
     *
     * OPEN QUESTION (decompile could not prove it): Auvalys' gate had one
     * extra opaque condition (obfuscated name `s()`). It most likely means
     * "currently playing", which is what is implemented here — so a paused
     * song does NOT show the lock screen. If the phone test (T-03) shows
     * users expect the lock screen while paused, drop the isPlaying part
     * and keep only the IDLE/ENDED check.
     */
    fun interface PlaybackGate {
        fun canShow(): Boolean
    }

    @Volatile
    var playbackGate: PlaybackGate? = null

    private var activityRef: WeakReference<LockScreenActivity>? = null

    /**
     * Called whenever the lock screen activity appears or disappears
     * (setActivity on create, clearActivity on destroy). MusicService sets
     * this to re-render Pagaska Island, so the Island hides while the
     * lock screen lyrics are showing and returns when they are gone.
     * Invoked on the main thread (activity lifecycle callbacks).
     */
    var onVisibilityChanged: (() -> Unit)? = null

    /** Called from LockScreenActivity.onCreate(). */
    fun setActivity(activity: LockScreenActivity) {
        activityRef = WeakReference(activity)
        onVisibilityChanged?.invoke()
    }

    /** Called from LockScreenActivity.onDestroy(). */
    fun clearActivity(activity: LockScreenActivity) {
        if (activityRef?.get() === activity) {
            activityRef = null
            onVisibilityChanged?.invoke()
        }
    }

    fun isShowing(): Boolean {
        val activity = activityRef?.get()
        return activity != null && !activity.isFinishing && !activity.isDestroyed
    }

    /**
     * Try to show the lock screen. Returns true if the activity was started
     * (or was already showing), false if any gate refused.
     */
    fun maybeShow(context: Context): Boolean {
        if (!isEnabled) return false

        // Gate 2: overlay permission — the background-activity-start
        // exception on Android 10+. Without it the start would be dropped.
        if (!Settings.canDrawOverlays(context)) {
            maybeHide()
            return false
        }

        // Gate 3: never pop up over a phone call.
        val audioManager =
            context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (audioManager.mode == AudioManager.MODE_IN_CALL ||
            audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
        ) {
            return false
        }

        // Gate 4: there must be a song actually playing.
        val gate = playbackGate ?: return false
        if (!gate.canShow()) return false

        // Gate 5: never start a second copy.
        if (isShowing()) return true

        return try {
            val intent =
                Intent(context.applicationContext, LockScreenActivity::class.java)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                    )
            context.applicationContext.startActivity(intent)
            true
        } catch (e: Exception) {
            // Background-activity-start restrictions (Android 14+) or an
            // OEM refusing the start. Log and stay silent: the system media
            // notification is still there, so nothing is lost.
            Timber.tag(TAG).w(e, "Could not start LockScreenActivity")
            false
        }
    }

    /** Finish the lock screen activity if one is showing. No-op otherwise. */
    fun maybeHide() {
        activityRef?.get()?.let { activity ->
            if (!activity.isFinishing && !activity.isDestroyed) {
                activity.finish()
            }
        }
    }
}
