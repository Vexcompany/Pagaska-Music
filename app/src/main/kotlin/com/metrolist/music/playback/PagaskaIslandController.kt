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
    // Fase nama lagu pil kecil sudah selesai (nama sudah bergeser
    // hilang), jadi spot teks boleh diisi baris lirik aktif.
    private var miniTitleDone = false
    private val lyricTickRunnable = Runnable {
        updateMiniLyric(animate = true)
        scheduleLyricTick()
    }
    // Brand placeholder "Pagaska Music" di spot teks pil kecil,
    // khusus lagu TANPA lirik yang bisa dipakai (ide Vex: sesekali
    // muncul supaya UI tidak terlalu sunyi). Lagu yang punya lirik
    // tidak pernah menampilkan brand — termasuk intro sebelum baris
    // pertama dan jeda antar bait. Siklusnya: sesudah nama lagu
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
    private var pillStartLeft = 0
    private var pillStartTop = 0
    private var pillDragging = false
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
        scope.launch {
            val preferences = context.dataStore.data.map { prefs ->
                (prefs[PagaskaIslandEnabledKey] ?: false) to
                    (prefs[PagaskaIslandPositionKey] ?: "TOP_CENTER")
            }.distinctUntilChanged()
            combine(preferences, playerFlow) { pref, activePlayer ->
                Triple(pref.first, pref.second, activePlayer)
            }.collect { (isEnabled, islandPosition, activePlayer) ->
                enabled = isEnabled
                if (position != islandPosition) {
                    islandPrefs.edit().remove("island_x").remove("island_y").apply()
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
            if (hiddenKey == trackKey(item)) {
                removeOverlay()
                return
            }
            islandPrefs.edit().remove("hidden_track_key").apply()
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
        // berubah) dan tick batas baris berikut dijadwalkan ulang.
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
        // Baris lirik aktif, di spot yang sama dengan nama lagu
        // (sesudah nama bergeser hilang). Spot yang sama juga dipakai
        // brand placeholder "Pagaska Music" pada lagu tanpa lirik.
        // Lebar maksimum sama dengan nama lagu, ellipsize 1 baris,
        // tanpa marquee. Mulai tersembunyi: fase nama lagu dulu,
        // baru lirik/brand.
        miniLyricView = TextView(context).apply {
            textSize = 13f
            maxLines = 1
            maxWidth = dp(140)
            ellipsize = android.text.TextUtils.TruncateAt.END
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

        // Pil besar bisa di-drag seperti bola (pola yang sama: touch slop
        // membedakan drag dari tap, batas area yang sama, posisi tersimpan
        // di island_x/island_y). Listener ini hanya menerima sentuhan yang
        // jatuh langsung di pil (judul/artis/padding); tombol dan SeekBar
        // adalah child yang mengonsumsi sentuhannya sendiri, jadi drag
        // tidak mengganggu kontrol. Swipe ke atas pada pil besar ->
        // Sembunyi sampai lagu berikutnya (lihat handlePillDrag).
        card.setOnTouchListener { _, event -> handlePillDrag(event) }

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
     * preset posisi (preset tetap berlaku untuk posisi awal pil
     * besar). Gravity CENTER_HORIZONTAL menjaga pil tetap di tengah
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
            mainHandler.postDelayed(miniTitleFadeRunnable, MINI_TITLE_VISIBLE_MS)
        }
        // MINI_TITLE_ALWAYS_VISIBLE: nama tidak pernah pergi, jadi
        // spot teks tidak pernah bebas untuk lirik (miniTitleDone
        // tetap false) — pilihan sadar, lihat PATCHES.md.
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
        onMiniTitleDone()
    }

    /**
     * Pulihkan teks pil kecil ke keadaan istirahat: lebar alami
     * (WRAP_CONTENT, tetap dibatasi maxWidth 140dp), marginStart
     * penuh, alpha penuh, tanpa geser. Dipakai sesudah animasi
     * selesai DAN saat animasi dibatalkan (cancelMiniTextAnimations),
     * supaya tidak ada lebar/alpha sisa yang membuat pil lebih lebar
     * atau teks setengah transparan menetap. Brand memakai
     * miniLyricView yang sama dengan baris lirik, jadi pemulihan
     * judul + lirik ini sekaligus memulihkan brand.
     */
    private fun restoreMiniTextLayout(view: TextView) {
        val params = view.layoutParams
        // Sudah pulih: jangan sentuh layoutParams, supaya pemanggilan
        // berulang dari render()/cancel tidak memicu layout pass baru.
        if (params.width == LinearLayout.LayoutParams.WRAP_CONTENT &&
            (params !is LinearLayout.LayoutParams || params.marginStart == dp(7)) &&
            view.alpha == 1f && view.translationX == 0f && view.translationY == 0f
        ) {
            return
        }
        view.layoutParams = params.apply {
            width = LinearLayout.LayoutParams.WRAP_CONTENT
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
     * aktif boleh tampil dan tick batas baris mulai jalan.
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
     * Brand placeholder hanya untuk lagu yang benar-benar tidak
     * punya lirik yang bisa dipakai: hasil database sudah tiba
     * (lyricsResolved) dan tidak ada satu pun baris lirik yang
     * layak tampil. Lagu berlirik tidak pernah eligible, jadi brand
     * tidak flicker di intro/jeda antar bait.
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
        view.text = "Pagaska Music"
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
                entity to (song?.song?.lyricsOffset ?: 0)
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
            }.collect { (entity, offset) ->
                val parsed = withContext(Dispatchers.Default) {
                    runCatching {
                        val raw = entity?.lyrics
                        if (raw.isNullOrBlank() || raw == LyricsEntity.LYRICS_NOT_FOUND) {
                            emptyList()
                        } else {
                            LyricsUtils.parseLyrics(raw)
                        }
                    }.getOrDefault(emptyList())
                }
                // Lagu bisa sudah berganti selagi parsing di latar.
                if (lyricsTrackId != mediaId) return@collect
                lyricsLines = parsed
                lyricsOffsetMs = offset.toLong()
                lyricsResolved = true
                currentLyricIndex = -2
                // Lirik yang bisa dipakai tiba (mis. baru selesai
                // di-fetch di tengah lagu): brand menyerah, spot teks
                // diambil alih baris lirik di updateMiniLyric.
                if (hasUsableLyrics()) cancelBrandCycle()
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
     * membuat spot teks kosong sepanjang lagu, jadi brand
     * placeholder yang mengisinya sesekali. Sebaliknya, satu baris
     * layak saja cukup membuat brand tidak pernah tampil, termasuk
     * di intro dan jeda antar bait.
     */
    private fun hasUsableLyrics(): Boolean =
        lyricsLines.any { isDisplayableLyricText(it.text) }

    /**
     * Tampilkan baris lirik aktif di spot teks pil kecil (spot yang
     * sama dengan nama lagu, sesudah nama bergeser hilang). Dipanggil
     * dari render() (play/pause/seek/ganti lagu), tick batas baris,
     * dan saat lirik selesai dimuat; UI hanya berubah bila indeks
     * baris berubah. Baris kosong / jeda antar bait / sebelum baris
     * pertama / tidak ada lirik = pil bersih (cover + equalizer).
     * Pause tidak menyembunyikan baris terakhir: posisi beku, indeks
     * sama, teks tetap tampil.
     */
    private fun updateMiniLyric(animate: Boolean) {
        val view = miniLyricView ?: return
        // Brand placeholder sedang mengisi spot teks (lagu tanpa
        // lirik): evaluasi lirik tidak boleh menyembunyikannya.
        // Bila lirik usable tiba-tiba ada, collect membatalkan brand
        // dulu (cancelBrandCycle) sebelum memanggil fungsi ini, jadi
        // baris lirik tetap mengambil alih spot.
        if (brandShowing && !hasUsableLyrics()) return
        val index = if (mode == IslandMode.MINI && miniTitleDone && lyricsLines.isNotEmpty()) {
            LyricsUtils.findCurrentLineIndex(
                lyricsLines,
                (player?.currentPosition ?: 0L) + lyricsOffsetMs,
            )
        } else {
            -1
        }
        val text = lyricTextAt(index)
        if (text == null) {
            currentLyricIndex = index
            hideMiniLyric(animate)
            return
        }
        if (index == currentLyricIndex && view.visibility == View.VISIBLE &&
            view.text?.toString() == text
        ) {
            return
        }
        currentLyricIndex = index
        if (view.visibility == View.VISIBLE && animate) {
            // Ganti baris: satu crossfade + geser vertikal singkat.
            // Animator teks dihentikan dan lebar dikembalikan ke
            // WRAP_CONTENT supaya baris baru tidak terpotong lebar
            // baris lama; lebar baru dipasang sekali saat teks
            // diganti di tengah crossfade (satu resize window),
            // tanpa transisi bounds dan tanpa animasi lebar per frame.
            stopMiniTextAnimator()
            view.layoutParams = view.layoutParams.apply {
                width = LinearLayout.LayoutParams.WRAP_CONTENT
                if (this is LinearLayout.LayoutParams) marginStart = dp(7)
            }
            view.translationX = 0f
            view.animate().cancel()
            view.animate()
                .alpha(0f)
                .translationY(dp(4).toFloat())
                .setDuration(120L)
                .withEndAction {
                    // Baris bisa sudah berganti lagi selagi fade-out:
                    // pulihkan alpha/geser supaya teks tidak tertinggal
                    // transparan; evaluasi berikutnya yang memasang
                    // baris yang benar.
                    if (currentLyricIndex != index) {
                        view.alpha = 1f
                        view.translationY = 0f
                        return@withEndAction
                    }
                    view.text = text
                    view.translationY = -dp(4).toFloat()
                    view.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(160L)
                        .start()
                }
                .start()
        } else {
            stopMiniTextAnimator()
            view.animate().cancel()
            view.text = text
            if (animate) {
                // Muncul dari bersih: masuk dari arah cover seperti
                // nama lagu.
                animateMiniTextIn(view)
            } else {
                view.visibility = View.VISIBLE
                restoreMiniTextLayout(view)
            }
        }
    }

    private fun hideMiniLyric(animate: Boolean) {
        val view = miniLyricView ?: return
        view.animate().cancel()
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
     * Jadwalkan pembaruan tepat di batas baris berikutnya (bukan
     * polling per frame): satu callback Handler per baris. Dijadwal
     * ulang dari render() (play/pause/seek/ganti lagu), sesudah nama
     * lagu hilang, saat lirik selesai dimuat, dan sesudah tiap tick.
     * Pause = tidak ada tick; baris terakhir tetap tampil dan
     * render() saat play menjadwalkan lagi.
     */
    private fun scheduleLyricTick() {
        mainHandler.removeCallbacks(lyricTickRunnable)
        if (mode != IslandMode.MINI || !miniTitleDone || lyricsLines.isEmpty()) return
        val activePlayer = player ?: return
        if (!activePlayer.isPlaying) return
        val position = activePlayer.currentPosition + lyricsOffsetMs
        val index = LyricsUtils.findCurrentLineIndex(lyricsLines, position)
        val next = lyricsLines.getOrNull(index + 1) ?: return
        // findCurrentLineIndex memakai ambang 100ms: baris berikut
        // menjadi aktif saat posisi melewati waktunya dikurangi 100ms.
        val speed = activePlayer.playbackParameters.speed.takeIf { it > 0f } ?: 1f
        val delay = ((next.time - 100L - position) / speed).toLong().coerceIn(50L, 60_000L)
        mainHandler.postDelayed(lyricTickRunnable, delay)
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
                window.x = (if (savedX >= 0) savedX else (area.widthPx - dp(70)).coerceAtLeast(0))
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
            window.x = (if (savedX >= 0) savedX else (area.widthPx - dp(70)).coerceAtLeast(0))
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
     * Drag pil besar — pola yang sama dengan [handleBubbleDrag]:
     * touch slop membedakan drag dari tap, batas area yang sama
     * (atas = topClearancePx, di bawah status bar/cutout + dp(12)),
     * posisi tersimpan ke island_x/island_y saat drag selesai.
     * Bedanya dengan bola: pil tidak snap ke tepi kiri/kanan saat
     * dilepas (tetap di tempat dijatuhkan). Swipe ke atas yang jelas
     * (perpindahan vertikal melewati ambang 48dp dan dominan
     * vertikal) Sembunyi sampai lagu berikutnya alih-alih memindah
     * pil — konsekuensinya, menyeret pil jauh ke atas untuk reposisi
     * akan menyembunyikan Island; reposisi ke atas dilakukan dengan
     * drag pendek bertahap (di bawah ambang per usapan), drag
     * menyamping/bawah bebas. Tap tanpa drag pada pil tidak melakukan
     * apa-apa (bola lewat tombol Bubble, pil kecil lewat tap di
     * luar).
     * Lebar/tinggi yang dipakai adalah window (shell) karena params.x/y
     * mengatur posisi window, bukan pil di dalamnya.
     */
    private fun handlePillDrag(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val window = params ?: return true
                // render()/updateWindowPosition() selalu memasang gravity
                // TOP|START sebelum kartu bisa disentuh; normalisasi ini
                // hanya jaga-jaga bila gravity masih CENTER_HORIZONTAL
                // (params.x saat itu berarti offset dari tengah, bukan kiri).
                if (window.gravity != (Gravity.TOP or Gravity.START)) {
                    val area = PagaskaIslandGeometry.read(context, windowManager, root)
                    val viewWidth = root?.width?.takeIf { it > 0 } ?: dp(262)
                    window.gravity = Gravity.TOP or Gravity.START
                    window.x = ((area.widthPx - viewWidth) / 2).coerceAtLeast(0)
                    window.y = area.topClearancePx(dp(12))
                }
                pillStartX = event.rawX
                pillStartY = event.rawY
                pillStartLeft = window.x
                pillStartTop = window.y
                pillDragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - pillStartX).roundToInt()
                val dy = (event.rawY - pillStartY).roundToInt()
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                if (!pillDragging && (abs(dx) > slop || abs(dy) > slop)) pillDragging = true
                if (pillDragging) {
                    val window = params ?: return true
                    val area = PagaskaIslandGeometry.read(context, windowManager, root)
                    val viewWidth = root?.width?.takeIf { it > 0 } ?: dp(262)
                    val viewHeight = root?.height?.takeIf { it > 0 } ?: dp(144)
                    val topOffset = area.topClearancePx(dp(12))
                    window.x = (pillStartLeft + dx)
                        .coerceIn(0, (area.widthPx - viewWidth).coerceAtLeast(0))
                    window.y = (pillStartTop + dy)
                        .coerceIn(topOffset, (area.heightPx - viewHeight).coerceAtLeast(topOffset))
                    root?.let { shell -> runCatching { windowManager.updateViewLayout(shell, window) } }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pillDragging) {
                    val dx = (event.rawX - pillStartX).roundToInt()
                    val dy = (event.rawY - pillStartY).roundToInt()
                    if (event.actionMasked == MotionEvent.ACTION_UP &&
                        dy < -dp(48) && abs(dy) > abs(dx) * 1.2f
                    ) {
                        // Swipe ke atas: Sembunyi sampai lagu
                        // berikutnya, posisi pil besar tidak disimpan.
                        hideIslandUntilNextTrack()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        // Simpan hanya saat drag selesai (bukan tiap MOVE,
                        // seperti bubble) — dan hanya di ACTION_UP, bukan
                        // ACTION_CANCEL (drag dibatalkan sistem = jangan
                        // simpan posisi setengah jalan).
                        val window = params
                        if (window != null) {
                            val area = PagaskaIslandGeometry.read(context, windowManager, root)
                            val viewWidth = root?.width?.takeIf { it > 0 } ?: dp(262)
                            val viewHeight = root?.height?.takeIf { it > 0 } ?: dp(144)
                            val topOffset = area.topClearancePx(dp(12))
                            window.x = window.x.coerceIn(0, (area.widthPx - viewWidth).coerceAtLeast(0))
                            window.y = window.y.coerceIn(topOffset, (area.heightPx - viewHeight).coerceAtLeast(topOffset))
                            root?.let { shell -> runCatching { windowManager.updateViewLayout(shell, window) } }
                            islandPrefs.edit()
                                .putInt("island_x", window.x)
                                .putInt("island_y", window.y)
                                .apply()
                        }
                    }
                }
                // Tap tanpa drag pada pil besar: tidak ada aksi (lihat
                // doc di atas); bola lewat tombol Bubble, pil kecil
                // lewat tap di luar, Sembunyi lewat swipe atas.
                pillDragging = false
                return true
            }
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

    private fun updateWindowPosition() {
        val view = root ?: return
        val window = params ?: return
        // Hanya pil besar yang posisinya diatur di sini; bola diatur
        // showBubble(), pil kecil diatur positionMiniPill().
        if (mode != IslandMode.PILL) return
        // Jangan tarik pil kembali ke posisi tersimpan saat drag sedang
        // berjalan: render() bisa terpanggil dari event player di tengah
        // drag, dan updateWindowPosition() di bawah akan menimpa posisi
        // drag dengan posisi tersimpan lama. Handler drag sendiri yang
        // mengatur posisi selama drag; posisi baru disimpan saat dilepas.
        if (pillDragging) return
        if (islandPrefs.contains("island_x") && islandPrefs.contains("island_y")) {
            val area = PagaskaIslandGeometry.read(context, windowManager, view)
            val viewWidth = view.width.takeIf { it > 0 } ?: dp(262)
            val viewHeight = view.height.takeIf { it > 0 } ?: dp(144)
            // Cabang ini dulunya mati (tidak ada penulis island_x /
            // island_y di repo); sejak pil bisa di-drag, handlePillDrag
            // menulis kedua kunci itu saat drag selesai, jadi posisi
            // tersimpan dipakai tiap pil muncul kembali. Posisi Y
            // tersimpan pun tidak boleh naik melewati batas atas yang sama.
            val topOffset = area.topClearancePx(dp(12))
            window.gravity = Gravity.TOP or Gravity.START
            window.x = islandPrefs.getInt("island_x", 0)
                .coerceIn(0, (area.widthPx - viewWidth).coerceAtLeast(0))
            window.y = islandPrefs.getInt("island_y", topOffset)
                .coerceIn(topOffset, (area.heightPx - viewHeight).coerceAtLeast(topOffset))
            runCatching { windowManager.updateViewLayout(view, window) }
            return
        }
        val area = PagaskaIslandGeometry.read(context, windowManager, view)
        val viewWidth = view.width.takeIf { it > 0 } ?: dp(262)
        window.gravity = Gravity.TOP or Gravity.START
        window.x = when (position) {
            "TOP_LEFT" -> dp(12)
            "TOP_RIGHT" -> (area.widthPx - viewWidth - dp(12)).coerceAtLeast(0)
            else -> ((area.topCutout?.centerX() ?: (area.widthPx / 2)) - viewWidth / 2)
                .coerceIn(0, (area.widthPx - viewWidth).coerceAtLeast(0))
        }
        // Akar bug: topCutout.top selalu 0 (rect punch-hole mulai dari tepi
        // atas layar), jadi pil menempel tepi atas dan menimpa status bar.
        // Turunkan pil sampai di bawah status bar DAN di bawah cutout,
        // ditambah margin dp(12) agar konsisten dengan margin X di atas.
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
        const val MINI_TITLE_VISIBLE_MS = 4_000L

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
