/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Lockscreen trigger receiver (L1, research doc §2.1/§2.3).
 * The ONLY trigger is the screen turning off — never a track change.
 * If the track changes while the screen is already off, the already-shown
 * LockScreenActivity follows the live state through PlayerConnection.
 *
 * Registered dynamically from MusicService.onCreate() (see PATCHES.md) and
 * unregistered in MusicService.onDestroy(). Never manifest-registered:
 * SCREEN_OFF / SCREEN_ON / USER_PRESENT are not deliverable to manifest
 * receivers, and a dynamic receiver only lives while the service lives —
 * i.e. exactly while a song could be playing.
 *
 * Behaviour is a fresh implementation in Metrolist style. It describes the
 * observed behaviour of Auvalys' lock screen; no decompiled code was copied.
 */

package com.metrolist.music.playback.lockscreen

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

class LockScreenReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            // The screen just went off while a song may be playing: try to show.
            Intent.ACTION_SCREEN_OFF -> {
                LockScreenLauncher.maybeShow(context)
            }

            // The screen came back on. If the keyguard is already unlocked
            // (e.g. no lock set, or unlocked by another means), dismiss.
            // If the keyguard is still locked, the activity stays visible
            // on top of it — that is the whole point of the feature.
            Intent.ACTION_SCREEN_ON -> {
                val keyguardManager =
                    context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                if (!keyguardManager.isKeyguardLocked) {
                    LockScreenLauncher.maybeHide()
                }
            }

            // The user unlocked the phone: the lock screen must go away.
            Intent.ACTION_USER_PRESENT -> {
                LockScreenLauncher.maybeHide()
            }
        }
    }

    companion object {
        fun newIntentFilter(): IntentFilter =
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
    }
}
