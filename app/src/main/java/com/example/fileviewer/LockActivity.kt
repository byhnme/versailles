package com.example.fileviewer

import androidx.appcompat.app.AppCompatActivity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

object Lock {
    var locked = true
    var fails = 0
    var waitUntil = 0L
    fun prefs(c: Context) = c.getSharedPreferences("app_lock", 0)
    fun enabled(c: Context) = prefs(c).contains("hash")
}

/** Kunci milik aplikasi (PIN, kata sandi, atau pola), tidak memakai kunci layar HP. */
class LockActivity : AppCompatActivity() {
    private val pal by lazy { AppStyle.paletteFromPrefs(this) }
    private val sch get() = pal.s
    private var type = "pin"
    private var first: String? = null
    private var creating = false
    private lateinit var info: TextView
    private val setup get() = intent.getBooleanExtra("setup", false)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        AppStyle.loadScales(this)
        window.statusBarColor = sch.surface
        window.decorView.setBackgroundColor(sch.surface)
        @Suppress("DEPRECATION")
        if (!pal.dark) window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        SystemNav.transparent(window, pal.dark)
        if (!EpubCore.available) { Lock.locked = false; finish(); return }
        if (Lock.enabled(this)) { type = Lock.prefs(this).getString("type", "pin")!!; show("Buka kunci") }
        else if (setup) choose() else finish()
    }

    private fun choose() {
        val types = arrayOf("pin", "password", "pattern")
        FBuilder(this) { pal }.setTitle("Jenis kunci")
            .setItems(arrayOf("PIN", "Kata sandi", "Pola")) { _, w -> type = types[w]; creating = true; first = null; show("Buat kunci baru") }
            .setOnCancelListener { finish() }.show()
    }

    private fun show(title: String) {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            val p = (32 * dp).toInt(); setPadding(p, p, p, p)
        }
        val icon = ImageView(this).apply { AppIcons.set(context, this, "lock", sch.onSecondaryContainer); Ed.iconTile(this, sch); val p = (16 * dp).toInt(); setPadding(p, p, p, p) }
        box.addView(icon, LinearLayout.LayoutParams((72 * dp).toInt(), (72 * dp).toInt()).apply { bottomMargin = (20 * dp).toInt() })
        info = TextView(this).apply { text = title; gravity = Gravity.CENTER; setTextColor(sch.onSurface); M3.Type.apply(this, M3.Type.R.HeadlineSmall, sch.onSurface); setPadding(0, 0, 0, (24 * dp).toInt()) }
        box.addView(info)
        if (type == "pattern") box.addView(PatternView(this, sch.primary, sch.outlineVariant) { submit(it) }, LinearLayout.LayoutParams((280 * dp).toInt(), (280 * dp).toInt()))
        else {
            val input = EditText(this).apply {
                setSingleLine(); gravity = Gravity.CENTER; setTextColor(sch.onSurface)
                inputType = if (type == "pin") InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                Ed.searchBar(this, sch); setPadding((20 * dp).toInt(), (14 * dp).toInt(), (20 * dp).toInt(), (14 * dp).toInt())
            }
            box.addView(input, LinearLayout.LayoutParams((280 * dp).toInt(), -2))
            box.addView(TextView(this).apply {
                text = "Lanjut"; gravity = Gravity.CENTER; M3.Type.apply(this, M3.Type.R.LabelLarge, sch.onPrimary)
                Ed.filled(this, sch); isClickable = true
                setOnClickListener { submit(input.text.toString()); input.setText("") }
            }, LinearLayout.LayoutParams((280 * dp).toInt(), (48 * dp).toInt()).apply { topMargin = (16 * dp).toInt() })
        }
        setContentView(android.widget.FrameLayout(this).apply { fitsSystemWindows = true; background = Ed.backdrop(sch); addView(box, android.widget.FrameLayout.LayoutParams(-1, -1)) })
        AppStyle.apply(this, box); Lang.translateNow(box)
    }

    private fun submit(secret: String) {
        if (secret.length < 4) { info.text = Lang.tr("Minimal 4 angka, huruf, atau titik"); return }
        val p = Lock.prefs(this)
        if (creating) {
            if (first == null) { first = secret; show("Ulangi sekali lagi"); return }
            if (first != secret) { first = null; show("Tidak sama, ulangi dari awal"); return }
            val salt = java.util.UUID.randomUUID().toString()
            p.edit().putString("type", type).putString("salt", salt).putString("hash", EpubCore().lockHash(secret, salt)).apply()
            Lock.locked = false; finish(); return
        }
        val wait = (Lock.waitUntil - SystemClock.elapsedRealtime()) / 1000
        if (wait > 0) { info.text = Lang.t("Tunggu $wait detik", "Wait $wait seconds"); return }
        if (EpubCore().lockHash(secret, p.getString("salt", "")!!) != p.getString("hash", null)) {
            if (++Lock.fails >= 5) { Lock.fails = 0; Lock.waitUntil = SystemClock.elapsedRealtime() + 30_000 }
            info.text = Lang.tr("Salah, coba lagi"); return
        }
        Lock.fails = 0; Lock.locked = false
        if (!setup) { finish(); return }
        FBuilder(this) { pal }.setTitle("Kunci aplikasi")
            .setItems(arrayOf("Ganti kunci", "Matikan kunci")) { _, w -> if (w == 0) choose() else { p.edit().clear().apply(); finish() } }
            .setOnCancelListener { finish() }.show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!setup) moveTaskToBack(true) else finish()
    }
}

/** Pola 3x3; hasilnya deretan nomor titik, mis. "0124". */
class PatternView(c: Context, private val on: Int, private val off: Int, private val done: (String) -> Unit) : View(c) {
    private val picked = ArrayList<Int>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 8f }
    private fun cx(i: Int) = width * (i % 3 * 2 + 1) / 6f
    private fun cy(i: Int) = height * (i / 3 * 2 + 1) / 6f

    override fun onDraw(g: Canvas) {
        paint.color = on
        for (i in 1 until picked.size) g.drawLine(cx(picked[i - 1]), cy(picked[i - 1]), cx(picked[i]), cy(picked[i]), paint)
        for (i in 0..8) {
            paint.color = if (i in picked) on else off
            g.drawCircle(cx(i), cy(i), width / 22f, paint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) { picked.clear(); parent.requestDisallowInterceptTouchEvent(true) }
        for (i in 0..8) if (i !in picked && Math.hypot((e.x - cx(i)).toDouble(), (e.y - cy(i)).toDouble()) < width / 10.0) picked.add(i)
        if (e.action == MotionEvent.ACTION_UP && picked.isNotEmpty()) { done(picked.joinToString("")); picked.clear() }
        invalidate()
        return true
    }
}
