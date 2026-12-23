/*
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Pagaska Island is an independent Android overlay implementation.
 * Its interaction model is inspired by common third-party music islands;
 * it does not embed Auralys/DAPZ decompiled source.
 */
package com.metrolist.music.playback

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.target
import com.metrolist.music.MainActivity
import com.metrolist.music.R
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.constants.PagaskaIslandEnabledKey
import com.metrolist.music.constants.PagaskaIslandPositionKey
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.lyrics.LyricsEntry
import com.metrolist.music.lyrics.LyricsUtils
import com.metrolist.music.playback.lockscreen.LockScreenLauncher
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Owns Pagaska Island's system-window lifecycle and binds it to the existing
 * MusicService ExoPlayer. The island never creates a second playback engine.
 */
internal class PagaskaIslandController(
    private val context: MusicService,
    private val playerFlow: kotlinx.coroutines.flow.StateFlow<ExoPlayer?>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var player: ExoPlayer? = null
    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var enabled = false
    private var position = "TOP_CENTER"

    /**
     * Tiga mode Island (koreksi Vex: yang mengganggu bukan pil kecilnya,
     * tapi tombol di state kecil — tombol pindah ke pil besar):
     * - [BALL]: bola bersih, hanya cover art, nol tombol. Tap → [MINI].
     * - [MINI]: pil kecil ala dynamic island, nempel atas-tengah, isi
     *   hanya cover + nama lagu (bergeser hilang setelah beberapa
     *   detik, lalu spotnya diisi baris lirik aktif — atau brand
     *   "Pagaska Music" sesekali bila lagu tidak punya lirik) +
     *   animasi equalizer, nol tombol. Tap → [PILL], swipe atas →
     *   Sembunyi (hilang sampai lagu berikutnya, kembali sebagai
     *   [MINI]). Ini state istirahat bawaan saat musik jalan.
     * - [PILL]: pil besar, semua kontrol di sini (seek + transport +
     *   Bubble + Sembunyi). Bubble → [BALL]; swipe atas → Sembunyi;
     *   tap luar → [MINI] (collapse satu tingkat). Bola hanya
     *   dicapai lewat tombol Bubble (keputusan Vex 16 Des: swipe atas
     *   dari pil kecil/besar langsung sembunyi, tanpa tombol).
     */
    private enum class IslandMode { BALL, MINI, PILL }

    private var mode = IslandMode.MINI
    // Mode dimuat sekali dari prefs pada render pertama; sesudah itu
    // transisi eksplisit yang mengubahnya (render tidak menimpa mode
    // dari prefs tiap event, supaya beda MINI/PILL tidak hilang).
    private var modeLoaded = false
    // Mode yang sedang benar-benar tampil (untuk deteksi transisi
    // animasi); null saat overlay dilepas.
    private var showingMode: IslandMode? = null
    private var pillView: View? = null
    private var miniView: View? = null
    private var miniCoverView: ImageView? = null
    private var miniTitleView: TextView? = null
    private var miniLyricView: TextView? = null
    private var equalizerView: EqualizerView? = null
    private var bubbleView: View? = null
    private var bubbleCoverView: ImageView? = null
    // Kunci lagu terakhir yang terlihat render(), untuk mendeteksi ganti
    // lagu (nama lagu pil kecil dimunculkan lagi). Bertahan melewati
    // removeOverlay() supaya deteksi tetap jalan setelah lockscreen.
    private var lastTrackKey: String? = null
    // Kunci lagu yang fase namanya sudah pernah dimulai di pil kecil.
    // Nama transient hanya pengumuman lagu baru (keputusan Vex sesudah
    // tes HP 16 Des): masuk pil kecil lagi untuk lagu yang sama — dari
    // pil besar (tap luar), dari bola (tap), kembali dari
    // lockscreen, Island dinyalakan lagi — langsung baris lirik, tanpa
    // mengulang fase nama yang membuat lirik hilang sesaat. Lagu
    // berganti selagi bola/pil besar: penanda masih kunci lagu lama,
    // jadi masuk pil kecil berikutnya nama tampil sekali seperti biasa.
    // Sengaja TIDAK dibersihkan removeOverlay() (sama seperti
    // lastTrackKey) dan tidak dipersist: proses mati = pengumuman
    // sekali lagi, itu wajar.
    private var miniTitleShownTrackKey: String? = null
    // Animator teks pil kecil (nama lagu muncul/bergeser hilang dan
    // baris lirik muncul/menyusut): satu animator bersama supaya
    // animasi nama dan lirik tidak pernah bertabrakan di spot yang sama.
    // Hanya alpha/translation yang dianimasikan; lebar teks dipasang
    // sekali (lihat animateMiniTextIn) supaya window overlay
    // WRAP_CONTENT tidak di-resize tiap frame.
    private var miniTextAnimator: ValueAnimator? = null
    // Satu-satunya animator transisi antar mode (animateModeIn).
    private var modeAnimator: ValueAnimator? = null
    private var modeAnimatorView: View? = null
    private val miniTitleFadeRunnable = Runnable { fadeOutMiniTitle() }
    // Baris lirik lagu yang sedang diputar (dari database lokal,
    // diparsing LyricsUtils). Kosong = tidak ada lirik tersinkron,
    // pil kecil bersih. Diperbarui lewat observeLyricsForTrack().
    private var lyricsLines: List<LyricsEntry> = emptyList()
    private var lyricsOffsetMs = 0L
    private var lyricsJob: Job? = null
    private var lyricsTrackId: String? = null
    // Indeks baris lirik yang sedang tampil; -1 = sebelum baris
    // pertama, -2 = belum dievaluasi (paksa evaluasi ulang).
    private var currentLyricIndex = -2
    // Isi spot teks pil kecil pada fase lirik: baris karaoke, brand
    // "Pagaska Music" selama jeda antar bait/intro/outro lagu
    // berlirik, atau bersih. Brand jeda ini terpisah dari siklus
    // brand lagu tanpa lirik (brandShowing dkk. di bawah): brand
    // jeda menetap selama jeda dan langsung diganti baris berikutnya,
    // bukan muncul-hilang berkala.
    private enum class MiniSpot { NONE, LYRIC, GAP_BRAND }
    private var miniSpot = MiniSpot.NONE
    // Keadaan render karaoke baris yang sedang tampil: jumlah
    // karakter yang sudah "dinyanyikan" (menyala penuh) dan posisi
    // gulir horizontal teks panjang. -1 = belum dirender, paksa
    // render ulang. Hanya diubah updateMiniLyric().
    private var karaokeSungChars = -1
    private var karaokeScrollPx = 0f
    // Cache per baris untuk tick karaoke (20fps): teks tampil dan
    // waktu baris layak berikutnya hanya dihitung ulang saat indeks
    // baris berubah atau lirik dimuat ulang (karaokeCacheIndex = -2
    // memaksa hitung ulang), supaya tick tidak mengalokasi string
    // dan memindai daftar baris tiap frame.
    private var karaokeCacheIndex = -2
    private var karaokeCacheDisplayText = ""
    private var karaokeCacheNextDisplayableMs: Long? = null
    // Fase nama lagu pil kecil sudah selesai (nama sudah bergeser
    // hilang), jadi spot teks boleh diisi baris lirik aktif.
    private var miniTitleDone = false
    private val lyricTickRunnable = Runnable {
        updateMiniLyric(animate = true)
        scheduleLyricTick()
    }
    // Brand placeholder "Pagaska Music" berkala di spot teks pil
    // kecil, khusus lagu TANPA lirik yang bisa dipakai (ide Vex:
    // sesekali muncul supaya UI tidak terlalu sunyi). Lagu berlirik
    // memakai brand yang sama secara menetap selama jeda antar
    // bait/intro/outro (MiniSpot.GAP_BRAND di updateMiniLyric),
    // bukan siklus berkala ini. Siklusnya: sesudah nama lagu
    // bergeser hilang, brand muncul di spot yang sama, bergeser
    // hilang ke cover, pil bersih, lalu berulang sesekali selama
    // lagu yang sama diputar (lihat maybeStartBrandCycle).
    // lyricsResolved = flow database sudah mengantar hasil pertama
    // untuk lagu ini, jadi "tidak ada lirik" adalah fakta, bukan
    // sekadar belum termuat.
    private var lyricsResolved = false
    private var brandShowing = false
    private var brandHiding = false
    private var brandShowScheduled = false
    private var brandShownSinceTitleDone = false
    private val brandShowRunnable = Runnable {
        brandShowScheduled = false
        showBrand()
    }
    private val brandHideRunnable = Runnable { hideBrand() }
    private var minimizeButton: ImageButton? = null
    private var hideButton: ImageButton? = null
    private var bubbleStartX = 0f
    private var bubbleStartY = 0f
    private var bubbleStartLeft = 0
    private var bubbleStartTop = 0
    private var bubbleDragging = false
    private var pillStartX = 0f
    private var pillStartY = 0f
    private var miniStartX = 0f
    private var miniStartY = 0f
    private val islandPrefs by lazy { context.getSharedPreferences("pagaska_island_overlay", Context.MODE_PRIVATE) }
    private var userSeeking = false
    private var coverUrl: String? = null

    private var titleView: TextView? = null
    private var artistView: TextView? = null
    private var playButton: ImageButton? = null
    private var coverView: ImageView? = null
    private var progressView: SeekBar? = null
    private var elapsedView: TextView? = null
    private var durationView: TextView? = null
    private var previousButton: ImageButton? = null
    private var nextButton: ImageButton? = null


    private val configurationCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            mainHandler.post {
                val view = root ?: return@post
                view.post {
                    when (mode) {
                        IslandMode.BALL -> showBubble()
                        IslandMode.MINI -> showMini()
                        IslandMode.PILL -> updateWindowPosition()
                    }
                }
            }
        }

        override fun onLowMemory() = Unit
    }

    private val progressUpdater = object : Runnable {
        override fun run() {
            if (root == null) return
            updateProgress()
            mainHandler.postDelayed(this, 500L)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            render()
        }
    }

    init {
        context.registerComponentCallbacks(configurationCallbacks)
        // Sembunyi means "until the next track in this session", never
        // "until some later session happens to play a different song
        // first": a fresh process always starts unhidden.
        islandPrefs.edit()
            .remove("hidden_track_key")
            .remove("hidden_window_index")
            .remove("hidden_position_ms")
            .apply()
        scope.launch {
            val preferences = context.dataStore.data.map { prefs ->
                (prefs[PagaskaIslandEnabledKey] ?: false) to
                    (prefs[PagaskaIslandPositionKey] ?: "TOP_CENTER")
            }.distinctUntilChanged()
            combine(preferences, playerFlow) { pref, activePlayer ->
                Triple(pref.first, pref.second, activePlayer)
            }.collect { (isEnabled, islandPosition, activePlayer) ->
                enabled = isEnabled
                // Posisi pil besar tidak lagi bisa digeser (paten
                // tengah-atas, keputusan Vex 19 Des): buang posisi
                // geser lama supaya tidak hidup lagi. Posisi bola
                // (bubble_x/bubble_y) tidak disentuh.
                islandPrefs.edit().remove("island_x").remove("island_y").apply()
                if (position != islandPosition) {
                    // The position setting anchors the ball (the only
                    // free mode; both pills stay patent top-center), so
                    // changing it re-anchors the ball instead of doing
                    // nothing at all. A later manual drag wins again.
                    islandPrefs.edit().remove("bubble_x").apply()
                }
                position = islandPosition
                setPlayer(activePlayer)
                if (!enabled) stopObservingLyrics()
                if (!enabled || !Settings.canDrawOverlays(context)) {
                    removeOverlay()
                } else {
                    render()
                }
            }
        }
    }

    /**
     * The island is a floating sticker: its yellow card, white faces and ink
     * outlines stay the same in light and dark mode, expressed here through
     * the shared palette tokens instead of hardcoded colors.
     */
    // Corner khusus Island, terpisah dari token panel aplikasi
    // (NeoBrutalismMetrics.Corner 3dp tidak disentuh): kartu pil besar
    // dan shell plat shadow-nya WAJIB radius sama supaya shadow
    // mengikuti curve kartu; cover pil besar dan wajah/shadow tombol
    // mengikuti keluarga curve yang sama. Pil kecil dan bola tetap
    // full-pill 50dp di tempatnya masing-masing.
    private val islandCardCorner = 20
    private val islandCoverCorner = 12
    private val islandButtonCorner = 10

    private val islandPanel: Int
        get() = NeoBrutalismPalette.Panel.toArgb()

    private val islandInk: Int
        get() = NeoBrutalismPalette.Ink.toArgb()

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()

    private fun setPlayer(next: ExoPlayer?) {
        if (player === next) return
        player?.removeListener(playerListener)
        player = next
        player?.addListener(playerListener)
        render()
    }

    private fun render() {
        if (!enabled || !Settings.canDrawOverlays(context)) {
            removeOverlay()
            return
        }
        // The Island is a system overlay: without this gate it would float
        // over the lock screen lyrics. Hide it (all three modes alike —
        // removeOverlay() drops the whole window) while
        // LockScreenActivity exists; render() recreates it when the
        // activity is gone (LockScreenLauncher.onVisibilityChanged).
        if (LockScreenLauncher.isShowing()) {
            removeOverlay()
            return
        }
        val activePlayer = player ?: run {
            removeOverlay()
            return
        }
        val item = activePlayer.currentMediaItem ?: run {
            removeOverlay()
            return
        }
        if (activePlayer.playbackState == Player.STATE_IDLE ||
            activePlayer.playbackState == Player.STATE_ENDED
        ) {
            removeOverlay()
            return
        }

        // Tombol tutup (X): Island disembunyikan sampai lagu berikutnya.
        // Selama kunci lagu yang disembunyikan masih cocok dengan lagu yang
        // sedang diputar, overlay tetap dilepas; begitu lagu berganti,
        // kuncinya dihapus dan Island tampil lagi seperti biasa. Musik
        // tidak dijeda/dihentikan dan setting Island tidak diubah.
        val hiddenKey = islandPrefs.getString("hidden_track_key", null)
        if (hiddenKey != null) {
            val hiddenWindowIndex = islandPrefs.getInt("hidden_window_index", -1)
            val hiddenPositionMs = islandPrefs.getLong("hidden_position_ms", -1L)
            val sameQueueInstance =
                hiddenKey == trackKey(item) &&
                    (hiddenWindowIndex < 0 ||
                        hiddenWindowIndex == activePlayer.currentMediaItemIndex)
            // Repeat-one wraps the same queue instance back to the
            // start: that is a new play of the song, not the play the
            // user hid, so the Island comes back.
            val repeatWrapped =
                sameQueueInstance &&
                    activePlayer.repeatMode == Player.REPEAT_MODE_ONE &&
                    hiddenPositionMs > 10_000L &&
                    activePlayer.currentPosition < hiddenPositionMs - 10_000L
            if (sameQueueInstance && !repeatWrapped) {
                removeOverlay()
                return
            }
            islandPrefs.edit()
                .remove("hidden_track_key")
                .remove("hidden_window_index")
                .remove("hidden_position_ms")
                .apply()
        }
        val metadata = item.mediaMetadata
        if (!modeLoaded) {
            // Makna prefs "minimized" yang disesuaikan untuk tiga mode:
            // true = user eksplisit memilih bola; false/absen = pil
            // kecil (state istirahat bawaan saat musik jalan). Pil besar
            // tidak dipersist — setelah proses mati Island kembali
            // sebagai pil kecil/bola, bukan langsung pil besar terbuka.
            mode = if (islandPrefs.getBoolean("minimized", false)) {
                IslandMode.BALL
            } else {
                IslandMode.MINI
            }
            modeLoaded = true
        }
        val artwork = metadata.artworkUri?.toString()
        val view = root ?: createOverlay()?.also { root = it } ?: return
        val title = metadata.title?.toString()?.takeIf(String::isNotBlank) ?: "Memutar musik"
        titleView?.text = title
        miniTitleView?.text = title
        artistView?.text = metadata.artist?.toString()?.takeIf(String::isNotBlank) ?: "Pagaska Music"
        playButton?.apply {
            contentDescription = if (activePlayer.isPlaying) "Jeda" else "Putar"
            setImageResource(
                if (activePlayer.isPlaying) R.drawable.ic_widget_pause
                else R.drawable.ic_widget_play,
            )
        }
        if (artwork != coverUrl) {
            coverUrl = artwork
            listOfNotNull(coverView, miniCoverView, bubbleCoverView).forEach { image ->
                if (artwork.isNullOrBlank()) {
                    image.setImageResource(R.drawable.ic_widget_play)
                    image.setColorFilter(islandInk)
                } else {
                    // Artwork asli tidak boleh ikut ter-tint placeholder.
                    image.clearColorFilter()
                    val request = ImageRequest.Builder(context)
                        .data(artwork)
                        .target(image)
                        .build()
                    context.imageLoader.enqueue(request)
                }
            }
        }
        when (mode) {
            IslandMode.BALL -> showBubble()
            IslandMode.MINI -> showMini()
            IslandMode.PILL -> {
                showPill()
                updateWindowPosition()
            }
        }
        // Ganti lagu saat pil kecil tampil: nama lagu dimunculkan lagi
        // lalu bergeser hilang, sesudahnya spotnya diisi baris lirik
        // aktif lagu baru (lihat showMiniTitle/updateMiniLyric). Di
        // mode bola ganti lagu TIDAK memunculkan pil kecil — user
        // eksplisit minimize, jadi cukup cover bola yang ter-update
        // sampai user tap bola. Penanda miniTitleShownTrackKey menjaga
        // fase nama tidak dimulai dua kali untuk lagu yang sama:
        // showMini() di atas bisa sudah memulainya pada render yang
        // sama (kembali dari Sembunyi/lockscreen tepat saat lagu
        // berganti), jadi di sini hanya lagu yang namanya belum pernah
        // tampil yang memicu showMiniTitle().
        val key = trackKey(item)
        if (key != lastTrackKey) {
            lastTrackKey = key
            observeLyricsForTrack(item.mediaId.takeIf { it.isNotBlank() })
            if (mode == IslandMode.MINI &&
                (MINI_TITLE_ALWAYS_VISIBLE || miniTitleShownTrackKey != key)
            ) {
                showMiniTitle()
            }
        } else if (lyricsJob?.isActive != true && (item.mediaId.isNotBlank() || lyricsTrackId == null)) {
            // Island dinyalakan lagi di tengah lagu yang sama, atau job
            // observasi sebelumnya berakhir karena error flow: mulai lagi
            // observasi untuk lagu ini. observeLyricsForTrack() sendiri
            // menjaga job yang masih aktif agar tidak diduplikasi.
            observeLyricsForTrack(item.mediaId.takeIf { it.isNotBlank() })
        }
        updateEqualizer()
        // Seek/pause/play/ganti lagu masuk lewat render(): baris lirik
        // dievaluasi ulang di sini (hanya berubah bila indeks baris
        // berubah) dan tick karaoke dijadwalkan ulang.
        updateMiniLyric(animate = true)
        scheduleLyricTick()
        // Brand placeholder lagu tanpa lirik: play memulai/melanjutkan
        // siklusnya; pause membatalkan kemunculan berikutnya dan
        // membiarkan brand yang sedang tampil bergeser hilang, tanpa
        // diulangi sampai diputar lagi (render() saat play yang
        // memulai lagi). Di mode selain pil kecil maybeStartBrandCycle
        // tidak melakukan apa-apa (brandEligible memeriksa mode).
        if (activePlayer.isPlaying) {
            maybeStartBrandCycle()
        } else {
            mainHandler.removeCallbacks(brandShowRunnable)
            brandShowScheduled = false
            if (brandShowing && !brandHiding) hideBrand()
        }
        updateProgress()
        if (view.parent == null) return
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.post(progressUpdater)
    }

    private fun createOverlay(): FrameLayout? {
        // The shell itself is the offset shadow plate. The card sits 4dp
        // above and left, keeping the shadow crisp with no blur or elevation.
        val shell = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            background = roundedRect(islandInk, islandCardCorner, islandInk, 0)
            // Tap di luar island saat pil besar tampil -> collapse satu
            // tingkat jadi pil kecil. FLAG_WATCH_OUTSIDE_TOUCH (dipasang
            // hanya saat pil besar tampil, lihat setOutsideTouchWatch)
            // memberi tahu window ini ada sentuhan di luar, sementara
            // FLAG_NOT_TOUCH_MODAL memastikan sentuhan itu tetap
            // diteruskan ke aplikasi di bawahnya — area sentuh island
            // tetap hanya sebesar island itu sendiri, bukan strip mati
            // ujung-ke-ujung.
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE &&
                    mode == IslandMode.PILL
                ) {
                    goToMini()
                }
                false
            }
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(8), dp(9), dp(8))
            background = roundedRect(NeoBrutalismPalette.Yellow.toArgb(), islandCardCorner, islandInk, 3)
            // Semua mode mulai tersembunyi supaya tidak berkedip sebelum
            // render() memilih mode yang tampil.
            visibility = View.GONE
        }
        pillView = card
        shell.addView(
            card,
            FrameLayout.LayoutParams(-2, -2).apply {
                rightMargin = dp(4)
                bottomMargin = dp(4)
            },
        )

        // Pil kecil ala dynamic island: nempel atas-tengah, isi hanya
        // cover + nama lagu (transient — muncul saat lagu mulai/ganti,
        // lalu bergeser masuk ke cover dan hilang; spotnya sesudah itu
        // diisi baris lirik aktif, atau brand "Pagaska Music" sesekali
        // bila lagu tidak punya lirik) + equalizer. NOL tombol di
        // sini; semua kontrol ada di pil besar. Tap -> pil besar,
        // swipe ke atas -> Sembunyi sampai lagu berikutnya. Tidak
        // di-drag.
        val mini = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(5), dp(9), dp(5))
            background = roundedRect(NeoBrutalismPalette.Yellow.toArgb(), 50, islandInk, 3)
            contentDescription = "Pagaska Island, ketuk untuk membuka kontrol musik"
            visibility = View.GONE
        }
        miniView = mini
        val miniCover = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_widget_play)
            setColorFilter(islandInk)
            background = roundedRect(islandPanel, 50, islandInk, 2)
            clipToOutline = true
            contentDescription = "Sampul album"
        }
        miniCoverView = miniCover
        mini.addView(miniCover, LinearLayout.LayoutParams(dp(28), dp(28)))
        miniTitleView = TextView(context).apply {
            text = "Pagaska Music"
            textSize = 13f
            maxLines = 1
            maxWidth = dp(140)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(islandInk)
            typeface = Typeface.DEFAULT_BOLD
        }
        mini.addView(
            miniTitleView,
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(7) },
        )
        // Baris lirik aktif karaoke, di spot yang sama dengan nama
        // lagu (sesudah nama bergeser hilang). Spot yang sama juga
        // dipakai brand "Pagaska Music" (berkala pada lagu tanpa
        // lirik, menetap selama jeda pada lagu berlirik). Lebar spot
        // tetap dibatasi 140dp seperti nama lagu, tapi TANPA
        // ellipsize: baris panjang digulir horizontal mengikuti kata
        // yang sedang dinyanyikan (updateKaraokeFrame), jadi tidak
        // ada isi yang dimakan "…". Mulai tersembunyi: fase nama
        // lagu dulu, baru lirik/brand.
        miniLyricView = TextView(context).apply {
            textSize = 13f
            maxLines = 1
            maxWidth = dp(140)
            ellipsize = null
            setHorizontallyScrolling(true)
            setTextColor(islandInk)
            typeface = Typeface.DEFAULT_BOLD
            visibility = View.GONE
        }
        mini.addView(
            miniLyricView,
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(7) },
        )
        val equalizer = EqualizerView(context, islandInk)
        equalizerView = equalizer
        mini.addView(
            equalizer,
            LinearLayout.LayoutParams(dp(20), dp(16)).apply { marginStart = dp(7) },
        )
        mini.setOnTouchListener { _, event -> handleMiniTouch(event) }
        // TalkBack: double-tap memanggil performClick() langsung ->
        // pil besar, tanpa mengganggu tap/swipe biasa.
        mini.setOnClickListener { goToPill() }
        shell.addView(
            mini,
            FrameLayout.LayoutParams(-2, -2).apply {
                rightMargin = dp(4)
                bottomMargin = dp(4)
            },
        )

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val cover = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_widget_play)
            setColorFilter(islandInk)
            background = roundedRect(islandPanel, islandCoverCorner, islandInk, 2)
            clipToOutline = true
            contentDescription = "Sampul album"
        }
        coverView = cover
        topRow.addView(cover, LinearLayout.LayoutParams(dp(42), dp(42)))

        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(7), 0)
        }
        titleView = TextView(context).apply {
            text = "Pagaska Music"
            textSize = 13f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(islandInk)
            typeface = Typeface.DEFAULT_BOLD
        }
        artistView = TextView(context).apply {
            text = "Sedang diputar"
            textSize = 10f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.rgb(45, 45, 45))
        }
        labels.addView(titleView)
        labels.addView(artistView)
        topRow.addView(labels, LinearLayout.LayoutParams(dp(124), dp(42)))

        previousButton = islandButton(
            R.drawable.ic_widget_skip_previous,
            "Sebelumnya",
            dp(34),
        ) { player?.seekToPreviousMediaItem() }
        playButton = islandButton(
            R.drawable.ic_widget_pause,
            "Putar atau jeda",
            dp(38),
        ) {
            player?.let { if (it.isPlaying) it.pause() else it.play() }
            render()
        }
        // Dulu satu tombol panah-bawah generik tanpa label terlihat; kini
        // dua aksi eksplisit, masing-masing dengan label teks di bawah ikon:
        // gelembung = jadi bubble (musik tetap berjalan), X = sembunyikan
        // Island sampai lagu berikutnya (musik tetap berjalan).
        minimizeButton = islandDrawableButton(
            bubbleIconDrawable(),
            "Jadi bubble — musik tetap berjalan",
            dp(28),
        ) { goToBall() }
        hideButton = islandButton(
            R.drawable.close,
            "Sembunyikan Island sampai lagu berikutnya",
            dp(28),
        ) { hideIslandUntilNextTrack() }
        nextButton = islandButton(
            R.drawable.ic_widget_skip_next,
            "Berikutnya",
            dp(34),
        ) { player?.seekToNextMediaItem() }
        // Baris atas pil besar: cover + judul/artis + minimize-jadi-bola
        // + Sembunyi. Transport TIDAK di baris ini (dan tidak ada di
        // bola/pil kecil sama sekali) — prev/play/next ada di baris
        // transport di bawah seek bar, hanya di pil besar ini.
        topRow.addView(labeledColumn(minimizeButton, "Bubble"))
        topRow.addView(labeledColumn(hideButton, "Sembunyi"))
        card.addView(topRow)

        val details = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(6), dp(2), 0)
        }
        elapsedView = timeLabel("0:00")
        durationView = timeLabel("0:00")
        details.addView(elapsedView)

        progressView = SeekBar(context).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(islandInk)
            progressBackgroundTintList = ColorStateList.valueOf(Color.argb(90, 0, 0, 0))
            thumbTintList = ColorStateList.valueOf(islandInk)
            setPadding(0, 0, 0, 0)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) elapsedView?.text = formatTime(
                        ((player?.duration?.coerceAtLeast(0L) ?: 0L) * progress / 1000L),
                    )
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    userSeeking = true
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    val duration = player?.duration ?: 0L
                    if (duration > 0L) player?.seekTo(duration * seekBar.progress / 1000L)
                    userSeeking = false
                    updateProgress()
                }
            })
        }
        details.addView(
            progressView,
            LinearLayout.LayoutParams(0, dp(28), 1f).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            },
        )
        details.addView(durationView)
        card.addView(details)

        val transportRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, 0)
        }
        transportRow.addView(previousButton)
        transportRow.addView(playButton)
        transportRow.addView(nextButton)
        card.addView(transportRow, LinearLayout.LayoutParams(-1, -2))

        // Pil besar paten di tengah-atas dan tidak bisa digeser
        // (keputusan Vex 19 Des): sentuhan di kartu hanya untuk
        // swipe ke atas -> Sembunyi. Tombol dan SeekBar adalah
        // child yang mengonsumsi sentuhannya sendiri, jadi gestur
        // ini tidak mengganggu kontrol.
        card.setOnTouchListener { _, event -> handlePillTouch(event) }

        // Aksesibilitas (TalkBack): OnTouchListener yang mengembalikan
        // true mematikan OnClickListener untuk sentuhan, tapi TalkBack
        // double-tap memanggil performClick() langsung — listener ini
        // hanya hidup lewat jalur itu, jadi collapse pil besar jadi pil
        // kecil tetap bisa diakses tanpa mengganggu drag/tap biasa.
        // (Bola -> pil kecil lewat OnClickListener bola di showBubble,
        // pil kecil -> pil besar lewat OnClickListener pil kecil.)
        card.setOnClickListener { goToMini() }

        val layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(6)
            setTitle("PagaskaIsland")
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        params = layoutParams
        return runCatching {
            windowManager.addView(shell, layoutParams)
            shell
        }.getOrElse {
            params = null
            null
        }
    }

    /**
     * Minimize eksplisit jadi bola. Pilihan ini dipersist
     * (`minimized=true`): ganti lagu TIDAK memunculkan pil kecil,
     * Island tetap bola (cover ter-update) sampai user tap bola.
     */
    private fun goToBall() {
        mode = IslandMode.BALL
        islandPrefs.edit().putBoolean("minimized", true).apply()
        root?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        showBubble()
    }

    /**
     * Ke pil kecil (state istirahat): dari bola (tap), atau collapse
     * satu tingkat dari pil besar (tap luar / TalkBack).
     */
    private fun goToMini() {
        mode = IslandMode.MINI
        islandPrefs.edit().putBoolean("minimized", false).apply()
        root?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        showMini()
    }

    /** Ke pil besar (semua kontrol): dari pil kecil (tap). */
    private fun goToPill() {
        mode = IslandMode.PILL
        islandPrefs.edit().putBoolean("minimized", false).apply()
        root?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        showPill()
        updateWindowPosition()
    }

    /**
     * Sembunyi: tombol Sembunyi di pil besar, atau swipe ke atas dari
     * pil kecil/pil besar (keputusan Vex 16 Des — satu usapan, tanpa
     * perlu membuka pil besar dan menekan tombol). Island hanya
     * disembunyikan sampai lagu berikutnya. Musik sengaja TIDAK
     * dijeda/dihentikan dan setting Island (PagaskaIslandEnabledKey)
     * TIDAK dimatikan — hanya overlay yang dilepas dan kunci lagu saat
     * ini disimpan. render() menampilkan Island lagi begitu lagu
     * berganti (kunci tidak cocok), sebagai pil kecil dengan fase nama
     * lagu baru seperti biasa.
     */
    private fun hideIslandUntilNextTrack() {
        val item = player?.currentMediaItem ?: return
        root?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        // Kembali di lagu berikutnya sebagai pil kecil (state
        // istirahat), bukan bola dan bukan langsung pil besar.
        mode = IslandMode.MINI
        islandPrefs.edit()
            .putString("hidden_track_key", trackKey(item))
            .putInt("hidden_window_index", player?.currentMediaItemIndex ?: -1)
            .putLong("hidden_position_ms", player?.currentPosition ?: -1L)
            .putBoolean("minimized", false)
            .apply()
        removeOverlay()
        Toast.makeText(
            context,
            "Island disembunyikan sampai lagu berikutnya — musik tetap berjalan",
            Toast.LENGTH_LONG,
        ).show()
    }

    /** Identitas lagu untuk kunci sembunyi: mediaId, atau judul + artis bila kosong. */
    private fun trackKey(item: MediaItem): String =
        item.mediaId.takeIf { it.isNotBlank() }
            ?: listOfNotNull(
                item.mediaMetadata.title?.toString(),
                item.mediaMetadata.artist?.toString(),
            ).joinToString(" — ").takeIf { it.isNotBlank() } ?: "unknown"

    /**
     * Pasang/lepas FLAG_WATCH_OUTSIDE_TOUCH: hanya saat pil besar
     * tampil, tap di luar island perlu collapse jadi pil kecil. Di
     * mode bola/pil kecil flag dilepas supaya sentuhan di luar tidak
     * menghasilkan event apa pun ke window ini. FLAG_NOT_TOUCH_MODAL
     * selalu terpasang, jadi sentuhan di luar tetap diteruskan ke
     * aplikasi di bawahnya.
     */
    private fun setOutsideTouchWatch(watch: Boolean) {
        val window = params ?: return
        val flag = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        window.flags = if (watch) window.flags or flag else window.flags and flag.inv()
    }

    /**
     * Satu-satunya animasi transisi antar mode: scale 0,92 -> 1 dan
     * alpha 0 -> 1 selama 260ms. Sengaja TANPA transisi bounds
     * framework (ChangeBounds) di window overlay WRAP_CONTENT:
     * transisi itu men-suppress layout root dan
     * melawan resize window oleh WindowManager, dan bila ter-cancel
     * di tengah (render() event player berikutnya) root/window bisa
     * tertinggal lebih lebar dari pil kecil — kelebihan lebarnya
     * tampil sebagai pelat shadow ink hitam kosong di kanan pil.
     * Di sini ukuran window berubah sekali saat visibilitas di-swap,
     * lalu hanya transform view yang bergerak.
     *
     * Pivot di jangkar mode tujuan: pil besar/kecil tumbuh dari
     * atas-tengah ([anchorTop]), bola dari tengahnya. Pivot dihitung
     * ulang tiap frame dari ukuran view terkini karena view yang baru
     * di-swap bisa belum ter-layout (width/height masih ukuran mode
     * sebelumnya atau 0).
     */
    private fun animateModeIn(view: View, anchorTop: Boolean) {
        cancelModeAnimation()
        view.alpha = 0f
        view.scaleX = 0.92f
        view.scaleY = 0.92f
        view.pivotX = view.width / 2f
        view.pivotY = if (anchorTop) 0f else view.height / 2f
        modeAnimatorView = view
        modeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                view.pivotX = view.width / 2f
                view.pivotY = if (anchorTop) 0f else view.height / 2f
                view.alpha = f
                val scale = 0.92f + 0.08f * f
                view.scaleX = scale
                view.scaleY = scale
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    resetModeAnimationState(view)
                }

                override fun onAnimationCancel(animation: Animator) {
                    resetModeAnimationState(view)
                }
            })
            start()
        }
    }

    /** Kembalikan alpha/scale/pivot view mode ke keadaan istirahat. */
    private fun resetModeAnimationState(view: View) {
        view.alpha = 1f
        view.scaleX = 1f
        view.scaleY = 1f
        view.pivotX = view.width / 2f
        view.pivotY = view.height / 2f
        if (modeAnimatorView === view) {
            modeAnimator = null
            modeAnimatorView = null
        }
    }

    /**
     * Batalkan animasi mode yang sedang jalan (pindah mode lagi
     * sebelum selesai, atau overlay dilepas) dan pulihkan view-nya,
     * supaya tidak ada mode yang tertinggal transparan/mengecil.
     */
    private fun cancelModeAnimation() {
        val animator = modeAnimator ?: return
        val view = modeAnimatorView
        modeAnimator = null
        modeAnimatorView = null
        // Listener dilepas sebelum cancel supaya reset hanya terjadi
        // sekali, eksplisit di bawah.
        animator.removeAllListeners()
        animator.cancel()
        view?.let { resetModeAnimationState(it) }
    }

    private fun showPill() {
        val transition = showingMode != IslandMode.PILL
        showingMode = IslandMode.PILL
        setOutsideTouchWatch(true)
        cancelMiniTextAnimations()
        mainHandler.removeCallbacks(lyricTickRunnable)
        root?.background = roundedRect(islandInk, islandCardCorner, islandInk, 0)
        pillView?.visibility = View.VISIBLE
        miniView?.visibility = View.GONE
        bubbleView?.visibility = View.GONE
        // render() memanggil ini tiap event player; animasi masuk hanya
        // saat benar-benar pindah mode, bukan tiap render.
        if (transition) pillView?.let { animateModeIn(it, anchorTop = true) }
        // Semua jalur masuk pil besar (tap pil kecil, kembali dari
        // lockscreen, rotasi) selalu paten tengah-atas.
        updateWindowPosition()
        updateEqualizer()
        root?.post { root?.let { view -> params?.let { runCatching { windowManager.updateViewLayout(view, it) } } } }
    }

    private fun showMini() {
        val transition = showingMode != IslandMode.MINI
        showingMode = IslandMode.MINI
        setOutsideTouchWatch(false)
        root?.background = roundedRect(islandInk, 50, islandInk, 0)
        pillView?.visibility = View.GONE
        bubbleView?.visibility = View.GONE
        miniView?.visibility = View.VISIBLE
        if (transition) {
            miniView?.let { animateModeIn(it, anchorTop = true) }
            // Masuk mode pil kecil: nama lagu hanya muncul transient
            // bila lagu ini belum pernah diumumkan (lagu baru mulai/
            // berganti selagi bola/pil besar/Sembunyi). Lagu yang sama
            // yang namanya sudah pernah tampil langsung kembali ke
            // baris lirik aktif, tanpa fase nama yang mengusir lirik
            // sesaat (keluhan Vex dari tes HP 16 Des).
            val key = player?.currentMediaItem?.let { trackKey(it) }
            if (!MINI_TITLE_ALWAYS_VISIBLE && key != null &&
                key == miniTitleShownTrackKey
            ) {
                resumeMiniLyricPhase()
            } else {
                showMiniTitle()
            }
        }
        positionMiniPill()
        updateEqualizer()
        // Pengaman resize meniru showPill(): positionMiniPill() di atas
        // memanggil updateViewLayout sinkron sebelum layout pass hasil
        // swap visibilitas, jadi jadwalkan satu requestLayout +
        // updateViewLayout susulan sesudah layout berikutnya supaya
        // root/window menyusut ke ukuran pil kecil yang sah (tanpa
        // ini lebar sisa mode sebelumnya bisa tertinggal sebagai
        // pelat hitam). Aman bila overlay sudah dilepas/diganti
        // selagi runnable mengantre: root/params dibaca ulang dan
        // view yang belum terpasang dilewati.
        root?.post {
            val view = root ?: return@post
            if (!view.isAttachedToWindow) return@post
            view.requestLayout()
            params?.let { runCatching { windowManager.updateViewLayout(view, it) } }
        }
    }

    /**
     * Pil kecil nempel atas-tengah di bawah status bar/cutout, seperti
     * dynamic island referensi. Tidak di-drag dan tidak mengikuti
     * preset posisi (preset posisi tidak berlaku untuk pil mana pun). Gravity CENTER_HORIZONTAL menjaga pil tetap di tengah
     * saat lebarnya berubah karena nama lagu muncul/bergeser hilang.
     */
    private fun positionMiniPill() {
        val view = root ?: return
        val window = params ?: return
        val area = PagaskaIslandGeometry.read(context, windowManager, view)
        window.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        window.x = 0
        window.y = area.topClearancePx(dp(12))
        runCatching { windowManager.updateViewLayout(view, window) }
    }

    /**
     * Nama lagu pil kecil bersifat transient (keputusan Vex): muncul
     * SEKALI per lagu, saat lagu mulai/berganti — atau, bila lagu
     * berganti selagi bola/pil besar/Sembunyi, saat pertama masuk pil
     * kecil sesudahnya. Tampil selama [MINI_TITLE_VISIBLE_MS], lalu
     * bergeser masuk ke arah cover art dan menghilang ke daerah cover
     * (bukan fade di tempat). Sesudah itu spot yang sama diisi baris
     * lirik aktif (lihat updateMiniLyric) sampai lagu berikutnya
     * memunculkan nama lagi. Masuk pil kecil lagi untuk lagu yang sama
     * tidak mengulang fase ini (lihat resumeMiniLyricPhase).
     */
    private fun showMiniTitle() {
        val title = miniTitleView ?: return
        // Tandai sejak fase dimulai, bukan sesudah nama hilang: bila
        // user pindah ke pil besar/bola di tengah fase nama lalu
        // kembali, nama lagu ini sudah pernah tampil, jadi langsung
        // lirik. Kunci dibaca dari item player terkini — render()
        // memanggil showMini() sebelum lastTrackKey diperbarui.
        player?.currentMediaItem?.let { miniTitleShownTrackKey = trackKey(it) }
        cancelMiniTextAnimations()
        // Fase nama lagu baru: brand lagu tanpa lirik boleh muncul
        // lagi sebagai kemunculan pertama sesudah nama bergeser hilang.
        brandShownSinceTitleDone = false
        // Fase nama lagu mengambil spot teks pil kecil; baris lirik
        // menunggu sampai nama bergeser hilang (onMiniTitleDone).
        miniTitleDone = false
        mainHandler.removeCallbacks(lyricTickRunnable)
        hideMiniLyric(animate = false)
        currentLyricIndex = -2
        miniSpot = MiniSpot.NONE
        karaokeSungChars = -1
        if (!MINI_TITLE_ALWAYS_VISIBLE && MINI_TITLE_VISIBLE_MS <= 0L) {
            // Selalu bersih: nama tidak pernah ditampilkan, spot teks
            // langsung untuk baris lirik aktif.
            title.visibility = View.GONE
            title.translationX = 0f
            title.alpha = 1f
            onMiniTitleDone()
            return
        }
        animateMiniTextIn(title)
        if (!MINI_TITLE_ALWAYS_VISIBLE) {
            scheduleMiniTitleFade()
        }
        // MINI_TITLE_ALWAYS_VISIBLE: nama tidak pernah pergi, jadi
        // spot teks tidak pernah bebas untuk lirik (miniTitleDone
        // tetap false) — pilihan sadar, lihat PATCHES.md.
    }

    /**
     * Jadwalkan nama lagu bergeser hilang. Batasnya [MINI_TITLE_VISIBLE_MS],
     * tetapi fase nama tidak boleh menelan baris lirik pertama: bila baris
     * layak pertama mulai lebih cepat dari itu (intro pendek), nama pergi
     * lebih awal supaya barisnya tampil tepat waktu, dengan lantai
     * [MINI_TITLE_MIN_VISIBLE_MS] supaya nama tetap sempat terbaca.
     * Dipanggil lagi saat lirik selesai dimuat di tengah fase nama.
     */
    private fun scheduleMiniTitleFade() {
        mainHandler.removeCallbacks(miniTitleFadeRunnable)
        var delayMs = MINI_TITLE_VISIBLE_MS
        val firstLine = lyricsLines.firstOrNull { isDisplayableLyricText(it.text) }
        val activePlayer = player
        if (firstLine != null && activePlayer != null) {
            val positionMs = activePlayer.currentPosition + lyricsOffsetMs
            val untilFirstLineMs = firstLine.time - positionMs
            if (untilFirstLineMs < delayMs) {
                // Slide-out takes ~380ms; start it so the lyric spot is
                // free as the first line begins.
                delayMs = (untilFirstLineMs - 380L).coerceAtLeast(MINI_TITLE_MIN_VISIBLE_MS)
            }
        }
        mainHandler.postDelayed(miniTitleFadeRunnable, delayMs)
    }

    /**
     * Masuk pil kecil untuk lagu yang namanya sudah pernah tampil:
     * lewati fase nama, spot teks langsung untuk baris lirik aktif
     * (atau brand sesekali pada lagu tanpa lirik). Brand tidak dipicu
     * seketika di luar siklusnya — brandShownSinceTitleDone sengaja
     * tidak direset di sini, jadi maybeStartBrandCycle() di
     * onMiniTitleDone() melanjutkan siklus yang ada: kemunculan
     * pertama yang memang belum sempat tampil boleh langsung, yang
     * sudah pernah tampil menunggu jeda pengulangan seperti biasa.
     */
    private fun resumeMiniLyricPhase() {
        cancelMiniTextAnimations()
        miniTitleView?.visibility = View.GONE
        // Paksa evaluasi baris lirik dari nol: teks lirik yang
        // tertinggal di view bisa basi (lagu jalan terus selagi pil
        // besar/bola), dan menyembunyikannya dulu membuat baris aktif
        // masuk dari arah cover seperti kemunculan biasa.
        hideMiniLyric(animate = false)
        currentLyricIndex = -2
        miniSpot = MiniSpot.NONE
        karaokeSungChars = -1
        onMiniTitleDone()
    }

    /**
     * Pulihkan teks pil kecil ke keadaan istirahat: marginStart
     * penuh, alpha penuh, tanpa geser. Lebar TIDAK disentuh di sini:
     * lebar spot lirik/brand dipasang eksplisit per isi oleh
     * setMiniSpotText/showBrand (dibatasi 140dp) dan lebar nama lagu
     * tidak pernah eksplisit, jadi memulihkan lebar ke WRAP_CONTENT
     * justru membuat baris karaoke panjang melar melewati batas.
     * Dipakai sesudah animasi selesai DAN saat animasi dibatalkan
     * (cancelMiniTextAnimations), supaya tidak ada alpha/geser sisa
     * yang membuat teks setengah transparan menetap.
     */
    private fun restoreMiniTextLayout(view: TextView) {
        val params = view.layoutParams
        // Sudah pulih: jangan sentuh layoutParams, supaya pemanggilan
        // berulang dari render()/cancel tidak memicu layout pass baru.
        if ((params !is LinearLayout.LayoutParams || params.marginStart == dp(7)) &&
            view.alpha == 1f && view.translationX == 0f && view.translationY == 0f
        ) {
            return
        }
        view.layoutParams = params.apply {
            if (this is LinearLayout.LayoutParams) marginStart = dp(7)
        }
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
    }

    /**
     * Hentikan animator teks bersama tanpa memicu listener-nya
     * (onAnimationEnd animasi geser hilang memanggil onDone, yang
     * tidak boleh jalan saat animasi dibatalkan karena pindah
     * mode/ganti lagu). Pemanggil memulihkan layout teksnya sendiri
     * lewat restoreMiniTextLayout.
     */
    private fun stopMiniTextAnimator() {
        miniTextAnimator?.removeAllListeners()
        miniTextAnimator?.cancel()
        miniTextAnimator = null
    }

    /**
     * Teks pil kecil (nama lagu / baris lirik / brand) muncul dari
     * arah cover: lebar alaminya dipasang SEKALI di awal (satu resize
     * window), lalu hanya alpha + translationX yang bergerak. Lebar
     * tidak lagi dianimasikan per frame — itu memaksa measure/layout
     * + resize/reposisi window overlay WRAP_CONTENT tiap frame dan
     * membuat animasi patah-patah.
     */
    private fun animateMiniTextIn(view: TextView) {
        view.animate().cancel()
        stopMiniTextAnimator()
        restoreMiniTextLayout(view)
        view.visibility = View.VISIBLE
        view.alpha = 0f
        view.translationX = -dp(16).toFloat()
        miniTextAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                view.translationX = -dp(16) * (1f - f)
                view.alpha = f
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    restoreMiniTextLayout(view)
                }

                override fun onAnimationCancel(animation: Animator) {
                    restoreMiniTextLayout(view)
                }
            })
            start()
        }
    }

    /**
     * Fase nama lagu selesai: spot teks pil kecil bebas, baris lirik
     * aktif boleh tampil dan tick karaoke mulai jalan.
     */
    private fun onMiniTitleDone() {
        miniTitleDone = true
        updateMiniLyric(animate = true)
        scheduleLyricTick()
        // Lagu tanpa lirik: spot yang baru bebas diisi brand
        // placeholder (kemunculan pertama), bukan dibiarkan sunyi.
        maybeStartBrandCycle()
    }

    /**
     * Teks pil kecil bergeser masuk ke arah cover art dan
     * menghilang ke daerah cover: geser kiri + memudar bersamaan,
     * sehingga terlihat tersedot masuk ke cover, bukan fade di
     * tempat. Lebar teks DIPERTAHANKAN selama geser (hanya
     * translationX/alpha yang bergerak, tanpa resize window per
     * frame); pil menyusut sekali saat teks jadi GONE di akhir.
     * Dipakai nama lagu (fadeOutMiniTitle) dan brand placeholder
     * (hideBrand) supaya animasinya sama. [onDone] dipanggil
     * sesudah teks benar-benar hilang (atau langsung bila teks
     * memang tidak tampil); pembatalan lewat stopMiniTextAnimator
     * melepas listener dulu, jadi [onDone] tidak ikut terpanggil
     * dan pemanggil memulihkan layout lewat restoreMiniTextLayout.
     */
    private fun slideMiniTextIntoCover(view: TextView, onDone: () -> Unit) {
        view.animate().cancel()
        stopMiniTextAnimator()
        val startWidth = view.width
        if (startWidth <= 0 || view.visibility != View.VISIBLE) {
            view.visibility = View.GONE
            restoreMiniTextLayout(view)
            onDone()
            return
        }
        // Jarak geser: cukup sampai pusat teks mencapai daerah cover
        // (cover 28dp + margin 7dp di kiri teks).
        val slidePx = dp(35) + startWidth * 0.45f
        miniTextAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380L
            interpolator = AccelerateInterpolator(1.1f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                view.translationX = -slidePx * f
                view.alpha = 1f - f * f
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    // GONE dulu, baru pulihkan lebar/alpha: satu resize
                    // window di akhir, bukan per frame.
                    view.visibility = View.GONE
                    restoreMiniTextLayout(view)
                    onDone()
                }
            })
            start()
        }
    }

    /**
     * Nama lagu bergeser hilang ke cover; sesudahnya spot teks bebas
     * untuk baris lirik aktif — atau brand placeholder pada lagu
     * tanpa lirik (onMiniTitleDone).
     */
    private fun fadeOutMiniTitle() {
        val title = miniTitleView ?: return
        if (mode != IslandMode.MINI) return
        slideMiniTextIntoCover(title) { onMiniTitleDone() }
    }

    /**
     * Siklus brand berkala hanya untuk lagu yang benar-benar tidak
     * punya lirik yang bisa dipakai: hasil database sudah tiba
     * (lyricsResolved) dan tidak ada satu pun baris lirik yang
     * layak tampil. Lagu berlirik tidak pernah eligible untuk
     * siklus ini — jeda antar bait/intro/outro-nya diisi brand
     * menetap oleh updateMiniLyric (MiniSpot.GAP_BRAND).
     */
    private fun brandEligible(): Boolean =
        mode == IslandMode.MINI && miniTitleDone && lyricsResolved &&
            !hasUsableLyrics() && BRAND_PLACEHOLDER_VISIBLE_MS > 0L

    /**
     * Mulai/lanjutkan siklus brand bila eligible dan lagu diputar.
     * Kemunculan pertama sesudah nama lagu hilang tampil langsung;
     * kemunculan berikutnya dijadwalkan sesudah jeda pil bersih
     * [BRAND_PLACEHOLDER_REPEAT_MS]. Idempoten: aman dipanggil dari
     * render() tiap event player. Pause tidak memulai siklus —
     * render() saat play yang mencoba lagi.
     */
    private fun maybeStartBrandCycle() {
        if (!brandEligible() || brandShowing || brandShowScheduled) return
        if (player?.isPlaying != true) return
        if (!brandShownSinceTitleDone) {
            showBrand()
        } else if (BRAND_PLACEHOLDER_REPEAT_MS > 0L) {
            brandShowScheduled = true
            mainHandler.postDelayed(brandShowRunnable, BRAND_PLACEHOLDER_REPEAT_MS)
        }
        // BRAND_PLACEHOLDER_REPEAT_MS <= 0: brand hanya muncul sekali
        // sesudah nama lagu, tidak diulangi.
    }

    /**
     * Tampilkan brand di spot teks yang sama dengan baris lirik
     * (miniLyricView), muncul dari arah cover seperti nama lagu,
     * lalu jadwalkan bergeser hilang sesudah
     * [BRAND_PLACEHOLDER_VISIBLE_MS].
     */
    private fun showBrand() {
        val view = miniLyricView ?: return
        if (!brandEligible() || player?.isPlaying != true) return
        brandShowing = true
        brandHiding = false
        brandShownSinceTitleDone = true
        miniSpot = MiniSpot.NONE
        karaokeSungChars = -1
        view.scrollTo(0, 0)
        karaokeScrollPx = 0f
        view.text = "Pagaska Music"
        view.layoutParams = view.layoutParams.apply {
            width = LinearLayout.LayoutParams.WRAP_CONTENT
            if (this is LinearLayout.LayoutParams) marginStart = dp(7)
        }
        animateMiniTextIn(view)
        mainHandler.removeCallbacks(brandHideRunnable)
        mainHandler.postDelayed(brandHideRunnable, BRAND_PLACEHOLDER_VISIBLE_MS)
    }

    /**
     * Brand bergeser masuk ke cover dan hilang (animasi yang sama
     * dengan nama lagu), lalu kemunculan berikutnya dijadwalkan
     * sesudah jeda pil bersih. Bila lagu dijeda di tengah tampil,
     * render() memanggil ini juga: brand bergeser hilang dan tidak
     * diulangi sampai diputar lagi.
     */
    private fun hideBrand() {
        mainHandler.removeCallbacks(brandHideRunnable)
        val view = miniLyricView
        if (view == null || !brandShowing || brandHiding) {
            if (view == null) {
                brandShowing = false
                brandHiding = false
            }
            return
        }
        brandHiding = true
        slideMiniTextIntoCover(view) {
            brandShowing = false
            brandHiding = false
            maybeStartBrandCycle()
        }
    }

    /**
     * Batalkan siklus brand tanpa menyentuh view (spot teks
     * diarbitrasi pemanggil, mis. baris lirik yang baru tiba
     * mengambil alih spot lewat updateMiniLyric).
     */
    private fun cancelBrandCycle() {
        mainHandler.removeCallbacks(brandShowRunnable)
        mainHandler.removeCallbacks(brandHideRunnable)
        brandShowScheduled = false
        brandShowing = false
        brandHiding = false
    }

    private fun cancelMiniTextAnimations() {
        mainHandler.removeCallbacks(miniTitleFadeRunnable)
        // Tick karaoke ikut berhenti: jalur yang kembali ke fase
        // lirik (onMiniTitleDone) menjadwalkannya lagi.
        mainHandler.removeCallbacks(lyricTickRunnable)
        // Siklus brand ikut dibatalkan: fungsi ini dipanggil saat
        // meninggalkan pil kecil (bola/pil besar/overlay dilepas),
        // saat fase nama lagu baru dimulai, dan saat masuk pil kecil
        // langsung ke lirik (resumeMiniLyricPhase, yang sesudahnya
        // menjadwal ulang siklus brand), jadi tidak ada kemunculan
        // brand yang tertinggal terjadwal di mode lain.
        cancelBrandCycle()
        // Listener dilepas sebelum cancel supaya onAnimationEnd
        // (yang memicu onMiniTitleDone) tidak ikut terpanggil saat
        // animasi dibatalkan karena pindah mode/ganti lagu.
        stopMiniTextAnimator()
        miniTitleView?.animate()?.cancel()
        miniLyricView?.animate()?.cancel()
        // Pulihkan lebar/margin/alpha/geser judul dan lirik (brand
        // berbagi miniLyricView) supaya pembatalan di tengah animasi
        // tidak meninggalkan lebar eksplisit atau alpha setengah
        // yang membuat pil terlalu lebar/transparan menetap.
        miniTitleView?.let { restoreMiniTextLayout(it) }
        miniLyricView?.let { restoreMiniTextLayout(it) }
    }

    /**
     * Amati lirik lagu yang sedang diputar dari database lokal (tabel
     * lyrics, kunci = mediaId lagu, sama dengan kunci yang dipakai
     * MusicService/Player). Island TIDAK mem-fetch lirik sendiri:
     * yang ditampilkan hanya lirik yang sudah ada di database
     * (di-fetch MusicService saat ShowLyrics aktif, atau pernah
     * dibuka user di player/lockscreen). Tidak ada baris /
     * LYRICS_NOT_FOUND / lirik tanpa timestamp (ter-parse jadi list
     * kosong) = tidak ada lirik yang bisa dipakai: pil kecil bersih
     * diselingi brand placeholder sesekali (maybeStartBrandCycle).
     * Fail-open di semua jalur: error baca/parse tidak mengganggu
     * pemutaran. Baris kredit sudah disaring LyricsHelper sebelum
     * disimpan, jadi tidak perlu disaring lagi di sini. Offset lirik
     * per lagu (lyricsOffset) ikut diamati supaya baris aktif sama
     * dengan yang ditampilkan player.
     */
    private fun observeLyricsForTrack(mediaId: String?) {
        // A completed/failed job is not an active observation, even when
        // it still points at this track: allow it to be restarted.
        if (mediaId == lyricsTrackId && lyricsJob?.isActive == true) return
        lyricsJob?.cancel()
        lyricsJob = null
        // "" = lagu tanpa mediaId (tidak ada lirik untuk diamati),
        // dibedakan dari null = belum mengamati apa pun.
        lyricsTrackId = mediaId ?: ""
        lyricsLines = emptyList()
        lyricsOffsetMs = 0L
        currentLyricIndex = -2
        miniSpot = MiniSpot.NONE
        karaokeSungChars = -1
        karaokeCacheIndex = -2
        lyricsResolved = false
        if (mediaId.isNullOrBlank()) {
            // Tanpa mediaId tidak ada lirik yang bisa diamati:
            // "tidak ada lirik" sudah pasti, jadi brand boleh jalan
            // sesudah nama lagu hilang (onMiniTitleDone).
            lyricsResolved = true
            updateMiniLyric(animate = false)
            return
        }
        lyricsJob = scope.launch {
            combine(
                context.database.lyrics(mediaId),
                context.database.song(mediaId),
            ) { entity, song ->
                Triple(
                    entity,
                    song?.song?.lyricsOffset ?: 0,
                    (song?.song?.duration ?: -1).toLong() * 1000L,
                )
            }.catch {
                // Fail-open: gagal baca database = pil kecil bersih.
                // Clear the dead job's identity so the next render() for
                // this same track can start a fresh observation instead
                // of being blocked forever by a non-null completed job.
                if (lyricsTrackId == mediaId) {
                    lyricsJob = null
                    lyricsTrackId = null
                    lyricsResolved = true
                    updateMiniLyric(animate = false)
                    maybeStartBrandCycle()
                }
            }.collect { (entity, offset, songDurationMs) ->
                val parsed = withContext(Dispatchers.Default) {
                    runCatching {
                        val raw = entity?.lyrics
                        if (raw.isNullOrBlank() || raw == LyricsEntity.LYRICS_NOT_FOUND) {
                            emptyList()
                        } else {
                            // Plain YouTube Music lyrics have no
                            // timestamps: estimate line times from
                            // the song duration so the pill shows
                            // the line as it is sung (approximately)
                            // instead of never showing lyrics at all.
                            val durationMs = songDurationMs.takeIf { it > 0L }
                                ?: (player?.duration ?: 0L)
                            LyricsUtils.parseLyricsOrEstimate(raw, durationMs)
                        }
                    }.getOrDefault(emptyList())
                }
                // Lagu bisa sudah berganti selagi parsing di latar.
                if (lyricsTrackId != mediaId) return@collect
                lyricsLines = parsed
                lyricsOffsetMs = offset.toLong()
                lyricsResolved = true
                currentLyricIndex = -2
                karaokeSungChars = -1
                karaokeCacheIndex = -2
                // Lirik yang bisa dipakai tiba (mis. baru selesai
                // di-fetch di tengah lagu): brand menyerah, spot teks
                // diambil alih baris lirik di updateMiniLyric.
                if (hasUsableLyrics()) cancelBrandCycle()
                // Lyrics arriving mid title-phase may pull the title's
                // exit earlier so the first line is not swallowed.
                if (!miniTitleDone && mode == IslandMode.MINI && hasUsableLyrics()) {
                    scheduleMiniTitleFade()
                }
                updateMiniLyric(animate = true)
                scheduleLyricTick()
                // Hasil database tiba sesudah nama lagu hilang dan
                // ternyata tidak ada lirik: siklus brand mulai dari
                // sini. Bila nama belum hilang, onMiniTitleDone yang
                // memulainya (panggilan ini tidak melakukan apa-apa).
                maybeStartBrandCycle()
            }
        }
    }

    private fun stopObservingLyrics() {
        lyricsJob?.cancel()
        lyricsJob = null
        lyricsTrackId = null
        lyricsLines = emptyList()
        lyricsOffsetMs = 0L
        currentLyricIndex = -2
        miniSpot = MiniSpot.NONE
        karaokeSungChars = -1
        karaokeCacheIndex = -2
        lyricsResolved = false
        cancelBrandCycle()
        mainHandler.removeCallbacks(lyricTickRunnable)
    }

    /**
     * Baris kosong (jeda antar bait) dan baris simbol saja
     * (instrumental, mis. "♪") tidak layak tampil di pil kecil.
     */
    private fun isDisplayableLyricText(text: String): Boolean {
        val trimmed = text.trim()
        return trimmed.isNotEmpty() && !trimmed.all { it in "♪♫•·-— " }
    }

    /** Teks baris lirik yang layak tampil; null = pil bersih. */
    private fun lyricTextAt(index: Int): String? {
        val text = lyricsLines.getOrNull(index)?.text?.trim() ?: return null
        return if (isDisplayableLyricText(text)) text else null
    }

    /**
     * Lagu punya lirik yang bisa dipakai di pil kecil: ada minimal
     * satu baris tersinkron yang layak tampil. Lirik tanpa timestamp
     * ter-parse jadi list kosong, dan lirik yang semua barisnya
     * kosong/simbol saja juga dihitung tidak usable — keduanya
     * membuat spot teks kosong sepanjang lagu, jadi brand berkala
     * yang mengisinya sesekali. Sebaliknya, satu baris layak saja
     * cukup membuat siklus brand berkala tidak pernah jalan; jeda
     * lagu berlirik diisi brand menetap oleh updateMiniLyric.
     */
    private fun hasUsableLyrics(): Boolean =
        lyricsLines.any { isDisplayableLyricText(it.text) }

    /**
     * Akhir nyanyian satu baris (ms, basis posisi + lyricsOffsetMs),
     * untuk sorot progresif dan deteksi jeda:
     * - Timing kata ada: akhir kata terakhir, persis definisi
     *   lingkaran menunggu (IntervalIndicator) di player utama.
     *   Pengecualian jujur: parser mengisi akhir kata terakhir
     *   dengan awal baris berikutnya bila provider tidak memberi
     *   timestamp akhir, jadi akhir yang menempel ke baris
     *   berikutnya (atau outro yang absurd panjang) dibatasi
     *   perkiraan durasi kata terakhir — tanpa batas itu jeda
     *   tidak pernah terdeteksi dan sorot kata terakhir merayap
     *   sepanjang instrumental.
     * - Hanya timing baris: tidak ada data akhir nyanyian, jadi
     *   diperkirakan dari panjang teks ([LINE_ONLY_MS_PER_CHAR],
     *   dibatasi [LINE_ONLY_MIN_MS]..[LINE_ONLY_MAX_MS]) dan tidak
     *   pernah melewati awal baris berikutnya. Ini perkiraan tempo
     *   baca, bukan timing karangan yang diklaim presisi: baris
     *   rapat tetap mengikuti batas baris asli.
     */
    private fun effectiveLineEndMs(entry: LyricsEntry, nextLineTimeMs: Long?): Long {
        // Estimated plain lyrics: the distribution already spaces
        // lines over the song, so a line runs until the next one
        // appears; stanza blanks still produce the gap brand.
        if (entry.isEstimated) return nextLineTimeMs ?: Long.MAX_VALUE
        val words = entry.words
        if (!words.isNullOrEmpty()) {
            val last = words.last()
            val lastStartMs = (last.startTime * 1000).toLong()
            val lastEndMs = (last.endTime * 1000).toLong()
            val capMs = lastStartMs +
                (350L + last.text.length * 90L).coerceIn(500L, 2_200L)
            return if (nextLineTimeMs != null && lastEndMs >= nextLineTimeMs) {
                minOf(capMs, nextLineTimeMs)
            } else if (nextLineTimeMs == null && lastEndMs > capMs) {
                capMs
            } else {
                lastEndMs
            }
        }
        val estimateMs = entry.time +
            (entry.text.trim().length * LINE_ONLY_MS_PER_CHAR)
                .coerceIn(LINE_ONLY_MIN_MS, LINE_ONLY_MAX_MS)
        return if (nextLineTimeMs != null) minOf(estimateMs, nextLineTimeMs) else estimateMs
    }

    /**
     * Teks tampil satu baris. Bila timing kata ada, teks dibangun
     * dari kata-katanya sendiri (menghormati hasTrailingSpace)
     * supaya batas karakter sorot persis sejajar kata; selain itu
     * teks baris apa adanya.
     */
    private fun lyricDisplayText(entry: LyricsEntry): String {
        val words = entry.words
        if (words.isNullOrEmpty()) return entry.text.trim()
        return buildString {
            words.forEach { word ->
                append(word.text)
                if (word.hasTrailingSpace) append(' ')
            }
        }.trimEnd()
    }

    /**
     * Jumlah karakter [displayText] yang sudah dinyanyikan pada
     * [positionMs]: kata-per-kata mengikuti timing kata asli (kata
     * aktif menyala progresif di dalam katanya), atau — hanya
     * timing baris — fraksi posisi di dalam baris terhadap
     * [effectiveLineEndMs]. Tidak ada timing yang dikarang di luar
     * perkiraan akhir baris yang didokumentasikan di sana.
     */
    private fun sungCharCount(
        entry: LyricsEntry,
        displayText: String,
        positionMs: Long,
        lineEndMs: Long,
    ): Int {
        val words = entry.words
        if (!words.isNullOrEmpty()) {
            var sung = 0
            var offset = 0
            words.forEachIndexed { index, word ->
                val wordStartMs = (word.startTime * 1000).toLong()
                val rawEndMs = (word.endTime * 1000).toLong()
                // Kata terakhir memakai akhir efektif baris (bisa
                // dibatasi perkiraan, lihat effectiveLineEndMs);
                // kata lain tidak melewati awal kata berikutnya.
                val wordEndMs = if (index == words.lastIndex) {
                    lineEndMs
                } else {
                    minOf(rawEndMs, (words[index + 1].startTime * 1000).toLong())
                }
                val wordChars = word.text.length
                sung = when {
                    positionMs >= wordEndMs -> offset + wordChars +
                        if (word.hasTrailingSpace && index != words.lastIndex) 1 else 0
                    positionMs <= wordStartMs -> sung
                    wordEndMs > wordStartMs -> offset +
                        ((positionMs - wordStartMs).toFloat() /
                            (wordEndMs - wordStartMs) * wordChars).toInt()
                    else -> sung
                }
                offset += wordChars + if (word.hasTrailingSpace) 1 else 0
            }
            return sung.coerceIn(0, displayText.length)
        }
        if (lineEndMs <= entry.time) return displayText.length
        val fraction = ((positionMs - entry.time).toFloat() /
            (lineEndMs - entry.time)).coerceIn(0f, 1f)
        return (fraction * displayText.length).roundToInt()
            .coerceIn(0, displayText.length)
    }

    /**
     * Pasang isi baru spot teks (baris lirik atau brand jeda):
     * lebar eksplisit dibatasi 140dp dipasang SEKALI (satu resize
     * window, pil tetap paten tengah-atas), gulir direset, lalu
     * teks masuk dengan geser+fade singkat. Teks dipasang seketika
     * (bukan crossfade tertunda) supaya tick karaoke berikutnya
     * langsung menyorot baris yang benar.
     */
    private fun setMiniSpotText(view: TextView, text: CharSequence, animate: Boolean) {
        stopMiniTextAnimator()
        view.animate().cancel()
        view.text = text
        val textWidthPx = ceil(view.paint.measureText(text.toString())).toInt()
        view.layoutParams = view.layoutParams.apply {
            width = minOf(dp(140), textWidthPx.coerceAtLeast(1))
            if (this is LinearLayout.LayoutParams) marginStart = dp(7)
        }
        view.scrollTo(0, 0)
        karaokeScrollPx = 0f
        if (animate && view.visibility == View.VISIBLE) {
            view.alpha = 0.35f
            view.translationX = 0f
            view.translationY = dp(4).toFloat()
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
                .start()
        } else if (animate) {
            animateMiniTextIn(view)
        } else {
            view.visibility = View.VISIBLE
            restoreMiniTextLayout(view)
        }
    }

    /**
     * Satu frame karaoke baris yang sedang tampil: sorot karakter
     * yang sudah dinyanyikan dengan tinta penuh, sisanya tinta
     * redup, dan gulir teks panjang supaya titik nyanyi tetap
     * terlihat di dalam spot 140dp (tanpa ellipsize). Spannable
     * hanya dibangun ulang saat jumlah karakter menyala berubah;
     * gulir dihaluskan per tick. Lebar window tidak berubah di
     * sini — hanya span dan scrollX.
     */
    private fun updateKaraokeFrame(
        view: TextView,
        entry: LyricsEntry,
        displayText: String,
        positionMs: Long,
        lineEndMs: Long,
    ) {
        val sung = sungCharCount(entry, displayText, positionMs, lineEndMs)
        if (sung != karaokeSungChars) {
            karaokeSungChars = sung
            val dimInk = Color.argb(
                150, Color.red(islandInk), Color.green(islandInk), Color.blue(islandInk),
            )
            view.text = SpannableStringBuilder(displayText).apply {
                if (sung > 0) {
                    setSpan(
                        ForegroundColorSpan(islandInk), 0, sung,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
                if (sung < displayText.length) {
                    setSpan(
                        ForegroundColorSpan(dimInk), sung, displayText.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
            }
        }
        val spotWidthPx = view.width.takeIf { it > 0 } ?: dp(140)
        val textWidthPx = view.paint.measureText(displayText)
        val maxScrollPx = (textWidthPx - spotWidthPx).coerceAtLeast(0f)
        if (maxScrollPx <= 0f) {
            if (karaokeScrollPx != 0f) {
                karaokeScrollPx = 0f
                view.scrollTo(0, 0)
            }
            return
        }
        val sungWidthPx = view.paint.measureText(displayText, 0, sung)
        // Titik nyanyi dijaga sedikit kanan dari tengah spot supaya
        // kata berikutnya ikut terlihat; awal dan akhir baris
        // mentok di tepi teksnya sendiri.
        val targetPx = (sungWidthPx - spotWidthPx * 0.55f)
            .coerceIn(0f, maxScrollPx)
        val deltaPx = targetPx - karaokeScrollPx
        karaokeScrollPx = if (abs(deltaPx) < 1f) {
            targetPx
        } else {
            karaokeScrollPx + deltaPx * 0.35f
        }
        view.scrollTo(karaokeScrollPx.roundToInt(), 0)
    }

    /**
     * Evaluasi spot teks pil kecil pada fase lirik (sesudah nama
     * lagu bergeser hilang). Dipanggil dari render()
     * (play/pause/seek/ganti lagu), tick karaoke selama diputar,
     * dan saat lirik selesai dimuat.
     *
     * - Baris aktif: karaoke kata-per-kata bila timing kata ada,
     *   sorot+gulir progresif berbasis timing baris bila tidak.
     * - Jeda antar bait/intro/outro — keadaan yang sama dengan
     *   lingkaran menunggu di player utama (akhir nyanyian baris
     *   sebelumnya sudah lewat dan baris layak berikutnya masih
     *   jauh): brand "Pagaska Music" menetap, bukan stuck di lirik
     *   terakhir. Begitu baris berikutnya mulai, lirik kembali.
     *   Jeda pendek (< [GAP_BRAND_MIN_REMAINING_MS] ke baris
     *   berikutnya) mempertahankan baris selesai menyala penuh,
     *   supaya brand tidak berkedip di sela baris rapat.
     * - Pause: posisi beku, jadi sorot/gulir/brand membeku persis
     *   di keadaan terakhir — tidak stuck membingungkan dan tidak
     *   ada tick yang berjalan. Seek saat pause mengevaluasi ulang
     *   lewat render().
     * - Tanpa lirik usable: spot diarbitrasi siklus brand berkala
     *   (maybeStartBrandCycle), fungsi ini hanya membersihkan.
     */
    private fun updateMiniLyric(animate: Boolean) {
        val view = miniLyricView ?: return
        // Brand berkala sedang mengisi spot teks (lagu tanpa lirik):
        // evaluasi lirik tidak boleh menyembunyikannya. Bila lirik
        // usable tiba-tiba ada, collect membatalkan brand dulu
        // (cancelBrandCycle) sebelum memanggil fungsi ini.
        if (brandShowing && !hasUsableLyrics()) return
        if (mode != IslandMode.MINI || !miniTitleDone || !hasUsableLyrics()) {
            currentLyricIndex = -1
            if (miniSpot != MiniSpot.NONE) {
                miniSpot = MiniSpot.NONE
                karaokeSungChars = -1
                hideMiniLyric(animate)
            }
            return
        }
        val positionMs = (player?.currentPosition ?: 0L) + lyricsOffsetMs
        val index = LyricsUtils.findCurrentLineIndex(lyricsLines, positionMs)
        val entry = lyricsLines.getOrNull(index)
        val text = entry?.let { lyricTextAt(index) }
        // Baris layak berikutnya (melewati baris kosong/simbol),
        // dari cache per indeks baris; awal baris sesudah baris
        // aktif apa pun jenisnya dibaca langsung.
        if (karaokeCacheIndex != index) {
            karaokeCacheIndex = index
            karaokeCacheDisplayText = entry?.let { lyricDisplayText(it) } ?: ""
            karaokeCacheNextDisplayableMs = (index + 1 until lyricsLines.size)
                .firstOrNull { lyricTextAt(it) != null }
                ?.let { lyricsLines[it].time }
        }
        val nextDisplayableTimeMs = karaokeCacheNextDisplayableMs
        val nextLineTimeMs = lyricsLines.getOrNull(index + 1)?.time

        val spot: MiniSpot
        val lineEndMs: Long
        if (entry == null || text == null) {
            // Intro (belum ada baris) atau baris kosong/simbol
            // (jeda antar bait yang ditandai provider): brand bila
            // baris layak berikutnya masih jauh atau tidak ada lagi
            // (outro); bersih bila lirik berikutnya sudah dekat.
            lineEndMs = entry?.time ?: 0L
            spot = if (nextDisplayableTimeMs == null ||
                nextDisplayableTimeMs - positionMs >= GAP_BRAND_MIN_REMAINING_MS
            ) {
                MiniSpot.GAP_BRAND
            } else {
                MiniSpot.NONE
            }
        } else {
            lineEndMs = effectiveLineEndMs(entry, nextLineTimeMs)
            spot = if (positionMs > lineEndMs + GAP_GRACE_MS &&
                (nextDisplayableTimeMs == null ||
                    nextDisplayableTimeMs - positionMs >= GAP_BRAND_MIN_REMAINING_MS)
            ) {
                MiniSpot.GAP_BRAND
            } else {
                MiniSpot.LYRIC
            }
        }

        if (spot != miniSpot || (spot == MiniSpot.LYRIC && index != currentLyricIndex)) {
            miniSpot = spot
            currentLyricIndex = index
            karaokeSungChars = -1
            when (spot) {
                MiniSpot.LYRIC -> setMiniSpotText(
                    view, karaokeCacheDisplayText, animate,
                )
                MiniSpot.GAP_BRAND -> setMiniSpotText(view, "Pagaska Music", animate)
                MiniSpot.NONE -> hideMiniLyric(animate)
            }
        } else {
            currentLyricIndex = index
        }
        if (spot == MiniSpot.LYRIC && entry != null) {
            updateKaraokeFrame(
                view, entry, karaokeCacheDisplayText, positionMs, lineEndMs,
            )
        }
    }

    private fun hideMiniLyric(animate: Boolean) {
        val view = miniLyricView ?: return
        view.animate().cancel()
        view.scrollTo(0, 0)
        karaokeScrollPx = 0f
        if (view.visibility != View.VISIBLE) {
            restoreMiniTextLayout(view)
            return
        }
        if (!animate || view.width <= 0) {
            stopMiniTextAnimator()
            view.visibility = View.GONE
            restoreMiniTextLayout(view)
            return
        }
        // Memudar + bergeser ke arah cover, seperti nama lagu hilang.
        // Lebar dipertahankan selama animasi (alpha/translation saja,
        // tanpa resize window per frame); pil menyusut sekali saat
        // teks jadi GONE di akhir.
        stopMiniTextAnimator()
        miniTextAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = AccelerateInterpolator(1.1f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                view.translationX = -dp(16) * f
                view.alpha = 1f - f
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    view.visibility = View.GONE
                    restoreMiniTextLayout(view)
                }
            })
            start()
        }
    }

    /**
     * Tick karaoke selama pil kecil tampil, fase lirik berjalan,
     * lagu berlirik usable, dan diputar: satu callback Handler per
     * [KARAOKE_TICK_MS] untuk sorot kata, gulir, dan transisi
     * baris/jeda/brand. Dijadwal ulang dari render()
     * (play/pause/seek/ganti lagu), sesudah nama lagu hilang, saat
     * lirik selesai dimuat, dan sesudah tiap tick. Pause/mode
     * lain/lockscreen/lagu tanpa lirik = tidak ada tick sama sekali
     * (nol kerja saat idle; brand berkala lagu tanpa lirik memakai
     * timernya sendiri).
     */
    private fun scheduleLyricTick() {
        mainHandler.removeCallbacks(lyricTickRunnable)
        if (mode != IslandMode.MINI || !miniTitleDone || !hasUsableLyrics()) return
        if (player?.isPlaying != true) return
        val speed = player?.playbackParameters?.speed?.takeIf { it > 0f } ?: 1f
        mainHandler.postDelayed(
            lyricTickRunnable,
            (KARAOKE_TICK_MS / speed).toLong().coerceIn(16L, 250L),
        )
    }

    /**
     * Equalizer hanya beranimasi saat pil kecil tampil DAN lagu
     * diputar. Pause = batang diam; mode lain / overlay dilepas /
     * lockscreen = animator berhenti total (nol frame saat idle).
     */
    private fun updateEqualizer() {
        equalizerView?.playing =
            mode == IslandMode.MINI && player?.isPlaying == true && root != null
    }

    /**
     * Sentuhan pil kecil: tap -> pil besar; swipe ke atas yang jelas
     * -> Sembunyi sampai lagu berikutnya. Pil kecil tidak di-drag
     * (nempel atas-tengah seperti dynamic island referensi), jadi
     * tidak ada reposisi di sini dan swipe tidak bertabrakan dengan
     * drag. Gerakan lain (swipe bawah/samping) tidak melakukan
     * apa-apa.
     */
    private fun handleMiniTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                miniStartX = event.rawX
                miniStartY = event.rawY
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dx = (event.rawX - miniStartX).roundToInt()
                val dy = (event.rawY - miniStartY).roundToInt()
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                when {
                    dy < -dp(48) && abs(dy) > abs(dx) * 1.2f -> hideIslandUntilNextTrack()
                    abs(dx) <= slop && abs(dy) <= slop -> goToPill()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    /**
     * Default ball anchor from the Island position setting: left,
     * center, or right along the top. Both pills stay patent
     * top-center (Vex's decision), so the ball — the only mode allowed
     * to move — is what the setting moves. Manual drag positions
     * (bubble_x) always win over this default.
     */
    private fun defaultBubbleX(areaWidthPx: Int): Int =
        when (position) {
            "TOP_LEFT" -> dp(6)
            "TOP_CENTER" -> ((areaWidthPx - dp(56)) / 2).coerceAtLeast(0)
            else -> (areaWidthPx - dp(70)).coerceAtLeast(0)
        }

    private fun showBubble() {
        val shell = root ?: return
        val transition = showingMode != IslandMode.BALL
        showingMode = IslandMode.BALL
        setOutsideTouchWatch(false)
        cancelMiniTextAnimations()
        mainHandler.removeCallbacks(lyricTickRunnable)
        shell.background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        pillView?.visibility = View.GONE
        miniView?.visibility = View.GONE
        updateEqualizer()
        bubbleView?.let { existing ->
            existing.visibility = View.VISIBLE
            if (transition) animateModeIn(existing, anchorTop = false)
            // Jangan tarik bola kembali ke posisi tersimpan di tengah
            // drag (render() bisa terpanggil dari event player).
            if (bubbleDragging) return
            params?.let { window ->
                window.gravity = Gravity.TOP or Gravity.START
                val savedX = islandPrefs.getInt("bubble_x", -1)
                val savedY = islandPrefs.getInt("bubble_y", -1)
                val area = PagaskaIslandGeometry.read(context, windowManager, root)
                // Batas atas bola = batas atas pil: di bawah status bar /
                // cutout + dp(12). Dulu dp(24) tetap, jadi di HP bercutout
                // bubble bisa naik menimpa status bar.
                val topOffset = area.topClearancePx(dp(12))
                window.x = (if (savedX >= 0) savedX else defaultBubbleX(area.widthPx))
                    .coerceIn(0, (area.widthPx - dp(56)).coerceAtLeast(0))
                window.y = (if (savedY >= 0) savedY else dp(140))
                    .coerceIn(topOffset, (area.heightPx - dp(56)).coerceAtLeast(topOffset))
            }
            shell.post { params?.let { runCatching { windowManager.updateViewLayout(shell, it) } } }
            return
        }
        val bubble = FrameLayout(context).apply {
            background = roundedRect(NeoBrutalismPalette.Yellow.toArgb(), 50, islandInk, 3)
            elevation = 0f
            val art = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageResource(R.drawable.ic_widget_play)
                setColorFilter(islandInk)
                contentDescription = "Pagaska Island, ketuk untuk membuka kontrol musik"
                clipToOutline = true
                background = roundedRect(islandPanel, 50, islandInk, 1)
            }
            bubbleCoverView = art
            coverUrl?.takeIf(String::isNotBlank)?.let { url ->
                art.clearColorFilter()
                context.imageLoader.enqueue(ImageRequest.Builder(context).data(url).target(art).build())
            }
            addView(art, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
            setOnClickListener { goToMini() }
            setOnTouchListener { _, event -> handleBubbleDrag(event) }
        }
        bubbleView = bubble
        shell.addView(bubble, FrameLayout.LayoutParams(dp(56), dp(56)))
        if (transition) animateModeIn(bubble, anchorTop = false)
        val savedX = islandPrefs.getInt("bubble_x", -1)
        val savedY = islandPrefs.getInt("bubble_y", -1)
        params?.let { window ->
            window.gravity = Gravity.TOP or Gravity.START
            val area = PagaskaIslandGeometry.read(context, windowManager, root)
            // Batas atas bola = batas atas pil (lihat atas).
            val topOffset = area.topClearancePx(dp(12))
            window.x = (if (savedX >= 0) savedX else defaultBubbleX(area.widthPx))
                .coerceIn(0, (area.widthPx - dp(56)).coerceAtLeast(0))
            window.y = (if (savedY >= 0) savedY else dp(140))
                .coerceIn(topOffset, (area.heightPx - dp(56)).coerceAtLeast(topOffset))
        }
        bubble.translationX = 0f
        bubble.translationY = 0f
        shell.post { params?.let { runCatching { windowManager.updateViewLayout(shell, it) } } }
    }

    private fun handleBubbleDrag(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                bubbleStartX = event.rawX
                bubbleStartY = event.rawY
                bubbleStartLeft = params?.x ?: 0
                bubbleStartTop = params?.y ?: 0
                bubbleDragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - bubbleStartX).roundToInt()
                val dy = (event.rawY - bubbleStartY).roundToInt()
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                if (!bubbleDragging && (abs(dx) > slop || abs(dy) > slop)) bubbleDragging = true
                if (bubbleDragging) {
                    val window = params ?: return true
                    val area = PagaskaIslandGeometry.read(context, windowManager, root)
                    val topOffset = area.topClearancePx(dp(12))
                    window.x = (bubbleStartLeft + dx).coerceIn(0, (area.widthPx - dp(56)).coerceAtLeast(0))
                    window.y = (bubbleStartTop + dy).coerceIn(topOffset, (area.heightPx - dp(100)).coerceAtLeast(topOffset))
                    root?.let { shell -> runCatching { windowManager.updateViewLayout(shell, window) } }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (bubbleDragging) {
                    val window = params
                    if (window != null) {
                        val area = PagaskaIslandGeometry.read(context, windowManager, root)
                        val topOffset = area.topClearancePx(dp(12))
                        val maxX = (area.widthPx - dp(56)).coerceAtLeast(0)
                        val maxY = (area.heightPx - dp(56)).coerceAtLeast(topOffset)
                        val targetX = if (window.x + dp(28) < area.widthPx / 2) dp(6) else maxX - dp(6)
                        window.x = targetX.coerceIn(0, maxX)
                        // Snap akhir drag dulu memakai batas bawah 0, jadi
                        // bubble bisa berakhir menempel status bar; samakan
                        // dengan batas atas pil/bola di atas.
                        window.y = window.y.coerceIn(topOffset, maxY)
                        root?.let { shell -> runCatching { windowManager.updateViewLayout(shell, window) } }
                        islandPrefs.edit()
                            .putInt("bubble_x", window.x)
                            .putInt("bubble_y", window.y)
                            .apply()
                    }
                } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                    goToMini()
                }
                bubbleDragging = false
                return true
            }
        }
        return true
    }

    /**
     * Sentuhan pil besar: cermin [handleMiniTouch]. Pil besar paten
     * di tengah-atas dan TIDAK bisa digeser (keputusan Vex 19 Des);
     * satu-satunya gestur adalah swipe ke atas yang jelas ->
     * Sembunyi sampai lagu berikutnya. Params window tidak pernah
     * disentuh di sini, jadi swipe Sembunyi secara konstruksi
     * tidak bisa mengubah posisi pil, termasuk saat ACTION_CANCEL.
     * Tap tanpa gestur tidak melakukan apa-apa (bola lewat tombol
     * Bubble, pil kecil lewat tap di luar). Hanya mode bola yang
     * boleh digeser (lihat [handleBubbleDrag]).
     */
    private fun handlePillTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pillStartX = event.rawX
                pillStartY = event.rawY
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dx = (event.rawX - pillStartX).roundToInt()
                val dy = (event.rawY - pillStartY).roundToInt()
                if (dy < -dp(48) && abs(dy) > abs(dx) * 1.2f) {
                    hideIslandUntilNextTrack()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    private fun updateProgress() {
        val activePlayer = player ?: return
        val duration = activePlayer.duration.takeIf { it > 0L } ?: 0L
        val current = activePlayer.currentPosition.coerceAtLeast(0L)
        if (!userSeeking) {
            progressView?.progress = if (duration > 0L) {
                ((current * 1000L) / duration).toInt().coerceIn(0, 1000)
            } else {
                0
            }
            elapsedView?.text = formatTime(current)
        }
        durationView?.text = formatTime(duration)
        progressView?.isEnabled = duration > 0L
    }

    private fun formatTime(milliseconds: Long): String {
        val totalSeconds = max(0L, milliseconds / 1000L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return "$minutes:${seconds.toString().padStart(2, '0')}"
    }

    private fun timeLabel(value: String) = TextView(context).apply {
        text = value
        textSize = 9f
        setTextColor(islandInk)
        typeface = Typeface.MONOSPACE
    }

    private fun roundedRect(
        fill: Int,
        radiusDp: Int,
        stroke: Int,
        strokeDp: Int,
    ) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeDp > 0) setStroke(dp(strokeDp), stroke)
    }

    private fun islandButton(
        icon: Int,
        description: String,
        size: Int,
        action: () -> Unit,
    ): ImageButton = newIslandButton(size, action = action).apply {
        contentDescription = description
        setImageResource(icon)
    }

    private fun islandDrawableButton(
        icon: Drawable,
        description: String,
        size: Int,
        action: () -> Unit,
    ): ImageButton = newIslandButton(size, iconPaddingDp = 5, action).apply {
        // Bubble tetap padding 5dp: cincinnya digambar penuh sampai
        // tepi drawable, beda dengan glyph vektor transport/Sembunyi
        // yang punya margin bawaan di dalam kotak 24dp-nya.
        contentDescription = description
        setImageDrawable(icon)
    }

    private fun newIslandButton(
        size: Int,
        // Ikon vektor filled (transport + Sembunyi) glyph-nya hanya
        // mengisi sebagian kotak 24dp, jadi padding 3dp supaya ukuran
        // tampilnya seimbang dengan cincin Bubble.
        iconPaddingDp: Int = 3,
        action: () -> Unit,
    ): ImageButton = ImageButton(context).apply {
        setColorFilter(islandInk)
        background = neoButtonDrawable()
        setPadding(dp(iconPaddingDp), dp(iconPaddingDp), dp(iconPaddingDp), dp(iconPaddingDp))
        // Press-in feedback: the hard shadow vanishes while pressed,
        // the classic Neo Brutalism "sunk button" state.
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> background = neoButtonDrawable(pressed = true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> background = neoButtonDrawable()
            }
            false
        }
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(size, size).apply {
            marginStart = dp(3)
        }
    }

    /**
     * Ikon "jadi bubble": cincin (gelembung) dengan satu titik di dalam
     * kanan-bawah. Dibangun dari drawable supaya bentuknya menyerupai
     * bubble, bukan panah generik seperti sebelumnya.
     */
    private fun bubbleIconDrawable(): Drawable {
        val ring = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(2), islandInk)
            setColor(Color.TRANSPARENT)
        }
        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(islandInk)
        }
        return LayerDrawable(arrayOf(ring, dot)).apply {
            setLayerInset(1, dp(10), dp(10), dp(3), dp(3))
        }
    }

    /**
     * Membungkus tombol Island dengan label teks kecil yang TERLIHAT di
     * bawah ikon (contentDescription saja tidak tampil di layar — itulah
     * akar ambiguitas menurut audit). MarginStart tombol dipindah ke kolom
     * supaya kolom sejajar dengan tombol lain di baris atas.
     */
    private fun labeledColumn(button: ImageButton?, label: String): LinearLayout {
        val target = button ?: ImageButton(context)
        target.layoutParams = LinearLayout.LayoutParams(
            target.layoutParams?.width ?: dp(28),
            target.layoutParams?.height ?: dp(28),
        )
        val caption = TextView(context).apply {
            text = label
            textSize = 8f
            maxLines = 1
            gravity = Gravity.CENTER
            setTextColor(islandInk)
            typeface = Typeface.DEFAULT_BOLD
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(target)
            addView(caption, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(1) })
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(3) }
        }
    }

    /**
     * Island button face: ink hard-shadow plate with the panel face sitting
     * up-left. When [pressed] the face covers the plate, so the button
     * looks sunk into the island.
     */
    private fun neoButtonDrawable(pressed: Boolean = false): LayerDrawable {
        val shadow = GradientDrawable().apply {
            setColor(islandInk)
            cornerRadius = dp(islandButtonCorner).toFloat()
        }
        val face = GradientDrawable().apply {
            setColor(islandPanel)
            cornerRadius = dp(islandButtonCorner).toFloat()
            setStroke(dp(2), islandInk)
        }
        return LayerDrawable(arrayOf(shadow, face)).apply {
            if (!pressed) {
                // Face sits up-left; the ink plate shows at the bottom-right.
                setLayerInset(1, 0, 0, dp(2), dp(2))
            }
        }
    }

    private fun openMainActivity() {
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
    }

    /**
     * Pil besar paten di tengah-atas, persis seperti pil kecil
     * ([positionMiniPill]): gravity CENTER_HORIZONTAL menjaga pil
     * tetap di tengah berapa pun lebarnya, dan posisi geser lama
     * (island_x/island_y) maupun preset posisi tidak lagi dibaca.
     * Hanya mode bola yang posisinya bebas.
     */
    private fun updateWindowPosition() {
        val view = root ?: return
        val window = params ?: return
        if (mode != IslandMode.PILL) return
        val area = PagaskaIslandGeometry.read(context, windowManager, view)
        window.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        window.x = 0
        window.y = area.topClearancePx(dp(12))
        runCatching { windowManager.updateViewLayout(view, window) }
    }

    private fun removeOverlay() {
        val view = root ?: return
        root = null
        params = null
        mainHandler.removeCallbacks(progressUpdater)
        mainHandler.removeCallbacks(lyricTickRunnable)
        // Equalizer dan animasi nama/lirik berhenti total saat Island
        // tersembunyi (termasuk lockscreen): nol frame saat idle.
        // Baris lirik yang sudah dimuat dipertahankan supaya Island
        // langsung benar saat kembali dari lockscreen.
        cancelMiniTextAnimations()
        cancelModeAnimation()
        equalizerView?.playing = false
        userSeeking = false
        showingMode = null
        miniTitleDone = false
        currentLyricIndex = -2
        miniSpot = MiniSpot.NONE
        karaokeSungChars = -1
        karaokeScrollPx = 0f
        pillView = null
        miniView = null
        miniCoverView = null
        miniTitleView = null
        miniLyricView = null
        equalizerView = null
        bubbleView = null
        bubbleCoverView = null
        minimizeButton = null
        hideButton = null
        coverUrl = null
        titleView = null
        artistView = null
        playButton = null
        coverView = null
        progressView = null
        elapsedView = null
        durationView = null
        previousButton = null
        nextButton = null
        runCatching { windowManager.removeViewImmediate(view) }
    }

    /**
     * Called by MusicService when the lock screen activity appears or
     * disappears (via LockScreenLauncher.onVisibilityChanged). Re-runs
     * render(): the Island hides while the lock screen lyrics are showing
     * and returns when they are gone. Posted to the main thread because
     * render() touches the overlay views.
     */
    fun onLockScreenVisibilityChanged() {
        mainHandler.post { render() }
    }

    fun release() {
        context.unregisterComponentCallbacks(configurationCallbacks)
        player?.removeListener(playerListener)
        player = null
        removeOverlay()
        scope.cancel()
    }

    private companion object {
        /**
         * Berapa lama nama lagu pil kecil tampil setelah lagu
         * mulai/ganti (atau masuk mode pil kecil) sebelum bergeser
         * masuk ke cover dan hilang sampai lagu berikutnya; sesudah
         * itu spotnya diisi baris lirik aktif.
         * 0 atau negatif = nama tidak pernah ditampilkan (spot teks
         * langsung untuk baris lirik aktif).
         */
        const val MINI_TITLE_VISIBLE_MS = 2_500L

        /** Lantai fase nama saat baris pertama memotongnya lebih awal. */
        const val MINI_TITLE_MIN_VISIBLE_MS = 900L

        /**
         * true = nama lagu selalu tampil, tidak pernah bergeser
         * hilang — konsekuensinya baris lirik (dan brand placeholder)
         * tidak pernah tampil di pil kecil karena spot teks tidak
         * pernah bebas.
         */
        const val MINI_TITLE_ALWAYS_VISIBLE = false

        /**
         * Berapa lama teks brand "Pagaska Music" tampil di spot teks
         * pil kecil pada lagu tanpa lirik yang bisa dipakai, sebelum
         * bergeser masuk ke cover dan hilang seperti nama lagu.
         * Kemunculan pertama tepat sesudah nama lagu bergeser
         * hilang. 0 atau negatif = brand tidak pernah ditampilkan.
         */
        const val BRAND_PLACEHOLDER_VISIBLE_MS = 3_000L

        /**
         * Jeda pil bersih antara dua kemunculan brand pada lagu
         * tanpa lirik yang sama, supaya UI terasa hidup tapi tidak
         * jadi noise. 0 atau negatif = brand hanya muncul sekali
         * sesudah nama lagu, tidak diulangi.
         */
        const val BRAND_PLACEHOLDER_REPEAT_MS = 45_000L

        /**
         * Interval tick karaoke pil kecil selama diputar. 50ms
         * (20fps) cukup halus untuk sorot kata dan gulir teks
         * panjang tanpa membebani overlay; player utama memakai
         * 8ms, tapi itu layar penuh yang memang sedang ditatap.
         */
        const val KARAOKE_TICK_MS = 50L

        /**
         * Brand jeda hanya tampil bila baris layak berikutnya
         * masih sejauh ini (atau tidak ada lagi). Di bawahnya
         * baris selesai dipertahankan menyala penuh / spot bersih
         * sesaat, supaya brand tidak berkedip di sela baris rapat.
         * Player utama memakai ambang jeda 4 detik untuk lingkaran
         * menunggunya; pil kecil memakai ambang lebih pendek
         * karena brand-nya teks yang terbaca seketika.
         */
        const val GAP_BRAND_MIN_REMAINING_MS = 1_800L

        /**
         * Napas sesudah akhir nyanyian baris sebelum brand jeda
         * mengambil alih, supaya kata terakhir sempat terlihat
         * selesai menyala.
         */
        const val GAP_GRACE_MS = 600L

        /**
         * Perkiraan tempo nyanyi untuk lirik yang hanya punya
         * timing baris (tanpa timing kata): akhir nyanyian
         * diperkirakan dari panjang teks, dibatasi
         * [LINE_ONLY_MIN_MS]..[LINE_ONLY_MAX_MS] dan tidak pernah
         * melewati awal baris berikutnya.
         */
        const val LINE_ONLY_MS_PER_CHAR = 115L
        const val LINE_ONLY_MIN_MS = 1_800L
        const val LINE_ONLY_MAX_MS = 7_000L
    }
}

/**
 * Equalizer kecil untuk pil kecil: 4 batang vertikal beranimasi saat
 * lagu diputar, diam (batang pendek) saat pause. Animator hanya
 * berjalan saat [playing] true; controller mematikannya saat mode
 * bukan pil kecil, overlay dilepas, atau lockscreen tampil — nol
 * frame saat idle. View-based, tanpa dependensi baru.
 */
private class EqualizerView(
    context: Context,
    barColor: Int,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = barColor
        style = Paint.Style.FILL
    }
    private val density = context.resources.displayMetrics.density
    private var animator: ValueAnimator? = null
    private var phase = 0f

    var playing: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) startBars() else stopBars()
        }

    private fun startBars() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                phase = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopBars() {
        animator?.cancel()
        animator = null
        invalidate()
    }

    override fun onDetachedFromWindow() {
        stopBars()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val barWidth = 3f * density
        val gap = 2f * density
        val minHeight = 4f * density
        val maxHeight = height.toFloat().coerceAtLeast(minHeight)
        val totalWidth = BAR_COUNT * barWidth + (BAR_COUNT - 1) * gap
        var x = (width - totalWidth) / 2f
        for (i in 0 until BAR_COUNT) {
            val fraction = if (playing) {
                0.5f + 0.5f * sin(
                    (phase * 2.0 * Math.PI * FREQUENCIES[i] + OFFSETS[i]).toFloat(),
                )
            } else {
                0f
            }
            val barHeight = minHeight + (maxHeight - minHeight) * fraction
            val top = (height - barHeight) / 2f
            canvas.drawRoundRect(
                RectF(x, top, x + barWidth, top + barHeight),
                barWidth / 2f,
                barWidth / 2f,
                paint,
            )
            x += barWidth + gap
        }
    }

    private companion object {
        const val BAR_COUNT = 4
        // Frekuensi bulat supaya loop animasi menyambung tanpa lompat.
        val FREQUENCIES = floatArrayOf(1f, 2f, 3f, 2f)
        val OFFSETS = floatArrayOf(0f, 1.3f, 2.6f, 4.0f)
    }
}
