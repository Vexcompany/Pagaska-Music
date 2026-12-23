/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Full-screen lyrics activity shown over the keyguard (L1, research doc
 * §2.1/§2.3). Triggered only by LockScreenReceiver on SCREEN_OFF, through
 * LockScreenLauncher's gates — never by a track change.
 *
 * Behaviour, following the research doc:
 * - setShowWhenLocked(true) so it appears above the keyguard;
 *   setTurnScreenOn(false) — it must NOT wake the screen by itself (L2:
 *   battery follows the system, no refresh-rate override anywhere here).
 * - launchMode singleInstance + its own taskAffinity (see Manifest patch),
 *   excludeFromRecents so it never piles up in the recents list.
 * - Binds to MusicService exactly like MainActivity does and builds a
 *   PlayerConnection from the binder, so lyrics, playback state and
 *   controls come from the same source as the player — no second playback
 *   engine, no separate MediaController, no lyrics re-fetch logic here
 *   (InlineLyricsView already fetches missing lyrics, see Player.kt).
 * - Swipe up (in LockScreenContent) calls unlock(): if the keyguard is
 *   not locked, finish(); otherwise KeyguardManager.requestDismissKeyguard
 *   with finish() on success/error and stay-put on cancel.
 * - Finishes on USER_PRESENT / SCREEN_ON-unlocked via LockScreenReceiver
 *   -> LockScreenLauncher.maybeHide().
 *
 * Background is customisable (20 Dec 2026): plain black, the phone's
 * own wallpaper through a transparent window, a user photo, or blurred
 * cover art (see LockScreenBackground.kt). WALLPAPER mode sets
 * FLAG_SHOW_WALLPAPER and a transparent window background so the system
 * lock screen wallpaper shows through — the app never reads the
 * wallpaper image, so no storage/media permission is involved. Content
 * is wrapped in MetrolistTheme(darkTheme = true) so lyric text stays
 * cream and readable over any background, whatever the app theme is.
 */

package com.metrolist.music.ui.screens.lockscreen

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.IBinder
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.metrolist.music.LocalDatabase
import com.metrolist.music.constants.LockScreenBackgroundKey
import com.metrolist.music.constants.LockScreenBackgroundMode
import com.metrolist.music.extensions.toEnum
import com.metrolist.music.ui.theme.MetrolistTheme
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.playback.MusicService
import com.metrolist.music.playback.MusicService.MusicBinder
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.playback.lockscreen.LockScreenLauncher
import dagger.hilt.android.AndroidEntryPoint
import timber.log.Timber
import javax.inject.Inject

@AndroidEntryPoint
class LockScreenActivity : ComponentActivity() {

    @Inject
    lateinit var database: MusicDatabase

    // Same pattern as MainActivity: the connection itself is a plain
    // property (no recomposition when it changes); only the snapshot
    // handed to Compose is state.
    private var playerConnection: PlayerConnection? = null
    private var playerConnectionSnapshot by mutableStateOf<PlayerConnection?>(null)
    // Live background mode for the placeholder; refreshed every time the
    // activity comes forward (see applyBackgroundWindow).
    private var backgroundModeSnapshot by mutableStateOf(LockScreenBackgroundMode.BLACK)
    private var isServiceBound = false

    private val serviceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service is MusicBinder) {
                    playerConnection =
                        PlayerConnection(this@LockScreenActivity, service, database, lifecycleScope)
                    playerConnectionSnapshot = playerConnection
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                playerConnection?.dispose()
                // Keep the connection object for a later re-bind, mirroring
                // MainActivity: do not null the snapshot here.
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Show above the keyguard, but never turn the screen on ourselves:
        // this activity is started while the screen is off and only becomes
        // visible when the user wakes the phone.
        setShowWhenLocked(true)
        setTurnScreenOn(false)

        // Wallpaper background: transparent window + FLAG_SHOW_WALLPAPER
        // lets the system lock screen wallpaper show through. The flags
        // must be set before setContent, and re-applied on every later
        // appearance: this activity is singleInstance, so without that a
        // mode change in settings would leave a stale window (wallpaper
        // never showing, or showing after switching back to black) until
        // the process died.
        applyBackgroundWindow()

        LockScreenLauncher.setActivity(this)

        setContent {
            MetrolistTheme(darkTheme = true) {
                val connection = playerConnectionSnapshot
                if (connection == null) {
                    // Service not bound yet (brief): plain dark placeholder so
                    // the screen never flashes the app theme. LockScreenContent
                    // is only composed once the connection exists, which also
                    // keeps its collectAsState() calls unconditional.
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(
                                    if (backgroundModeSnapshot == LockScreenBackgroundMode.WALLPAPER) {
                                        Color.Transparent
                                    } else {
                                        Color(0xFF121212)
                                    },
                                ),
                    ) {
                        CircularProgressIndicator(color = Color.White)
                    }
                } else {
                    // No return@setContent here: the compiler rejects a
                    // labeled return crossing the MetrolistTheme lambda
                    // ('return' is prohibited here, build #93), so the
                    // placeholder/content split is a plain if/else.
                    CompositionLocalProvider(
                        LocalPlayerConnection provides connection,
                        LocalDatabase provides database,
                    ) {
                        LockScreenContent(
                            playerConnection = connection,
                            // runCatching mirrors MainActivity: PlayerConnection.player
                            // can throw while the player is not initialised yet.
                            positionProvider = {
                                runCatching { connection.player.currentPosition }
                                    .getOrNull() ?: 0L
                            },
                            onSwipeUp = { unlock() },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyBackgroundWindow()
    }

    /**
     * Reads the background-mode preference (DataStore get, same pattern
     * as MusicService) and makes the window match it right now. Any
     * failure falls back to the plain dark window.
     */
    private fun applyBackgroundWindow() {
        val backgroundMode =
            runCatching {
                dataStore[LockScreenBackgroundKey]
                    .toEnum(LockScreenBackgroundMode.BLACK)
            }.getOrDefault(LockScreenBackgroundMode.BLACK)
        backgroundModeSnapshot = backgroundMode
        if (backgroundMode == LockScreenBackgroundMode.WALLPAPER) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundDrawable(ColorDrawable(AndroidColor.parseColor("#121212")))
        }
    }

    override fun onStart() {
        super.onStart()
        applyBackgroundWindow()

        // Start the playback service explicitly once so it can outlive the
        // binding, mirroring MainActivity.onStart().
        if (!MusicService.isRunning) {
            val serviceIntent = Intent(this, MusicService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    ContextCompat.startForegroundService(this, serviceIntent)
                } else {
                    startService(serviceIntent)
                }
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Cannot start MusicService from LockScreenActivity")
            }
        }

        if (!isServiceBound) {
            bindService(
                Intent(this, MusicService::class.java),
                serviceConnection,
                Context.BIND_AUTO_CREATE,
            )
            isServiceBound = true
        }
    }

    override fun onDestroy() {
        LockScreenLauncher.clearActivity(this)
        safeUnbindService()
        super.onDestroy()
    }

    private fun safeUnbindService() {
        if (!isServiceBound) return
        try {
            unbindService(serviceConnection)
        } catch (e: IllegalArgumentException) {
            Timber.tag(TAG).w(e, "Service was not bound when unbinding")
        } finally {
            isServiceBound = false
            playerConnection?.dispose()
        }
    }

    /**
     * Swipe-up unlock (research doc §2.1). If there is no keyguard at all,
     * just finish. Otherwise ask the system to dismiss the keyguard:
     * success/error -> finish (the user is leaving the lock screen either
     * way); cancelled (e.g. wrong PIN, backed out) -> stay put so the
     * lyrics remain visible on the next wake.
     */
    private fun unlock() {
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!keyguardManager.isKeyguardLocked) {
            finish()
            return
        }
        keyguardManager.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    finish()
                }

                override fun onDismissError() {
                    finish()
                }

                override fun onDismissCancelled() {
                    // User backed out of the credential prompt: stay.
                }
            },
        )
    }

    private companion object {
        private const val TAG = "LockScreenActivity"
    }
}
