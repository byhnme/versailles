package com.example.fileviewer

import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.SeekBar
import android.widget.ScrollView
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import kotlin.math.abs

/** Pemutar video: ketuk ganda ±10 detik, geser mendatar untuk maju/mundur, geser tegak kiri = terang, kanan = volume. */
@androidx.annotation.OptIn(UnstableApi::class)
class VideoActivity : AppCompatActivity() {
    companion object { var proxyPort = 0 }   // proxy DNS milik browser; 0 = tidak dipakai

    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private lateinit var controls: FrameLayout
    private lateinit var panel: FrameLayout
    private lateinit var seek: SeekBar
    private lateinit var volume: SeekBar
    private lateinit var time: TextView
    private lateinit var playBtn: ImageView
    private lateinit var unlock: ImageView
    private lateinit var source: OkHttpDataSource.Factory
    private var urls = arrayOf<String>()
    private var labels = arrayOf<String>()
    private var allHeaders = arrayOf<String>()
    private var index = 0
    private var resumeAfter = false
    private var subUri: String? = null   // berkas subtitel yang dimuat pengguna
    private var subFor = -1              // video yang memakainya
    private fun prefs() = getSharedPreferences("video_set", MODE_PRIVATE)
    private val pickSubtitle = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addSubtitle(uri)
    }
    private var seeking = false
    private var stats = false
    private val accent = 0xFF33C3DD.toInt()
    private lateinit var hint: TextView
    private var locked = false
    private var posKey = ""
    private val hideHint = Runnable { hint.visibility = View.GONE }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        urls = intent.getStringArrayExtra("urls") ?: intent.getStringExtra("url")?.let { arrayOf(it) } ?: return finish()
        labels = intent.getStringArrayExtra("labels") ?: urls
        allHeaders = intent.getStringArrayExtra("headers") ?: Array(urls.size) { "" }
        index = savedInstanceState?.getInt("index") ?: 0
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)

        val client = OkHttpClient.Builder().apply {
            if (proxyPort > 0) proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort)))
        }.build()
        source = OkHttpDataSource.Factory(client)

        player = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(this, source))).build()
        view = PlayerView(this).apply { this.player = this@VideoActivity.player; setBackgroundColor(Color.BLACK); keepScreenOn = true; useController = false }
        hint = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER; compoundDrawablePadding = dp(6); minWidth = dp(96)
            background = GradientDrawable().apply { setColor(0x99000000.toInt()); cornerRadius = dp(18).toFloat() }
            setPadding(dp(18), dp(12), dp(18), dp(12)); visibility = View.GONE
        }
        buildControls()
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view, FrameLayout.LayoutParams(-1, -1))
            addView(controls, FrameLayout.LayoutParams(-1, -1))
            addView(panel, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { rightMargin = dp(12); bottomMargin = dp(92); topMargin = dp(12) })
            addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        })
        gestures()

        player.addListener(object : Player.Listener {
            private var oriented = false
            override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) {
                if (oriented || size.width == 0 || size.height == 0) return
                oriented = true
                requestedOrientation = if (size.width > size.height) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { AppIcons.set(this@VideoActivity, playBtn, if (isPlaying) "pause" else "play", Color.WHITE); if (isPlaying) keep() }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && prefs().getBoolean("autoNext", false) && index < urls.size - 1) load(index + 1, 0L)
                else if (state == Player.STATE_ENDED) { panel.visibility = View.GONE; if (!locked) controls.visibility = View.VISIBLE
                    AppIcons.set(this@VideoActivity, playBtn, "play", Color.WHITE) }
            }
            override fun onPlayerError(error: PlaybackException) { val code = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
                show("Video tidak bisa diputar: ${error.errorCodeName}" + (if (code != null) " (HTTP $code)" else ""), 10000) }
        })
        subUri = savedInstanceState?.getString("sub")
        subFor = savedInstanceState?.getInt("subFor", -1) ?: -1
        applySubtitleStyle()
        applyRepeat()
        load(index, savedInstanceState?.getLong("pos"))
        ticker.run()
    }

    private fun load(i: Int, at: Long? = null) {
        if (posKey.isNotEmpty()) savePosition()
        index = i
        val url = urls[i]
        // "Nama: nilai" per baris, sama seperti yang dipakai pengunduh
        val headers = allHeaders.getOrElse(i) { "" }.lines().filter { ": " in it }.associate { it.substringBefore(": ") to it.substringAfter(": ") }
        source.setDefaultRequestProperties(headers)
        headers["User-Agent"]?.let { source.setUserAgent(it) }
        // beritahu jenis berkas dari alamatnya supaya HLS/DASH dikenali walau ada query di belakang
        val path = (Uri.parse(url).path ?: "").lowercase()
        val item = MediaItem.Builder().setUri(url)
        if (path.endsWith(".m3u8")) item.setMimeType("application/x-mpegURL")
        if (path.endsWith(".mpd")) item.setMimeType("application/dash+xml")
        val file = subUri
        if (file != null && subFor == i) {
            val name = fileName(Uri.parse(file)).lowercase()
            item.setSubtitleConfigurations(listOf(MediaItem.SubtitleConfiguration.Builder(Uri.parse(file))
                .setMimeType(if (name.endsWith(".vtt")) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP)
                .setLabel(fileName(Uri.parse(file))).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()))
        }
        player.setMediaItem(item.build())
        player.prepare()
        posKey = url
        player.seekTo(at ?: getSharedPreferences("video", MODE_PRIVATE).getLong(url, 0L))
        player.playWhenReady = true
    }

    private fun icon(name: String, label: String, run: () -> Unit) = ImageView(this).apply {
        AppIcons.set(context, this, name, Color.WHITE); contentDescription = label
        setPadding(dp(9), dp(9), dp(9), dp(9)); setOnClickListener { run(); keep() }
    }
    private fun text(t: String, size: Float = 13f, col: Int = Color.WHITE) = TextView(this).apply { text = t; textSize = size; setTextColor(col) }
    private fun sq() = LinearLayout.LayoutParams(dp(40), dp(40))

    private fun bar(max: Int, onUser: (Int) -> Unit, onDone: (Int) -> Unit = {}) = SeekBar(this).apply {
        this.max = max
        progressTintList = ColorStateList.valueOf(accent); thumbTintList = ColorStateList.valueOf(Color.WHITE)
        progressBackgroundTintList = ColorStateList.valueOf(0x66FFFFFF)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar?, p: Int, user: Boolean) { if (user) { onUser(p); keep() } }
            override fun onStartTrackingTouch(b: SeekBar?) { seeking = true }
            override fun onStopTrackingTouch(b: SeekBar) { seeking = false; onDone(b.progress) }
        })
    }

    private fun buildControls() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(6), dp(12), dp(18))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC000000.toInt(), 0))
            addView(icon("chev_l", "Kembali") { finish() }, sq())
            addView(text(intent.getStringExtra("title") ?: "Video", 15f).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4) })
            addView(icon("unlock", "Kunci") { setLocked(true) }, sq())
        }
        seek = bar(1000, { p -> if (player.duration > 0) show(clock(player.duration * p / 1000)) },
            { p -> if (player.duration > 0) player.seekTo(player.duration * p / 1000) })
        playBtn = icon("pause", "Putar atau jeda") {
            if (player.isPlaying) player.pause()
            else {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                else if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
        }
        time = text("", 12f)
        val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        var before = maxVol / 2
        lateinit var mute: ImageView
        volume = bar(maxVol, { audio.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) })
        mute = icon("volume", "Bisukan") {
            val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (now > 0) before = now
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, if (now > 0) 0 else before, 0)
            AppIcons.set(this, mute, if (now > 0) "mute" else "volume", Color.WHITE)
        }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(playBtn, sq())
            if (urls.size > 1) addView(icon("skip_next", "Video berikutnya") { load((index + 1) % urls.size, 0L) }, sq())
            addView(mute, sq())
            if (resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels) addView(volume, LinearLayout.LayoutParams(dp(96), -2))
            addView(time, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(6) })
            if (urls.size > 1) addView(icon("list", "Daftar video") { playlist() }, sq())
            addView(icon("music", "Trek audio") { audioPanel() }, sq())
            addView(icon("subtitle", "Subtitel") { subtitlePanel() }, sq())
            addView(icon("gear", "Setelan") { settings() }, sq())
            if (Build.VERSION.SDK_INT >= 26 && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
                addView(icon("pip", "Gambar dalam gambar") { enterPictureInPictureMode(PictureInPictureParams.Builder().build()) }, sq())
            addView(icon("fullscreen", "Layar penuh") {
                requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }, sq())
        }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(18), dp(8), dp(8))
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0))
            addView(seek, LinearLayout.LayoutParams(-1, -2))
            addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        controls = FrameLayout(this).apply {
            addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        unlock = icon("lock", "Buka kunci") { setLocked(false) }.apply { setBackgroundColor(0x99000000.toInt()) }
        panel = FrameLayout(this).apply {
            background = GradientDrawable().apply { setColor(0xF21B1F27.toInt()); cornerRadius = dp(10).toFloat() }
            isClickable = true; visibility = View.GONE
        }
    }

    private fun setLocked(on: Boolean) {
        locked = on; panel.visibility = View.GONE
        controls.visibility = if (on) View.GONE else View.VISIBLE
        (unlock.parent as? android.view.ViewGroup)?.removeView(unlock)
        if (on) (controls.parent as FrameLayout).addView(unlock, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(12), dp(12), 0) })
        else keep()
    }

    /** Kontrol sembunyi sendiri setelah 4 detik selagi video berjalan dan tidak ada panel terbuka. */
    private fun keep() {
        controls.removeCallbacks(hide)
        controls.postDelayed(hide, 4000)
    }
    private val hide = Runnable { if (player.isPlaying && panel.visibility != View.VISIBLE && !seeking) controls.visibility = View.GONE }
    private val ticker = object : Runnable {
        override fun run() {
            val d = player.duration.coerceAtLeast(0)
            if (!seeking && d > 0) seek.progress = (player.currentPosition * 1000 / d).toInt()
            time.text = clock(player.currentPosition) + " / " + clock(d)
            volume.progress = (getSystemService(Context.AUDIO_SERVICE) as AudioManager).getStreamVolume(AudioManager.STREAM_MUSIC)
            controls.postDelayed(this, 500)
        }
    }

    // ---------- panel: setelan, audio & subtitel, daftar video ----------
    private fun open(width: Int, fill: (LinearLayout) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        fill(box)
        panel.removeAllViews()
        panel.addView(ScrollView(this).apply { addView(box) }, FrameLayout.LayoutParams(dp(width), -2))
        panel.visibility = View.VISIBLE
    }

    private fun line(box: LinearLayout, ic: String?, label: String, value: String = "", on: Boolean = false, run: () -> Unit) {
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(9), dp(8), dp(9))
            if (on) setBackgroundColor(0x33FFFFFF)
            if (ic != null) addView(ImageView(context).apply { AppIcons.set(context, this, ic, Color.WHITE) }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(10) })
            addView(text(label), LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(value, 12f, 0xFFB0B6C0.toInt()))
            setOnClickListener { run() }
        })
    }

    private class Track(val group: Tracks.Group, val i: Int) { val format get() = group.getTrackFormat(i) }
    private fun tracks(type: Int) = player.currentTracks.groups.filter { it.type == type }
        .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { Track(g, it) } }
    private fun name(t: Track) = t.format.label ?: t.format.language?.let { java.util.Locale.forLanguageTag(it).displayLanguage } ?: "Trek ${t.i + 1}"

    private fun choose(type: Int, t: Track?, off: Boolean = false) {
        val p = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, off)
        if (t != null) p.addOverride(TrackSelectionOverride(t.group.mediaTrackGroup, t.i))
        player.trackSelectionParameters = p.build()
    }

    private fun settings(): Unit = open(280) { box ->
        val video = tracks(C.TRACK_TYPE_VIDEO).sortedByDescending { it.format.height }
        val picked = player.trackSelectionParameters.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
        line(box, "chart", "Kualitas", if (picked == null) "Otomatis" else "${picked.mediaTrackGroup.getFormat(picked.trackIndices[0]).height}p") {
            open(220) { q ->
                line(q, null, "Otomatis", on = picked == null) { choose(C.TRACK_TYPE_VIDEO, null); settings() }
                video.forEach { t ->
                    line(q, null, if (t.format.height > 0) "${t.format.height}p" else name(t),
                        if (t.format.bitrate > 0) "%.1f Mbps".format(t.format.bitrate / 1e6) else "") { choose(C.TRACK_TYPE_VIDEO, t); settings() }
                }
            }
        }
        val speed = player.playbackParameters.speed
        line(box, "speed", "Kecepatan", "${speed}x") {
            open(180) { q -> listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { v -> line(q, null, "${v}x", on = v == speed) { player.setPlaybackSpeed(v); settings() } } }
        }
        line(box, "music", "Audio") { audioPanel() }
        line(box, "subtitle", "Subtitel") { subtitlePanel() }
        val repeat = prefs().getBoolean("repeat", false)
        line(box, "refresh", "Ulangi video", if (repeat) "Aktif" else "Mati") {
            prefs().edit().putBoolean("repeat", !repeat).apply(); applyRepeat(); settings()
        }
        val next = prefs().getBoolean("autoNext", false)
        line(box, "skip_next", "Putar berikutnya otomatis", if (next) "Aktif" else "Mati") {
            prefs().edit().putBoolean("autoNext", !next).apply(); settings()
        }
        line(box, "info", "Statistik video", if (stats) "Aktif" else "Mati") {
            stats = !stats
            val f = player.videoFormat
            if (stats) show("${f?.width ?: 0}×${f?.height ?: 0} · ${f?.codecs ?: f?.sampleMimeType ?: "-"} · buffer ${player.totalBufferedDuration / 1000} dtk", 5000)
            settings()
        }
        val zoom = view.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        line(box, "fit", "Rasio tampilan", if (zoom) "Isi layar" else "Pas layar") {
            view.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            settings()
        }
    }

    private fun fileName(u: Uri): String = try {
        contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Throwable) { null } ?: (u.lastPathSegment ?: "subtitel")

    private fun addSubtitle(uri: Uri) {
        val n = fileName(uri).lowercase()
        if (!n.endsWith(".srt") && !n.endsWith(".vtt")) { show("Pilih berkas .srt atau .vtt", 3000); return }
        try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { }
        subUri = uri.toString(); subFor = index
        choose(C.TRACK_TYPE_TEXT, null)   // pastikan subtitel tidak sedang dimatikan
        load(index, player.currentPosition)
        show("Subtitel dimuat", 1500)
    }

    private fun applySubtitleStyle() {
        val v = view.subtitleView ?: return
        val back = intArrayOf(Color.TRANSPARENT, 0x99000000.toInt(), Color.BLACK)[prefs().getInt("subBack", 1)]
        v.setApplyEmbeddedStyles(false)
        v.setFractionalTextSize(floatArrayOf(0.040f, 0.0533f, 0.070f, 0.090f)[prefs().getInt("subSize", 1)])
        v.setStyle(CaptionStyleCompat(Color.WHITE, back, Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null))
    }

    private fun applyRepeat() {
        player.repeatMode = if (prefs().getBoolean("repeat", false)) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    private fun heading(box: LinearLayout, title: String) {
        box.addView(text(title).apply { setTypeface(null, Typeface.BOLD); setPadding(dp(8), dp(6), dp(8), dp(6)) })
    }

    private fun audioPanel(): Unit = open(240) { box ->
        heading(box, "Bahasa audio")
        val list = tracks(C.TRACK_TYPE_AUDIO)
        if (list.isEmpty()) line(box, null, "Tidak ada pilihan audio") { }
        list.forEach { t -> line(box, null, name(t), on = t.group.isTrackSelected(t.i)) { choose(C.TRACK_TYPE_AUDIO, t); audioPanel() } }
    }

    private fun subtitlePanel(): Unit = open(240) { box ->
        heading(box, "Subtitel")
        val subs = tracks(C.TRACK_TYPE_TEXT)
        line(box, "file", "Muat dari file (.srt / .vtt)") { panel.visibility = View.GONE; pickSubtitle.launch(arrayOf("*/*")) }
        if (subs.isEmpty()) line(box, null, "Video ini tidak punya subtitel") { }
        else {
            line(box, null, "Mati", on = subs.none { it.group.isTrackSelected(it.i) }) { choose(C.TRACK_TYPE_TEXT, null, true); subtitlePanel() }
            subs.forEach { t -> line(box, null, name(t), on = t.group.isTrackSelected(t.i)) { choose(C.TRACK_TYPE_TEXT, t); subtitlePanel() } }
        }
        val size = prefs().getInt("subSize", 1)
        val back = prefs().getInt("subBack", 1)
        line(box, null, "Ukuran", listOf("Kecil", "Sedang", "Besar", "Sangat besar")[size]) {
            prefs().edit().putInt("subSize", (size + 1) % 4).apply(); applySubtitleStyle(); subtitlePanel()
        }
        line(box, null, "Latar", listOf("Tanpa", "Semi hitam", "Hitam")[back]) {
            prefs().edit().putInt("subBack", (back + 1) % 3).apply(); applySubtitleStyle(); subtitlePanel()
        }
    }

    private fun playlist(): Unit = open(280) { box ->
        box.addView(text("Video di halaman ini", 14f).apply { setTypeface(null, Typeface.BOLD); setPadding(dp(8), dp(6), dp(8), dp(8)) })
        urls.indices.forEach { i ->
            line(box, if (i == index) "check" else "play", "Video ${i + 1} · ${Uri.parse(urls[i]).host ?: ""}", labels[i], i == index) { panel.visibility = View.GONE; load(i) }
        }
    }

    /** [side]: Gravity.START / END untuk ketuk ganda, 0 = tengah. */
    private fun show(text: String, ms: Long = 700, ic: String? = null, side: Int = 0) {
        hint.text = text
        val d = ic?.let { AppIcons.drawable(this, it, Color.WHITE).apply { setBounds(0, 0, dp(28), dp(28)) } }
        hint.setCompoundDrawables(null, d, null, null)
        hint.layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or (if (side == 0) Gravity.CENTER_HORIZONTAL else side))
            .apply { leftMargin = dp(48); rightMargin = dp(48) }
        hint.visibility = View.VISIBLE
        hint.removeCallbacks(hideHint); hint.postDelayed(hideHint, ms)
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private fun gestures() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var mode = 0   // 1 = cari posisi, 2 = terang, 3 = volume
        var startPos = 0L; var startVol = 0; var startLight = 0f; var target = 0L
        val d = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                mode = 0
                startPos = player.currentPosition
                startVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                startLight = window.attributes.screenBrightness.let { if (it < 0) 0.5f else it }
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) unlock.visibility = if (unlock.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                else if (panel.visibility == View.VISIBLE) { panel.visibility = View.GONE; keep() }
                else if (controls.visibility == View.VISIBLE) controls.visibility = View.GONE
                else { controls.visibility = View.VISIBLE; keep() }
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val forward = e.x > view.width / 2
                player.seekTo((player.currentPosition + if (forward) 10_000 else -10_000).coerceAtLeast(0))
                show(if (forward) "+10 dtk" else "−10 dtk", 700, if (forward) "skip_next" else "skip_prev", if (forward) Gravity.END else Gravity.START)
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (locked || e1 == null) return true
                val mx = e2.x - e1.x; val my = e1.y - e2.y
                if (mode == 0) mode = if (abs(mx) > abs(my)) 1 else if (e1.x < view.width / 2) 2 else 3
                val part = my / view.height.coerceAtLeast(1)
                if (mode == 1) {
                    val max = if (player.duration > 0) player.duration else Long.MAX_VALUE
                    target = (startPos + (mx / view.width.coerceAtLeast(1) * 120_000).toLong()).coerceIn(0, max)
                    show(clock(target), 3000)
                } else if (mode == 2) {
                    val light = (startLight + part).coerceIn(0.02f, 1f)
                    window.attributes = window.attributes.apply { screenBrightness = light }
                    show("Terang ${(light * 100).toInt()}%", 700, "sun")
                } else {
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val vol = (startVol + part * max).toInt().coerceIn(0, max)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)
                    show("Volume ${vol * 100 / max.coerceAtLeast(1)}%", 700, if (vol == 0) "mute" else "volume")
                }
                return true
            }
        })
        view.setOnTouchListener { _, ev ->
            d.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP && mode == 1) { player.seekTo(target); show(clock(target)); mode = 0 }
            true
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        panel.visibility = View.GONE
        controls.visibility = if (isInPictureInPictureMode || locked) View.GONE else View.VISIBLE
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::player.isInitialized) { outState.putLong("pos", player.currentPosition); outState.putInt("index", index); outState.putString("sub", subUri); outState.putInt("subFor", subFor) }
    }

    // posisi terakhir diingat per video; yang sudah hampir selesai diulang dari awal
    override fun onStop() {
        super.onStop()
        if (!::player.isInitialized) return
        resumeAfter = player.playWhenReady
        player.pause()
        savePosition()
    }
    private fun savePosition() {
        val at = player.currentPosition
        val e = getSharedPreferences("video", MODE_PRIVATE).edit()
        if (at > 5_000 && (player.duration <= 0 || at < player.duration - 10_000)) e.putLong(posKey, at) else if (player.duration > 0) e.remove(posKey)
        e.apply()
    }
    override fun onStart() {
        super.onStart()
        if (resumeAfter && ::player.isInitialized) { player.play(); resumeAfter = false }
    }
    override fun onDestroy() { if (::player.isInitialized) { controls.removeCallbacks(ticker); player.release() }; super.onDestroy() }
}
