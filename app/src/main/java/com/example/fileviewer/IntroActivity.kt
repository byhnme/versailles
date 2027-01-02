package com.example.fileviewer

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.VideoView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Layar pengenalan yang tampil sekali setelah aplikasi pertama kali dipasang.
 *
 * Latar belakang (dipilih otomatis, urutan prioritas):
 *   1. Video   : taruh file di  app/src/main/res/raw/intro_video.mp4   (diputar berulang, tanpa suara)
 *   2. Gambar  : taruh file di  app/src/main/res/drawable/intro_bg.jpg (atau .png), bergerak pelan (zoom)
 *   3. Animasi : kalau keduanya tidak ada, dipakai latar gradasi bergerak (aurora) + partikel melayang.
 *
 * Halaman terakhir meminta izin akses file (Akses semua file di Android 11+, izin penyimpanan di bawahnya).
 */
class IntroActivity : AppCompatActivity() {

    private data class Page(val icon: String, val title: String, val body: String)

    private val pages = listOf(
        Page("📖", "Selamat datang di Versailles reader", "Baca dan edit EPUB dalam satu aplikasi yang ringan."),
        Page("✨", "Alat yang lengkap", "Editor EPUB, Alat EPUB, tanda & catatan, pencarian, statistik baca, dan cadangan otomatis."),
        Page("🔐", "Izinkan akses file", "Agar bisa membuka dan menyimpan langsung di folder mana pun, aktifkan akses file untuk aplikasi ini.")
    )
    private var index = 0
    private var animating = false

    private lateinit var contentBox: LinearLayout
    private lateinit var iconView: TextView
    private lateinit var titleView: TextView
    private lateinit var bodyView: TextView
    private lateinit var statusView: TextView
    private lateinit var dots: LinearLayout
    private lateinit var skipBtn: TextView
    private lateinit var nextBtn: TextView
    private var bgVideo: VideoView? = null
    private var bgImage: ImageView? = null
    private var kenBurns: ValueAnimator? = null

    private val legacyStoragePermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val lastIndex get() = pages.size - 1

    // ---------------------------------------------------------------- izin

    private fun hasFileAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Hanya izin akses file. Izin notifikasi sengaja tidak diminta di sini: Alat EPUB memintanya sendiri saat dibutuhkan. */
    private fun askPermissions() = requestStorage()

    private fun requestStorage() {
        if (hasFileAccess()) { refresh(); return }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                try { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (x: Exception) { }
            }
        } else {
            legacyStoragePermission.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }
    }

    override fun onResume() {
        super.onResume()
        bgVideo?.let { try { it.start() } catch (e: Exception) { } }
        refresh()   // kembali dari layar pengaturan: perbarui status izin
    }

    override fun onPause() {
        bgVideo?.let { try { it.pause() } catch (e: Exception) { } }
        super.onPause()
    }

    override fun onDestroy() {
        kenBurns?.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0B1020.toInt()) }
        root.addView(buildBackground(), FrameLayout.LayoutParams(-1, -1))

        // lapisan gelap tipis supaya teks tetap terbaca di atas gambar / video
        root.addView(View(this).apply { setBackgroundColor(0x66000000) }, FrameLayout.LayoutParams(-1, -1))

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars())
            column.setPadding(dp(28), b.top + dp(16), dp(28), b.bottom + dp(20))
            ins
        }

        // ---- isi halaman
        contentBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        column.addView(contentBox, LinearLayout.LayoutParams(-1, 0, 1f).apply { gravity = Gravity.CENTER })
        contentBox.gravity = Gravity.CENTER

        iconView = TextView(this).apply {
            textSize = 58f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) }
        }
        contentBox.addView(iconView, LinearLayout.LayoutParams(dp(132), dp(132)))

        titleView = TextView(this).apply {
            textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setShadowLayer(8f, 0f, 2f, 0x66000000)
        }
        contentBox.addView(titleView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(32) })

        bodyView = TextView(this).apply {
            textSize = 16f; setTextColor(0xFFE6E9F2.toInt()); gravity = Gravity.CENTER
            setLineSpacing(0f, 1.25f)
            setShadowLayer(6f, 0f, 1f, 0x66000000)
        }
        contentBox.addView(bodyView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        statusView = TextView(this).apply {
            textSize = 14f; gravity = Gravity.CENTER; visibility = View.GONE
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        contentBox.addView(statusView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })

        // ---- indikator titik
        dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        column.addView(dots, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(22) })

        // ---- tombol
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        column.addView(row, LinearLayout.LayoutParams(-1, dp(52)))

        skipBtn = TextView(this).apply {
            text = "Lewati"; textSize = 15f; setTextColor(0xCCFFFFFF.toInt()); gravity = Gravity.CENTER
            setPadding(dp(18), 0, dp(18), 0)
            setOnClickListener { if (index < lastIndex) goTo(lastIndex) else finishIntro() }
        }
        row.addView(skipBtn, LinearLayout.LayoutParams(-2, -1))
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        nextBtn = TextView(this).apply {
            textSize = 16f; setTextColor(0xFF0B1020.toInt()); gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(30), 0, dp(30), 0)
            val shape = GradientDrawable().apply { cornerRadius = dp(26).toFloat(); setColor(Color.WHITE) }
            background = RippleDrawable(ColorStateList.valueOf(0x33000000), shape, null)
            setOnClickListener { onNext() }
        }
        row.addView(nextBtn, LinearLayout.LayoutParams(-2, -1))

        setContentView(root)

        // geser kiri/kanan untuk pindah halaman
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (Math.abs(vx) < 600 || Math.abs(vx) < Math.abs(vy)) return false
                if (vx < 0 && index < lastIndex) goTo(index + 1)
                else if (vx > 0 && index > 0) goTo(index - 1)
                return true
            }
        })
        contentBox.setOnTouchListener { _, ev -> gd.onTouchEvent(ev) }
        root.setOnTouchListener { _, ev -> gd.onTouchEvent(ev) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (index > 0) goTo(index - 1) else finishIntro() }
        })

        bind(animate = false)
        playEnter()
    }

    private fun buildBackground(): View {
        val frame = FrameLayout(this)
        // 1) video
        val vid = resources.getIdentifier("intro_video", "raw", packageName)
        if (vid != 0) {
            try {
                val v = VideoView(this)
                bgVideo = v
                frame.addView(v, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
                v.setVideoURI(Uri.parse("android.resource://$packageName/$vid"))
                v.setOnPreparedListener { mp ->
                    mp.isLooping = true
                    mp.setVolume(0f, 0f)
                    // VideoView hanya "fit": perbesar supaya memenuhi layar (seperti centerCrop)
                    val vw = mp.videoWidth.toFloat(); val vh = mp.videoHeight.toFloat()
                    val w = frame.width.toFloat(); val h = frame.height.toFloat()
                    if (vw > 0 && vh > 0 && w > 0 && h > 0) {
                        val fit = minOf(w / vw, h / vh)
                        val fill = max(w / vw, h / vh)
                        val s = fill / fit
                        v.scaleX = s; v.scaleY = s
                    }
                    v.start()
                }
                v.setOnErrorListener { _, _, _ ->
                    frame.removeView(v); bgVideo = null
                    frame.addView(AuroraView(this), 0, FrameLayout.LayoutParams(-1, -1))
                    true
                }
                return frame
            } catch (e: Exception) { bgVideo = null; frame.removeAllViews() }
        }
        // 2) gambar
        val img = resources.getIdentifier("intro_bg", "drawable", packageName)
        if (img != 0) {
            val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageResource(img) }
            bgImage = iv
            frame.addView(iv, FrameLayout.LayoutParams(-1, -1))
            kenBurns = ValueAnimator.ofFloat(1f, 1.18f).apply {
                duration = 14000; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE
                interpolator = LinearInterpolator()
                addUpdateListener { val s = it.animatedValue as Float; iv.scaleX = s; iv.scaleY = s }
                start()
            }
            return frame
        }
        // 3) animasi bawaan
        frame.addView(AuroraView(this), FrameLayout.LayoutParams(-1, -1))
        return frame
    }

    // ---------------------------------------------------------------- halaman

    private fun onNext() {
        if (index < lastIndex) { goTo(index + 1); return }
        if (hasFileAccess()) finishIntro() else askPermissions()
    }

    private fun goTo(target: Int) {
        if (animating || target == index || target !in 0..lastIndex) return
        animating = true
        val dir = if (target > index) 1 else -1
        contentBox.animate().alpha(0f).translationX(-dir * dp(48).toFloat()).setDuration(170)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    contentBox.animate().setListener(null)
                    index = target
                    bind(animate = true)
                    contentBox.translationX = dir * dp(48).toFloat()
                    contentBox.animate().alpha(1f).translationX(0f).setDuration(220).setListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(a: Animator) { contentBox.animate().setListener(null); animating = false }
                    }).start()
                    playEnter()
                }
            }).start()
    }

    /** Isi teks, titik, dan tombol sesuai halaman aktif. */
    private fun bind(animate: Boolean) {
        val p = pages[index]
        iconView.text = p.icon
        titleView.text = p.title
        bodyView.text = p.body
        buildDots()
        refresh()
    }

    private fun refresh() {
        if (!::nextBtn.isInitialized) return
        val last = index == lastIndex
        if (last) {
            val ok = hasFileAccess()
            statusView.visibility = View.VISIBLE
            statusView.text = if (ok) "✓ Akses file sudah aktif" else "Akses file belum aktif"
            statusView.setTextColor(if (ok) 0xFF9BE7A6.toInt() else 0xFFFFD59E.toInt())
            nextBtn.text = if (ok) "Mulai" else "Izinkan akses file"
            skipBtn.text = if (ok) "" else "Nanti saja"
            skipBtn.visibility = if (ok) View.INVISIBLE else View.VISIBLE
        } else {
            statusView.visibility = View.GONE
            nextBtn.text = "Lanjut"
            skipBtn.text = "Lewati"
            skipBtn.visibility = View.VISIBLE
        }
    }

    private fun buildDots() {
        dots.removeAllViews()
        for (i in pages.indices) {
            val active = i == index
            val d = View(this).apply {
                background = GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setColor(if (active) Color.WHITE else 0x66FFFFFF) }
            }
            dots.addView(d, LinearLayout.LayoutParams(if (active) dp(22) else dp(8), dp(8)).apply { marginStart = dp(4); marginEnd = dp(4) })
            if (active) {   // titik aktif memanjang dengan halus
                d.scaleX = 0.4f
                d.animate().scaleX(1f).setDuration(260).start()
            }
        }
    }

    /** Animasi masuk: ikon membal, judul dan isi naik bergantian. */
    private fun playEnter() {
        iconView.scaleX = 0.5f; iconView.scaleY = 0.5f; iconView.alpha = 0f
        iconView.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(520)
            .setInterpolator(OvershootInterpolator(1.6f)).start()
        listOf(titleView, bodyView, statusView).forEachIndexed { i, v ->
            v.translationY = dp(18).toFloat()
            v.animate().translationY(0f).setStartDelay(120L + i * 90L).setDuration(380).start()
        }
        // denyut halus pada ikon selama halaman tampil
        iconView.postDelayed({
            if (!isFinishing) iconView.animate().scaleX(1.06f).scaleY(1.06f).setDuration(1100).setStartDelay(0)
                .withEndAction { if (!isFinishing) iconView.animate().scaleX(1f).scaleY(1f).setDuration(1100).start() }.start()
        }, 560)
    }

    private fun finishIntro() {
        getSharedPreferences("s", Context.MODE_PRIVATE).edit().putBoolean("intro_done", true).apply()
        finish()
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    // ---------------------------------------------------------------- latar animasi bawaan

    /** Gradasi bergerak (aurora) + partikel kecil yang melayang naik. Tanpa aset gambar. */
    private class AuroraView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var t = 0f
        private val blobColors = intArrayOf(0xFF6C4DFF.toInt(), 0xFF00B3A4.toInt(), 0xFFFF4D8D.toInt(), 0xFF2F80ED.toInt())
        private val bx = floatArrayOf(0.20f, 0.85f, 0.30f, 0.80f)
        private val by = floatArrayOf(0.20f, 0.30f, 0.80f, 0.85f)
        private val br = floatArrayOf(0.70f, 0.60f, 0.65f, 0.55f)
        private var shaders: Array<RadialGradient?> = arrayOfNulls(4)
        private val seeds = FloatArray(22) { (it * 0.6180339f) % 1f }
        private val anim = ValueAnimator.ofFloat(0f, (2 * PI).toFloat()).apply {
            duration = 20000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
        override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            val base = max(w, h).toFloat()
            for (i in 0 until 4) {
                val r = base * br[i]
                // gradien dibuat sekali di titik (0,0), digeser dengan translate saat menggambar
                shaders[i] = RadialGradient(0f, 0f, r, (blobColors[i] and 0x00FFFFFF) or 0x99000000.toInt(),
                    blobColors[i] and 0x00FFFFFF, Shader.TileMode.CLAMP)
            }
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            c.drawColor(0xFF0B1020.toInt())
            val base = max(w, h)
            for (i in 0 until 4) {
                val ph = i * 1.7f
                val x = w * (bx[i] + 0.16f * sin(t + ph))
                val y = h * (by[i] + 0.12f * cos(t * 1f + ph * 1.3f))
                paint.shader = shaders[i]
                c.save(); c.translate(x, y); c.drawCircle(0f, 0f, base * br[i], paint); c.restore()
            }
            paint.shader = null
            for (i in seeds.indices) {
                val k = 1 + i % 3                                   // kelipatan bulat, jadi putarannya mulus
                val frac = ((t / (2 * PI).toFloat()) * k + seeds[i]) % 1f
                val x = w * ((seeds[i] * 7.3f) % 1f) + 22f * sin(t * k + seeds[i] * 6f)
                val y = h * (1f - frac)
                val a = sin(PI.toFloat() * frac)                    // memudar di bawah dan atas
                paint.color = Color.argb((70 * a).toInt().coerceIn(0, 255), 255, 255, 255)
                c.drawCircle(x, y, (2f + (i % 4)) * resources.displayMetrics.density, paint)
            }
        }
    }
}
