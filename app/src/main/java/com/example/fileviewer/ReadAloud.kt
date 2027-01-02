package com.example.fileviewer

import android.app.Activity
import android.graphics.Rect
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Spannable
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.view.Gravity
import android.view.WindowManager
import android.widget.EditText
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/**
 * Bacakan bab dengan suara bawaan Android, kalimat demi kalimat dengan sorotan.
 * Sorotannya bukan BackgroundColorSpan supaya tidak pernah ikut tersimpan ke isi buku.
 */
class ReadAloud(
    private val act: Activity, private val editor: EditText, private val scroll: ScrollView, private val host: FrameLayout,
    private val scheme: () -> M3.Scheme, private val covered: () -> Int, private val canRead: () -> Boolean, private val nextChapter: () -> Boolean, private val say: (String) -> Unit,
    private val pages: () -> BookColumnsView?,
    private val relayout: () -> Unit
) {
    private class Mark : CharacterStyle() {
        override fun updateDrawState(tp: TextPaint) { tp.bgColor = 0x66FFC107 }
    }

    private val core by lazy { EpubCore() }
    private var tts: TextToSpeech? = null
    private var ready = false
    private var parts: List<Pair<Int, Int>> = emptyList()
    private var source = ""
    private var index = 0
    private var gen = 0
    private var playing = false
    private var rate = act.getSharedPreferences("s", 0).getFloat("ttsRate", 1f)
    private val mark = Mark()
    private var bar: LinearLayout? = null
    private var toggle: ImageView? = null
    private var progress: TextView? = null
    // pemutar selalu duduk di atas bilah bawah aplikasi, juga saat bilah itu disembunyikan atau muncul
    private val place = ViewTreeObserver.OnPreDrawListener { bar?.translationY = -covered().toFloat(); true }

    private fun showState() {
        val t = toggle ?: return
        AppIcons.set(act, t, if (playing) "pause" else "play", scheme().onPrimary)
        t.contentDescription = if (playing) "Jeda" else "Putar"
        progress?.text = if (parts.isEmpty()) "Menyiapkan suara…" else
            (if (playing) "Membacakan" else "Dijeda") + Lang.t(" · kalimat ${(index + 1).coerceAtMost(parts.size)} dari ${parts.size}", " · sentence ${(index + 1).coerceAtMost(parts.size)} of ${parts.size}")
    }

    val active get() = bar != null

    fun start() {
        if (!EpubCore.available) { say("Modul Rust tidak termuat"); return }
        if (!canRead()) { say(Lang.t("Buka buku dalam mode baca (bukan edit) untuk dibacakan", "Open the book in reading mode (not editing) to have it read aloud")); return }
        showBar()
        if (tts == null) {
            tts = TextToSpeech(act.applicationContext) { status ->
                act.runOnUiThread {
                    if (status != TextToSpeech.SUCCESS) { say("Suara teks tidak tersedia di HP ini"); stop(); return@runOnUiThread }
                    ready = true
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) { act.runOnUiThread { if (playing && id == "v$gen") { index++; speak() } } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) { act.runOnUiThread { if (id == "v$gen") pause() } }
                    })
                    begin()
                }
            }
        } else if (ready) begin()
    }

    private fun load() {
        source = editor.text.toString()
        parts = (core.sentences(source) ?: "").split(';').mapNotNull {
            val p = it.split(','); if (p.size == 2) p[0].toInt() to p[1].toInt() else null
        }
        val lang = core.guessLang(source) ?: "id"
        val res = tts?.setLanguage(Locale.forLanguageTag(lang))
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED)
            say(Lang.t("Suara untuk bahasa \"$lang\" belum terpasang (Pengaturan HP > Text-to-speech)", "No voice for language \"$lang\" installed (Phone settings > Text-to-speech)"))
        tts?.setSpeechRate(rate)
    }

    /** Mulai dari kalimat pertama yang tampak di layar. */
    private fun begin() {
        load()
        val layout = editor.layout
        var from = 0
        val pg = pages()
        if (pg != null) from = pg.offsetOfPage(pg.page)
        else if (layout != null) {
            val r = Rect(); editor.getDrawingRect(r); scroll.offsetDescendantRectToMyCoords(editor, r)
            val y = (scroll.scrollY - r.top - editor.paddingTop).coerceAtLeast(0)
            from = layout.getLineStart(layout.getLineForVertical(y))
        }
        index = parts.indexOfFirst { it.second > from }.coerceAtLeast(0)
        playing = true
        speak()
    }

    private fun speak() {
        if (!playing) return
        if (!canRead()) { stop(); return }
        val now = editor.text.toString()
        if (now != source) {
            // bab panjang dilengkapi bertahap: teks lama masih jadi awalannya, cukup dipecah ulang; selain itu bab sudah berganti
            if (now.startsWith(source)) load() else { load(); index = 0 }
        }
        if (index >= parts.size) { advance(); return }
        val (a, b) = parts[index]
        if (b > editor.text.length) { pause(); return }
        editor.text.setSpan(mark, a, b, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        val pv = pages()
        if (pv != null) pv.showSpoken(a, b) else follow(a)
        gen++
        tts?.speak(source.substring(a, b), TextToSpeech.QUEUE_FLUSH, null, "v$gen")
        showState()
        act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun advance() {
        val old = source
        if (!nextChapter()) { say("Selesai dibacakan"); stop(); return }
        val mine = ++gen
        var tries = 0
        fun waitText() {
            if (mine != gen || !playing) return
            if (editor.text.toString() != old && editor.text.isNotEmpty()) { load(); index = 0; speak() }
            else if (++tries < 20) host.postDelayed({ waitText() }, 500) else stop()
        }
        host.postDelayed({ waitText() }, 500)
    }

    private fun follow(offset: Int) {
        val layout = editor.layout ?: return
        val r = Rect(); editor.getDrawingRect(r); scroll.offsetDescendantRectToMyCoords(editor, r)
        val y = r.top + editor.paddingTop + layout.getLineTop(layout.getLineForOffset(offset))
        if (y < scroll.scrollY || y > scroll.scrollY + scroll.height * 2 / 3) scroll.smoothScrollTo(0, (y - scroll.height / 4).coerceAtLeast(0))
    }

    private fun pause() {
        playing = false; gen++
        tts?.stop()
        showState()
        act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun jump(by: Int) {
        if (parts.isEmpty()) return
        index = (index + by).coerceIn(0, parts.size - 1)
        playing = true; speak()
    }

    fun stop() {
        pause()
        editor.text.removeSpan(mark)
        pages()?.clearSpoken()
        val had = bar != null
        bar?.let { host.viewTreeObserver.removeOnPreDrawListener(place); host.removeView(it) }
        bar = null; toggle = null; progress = null
        if (had) relayout()
    }

    fun shutdown() { stop(); tts?.shutdown(); tts = null; ready = false }

    /** Pemutar berupa kartu membulat dengan warna tema, ikon, dan tombol putar utama di tengah. */
    private fun showBar() {
        if (bar != null) return
        val s = scheme()
        val d = act.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        fun iconButton(name: String, label: String, color: Int, action: () -> Unit) = ImageView(act).apply {
            AppIcons.set(act, this, name, color)
            setPadding(px(12), px(12), px(12), px(12))
            contentDescription = label
            background = M3.Shape(s, d, { it.surfaceContainerHigh }, null, 0f, -1f, { it.onSurface })
            setOnClickListener { action() }
        }
        val speed = TextView(act).apply {
            text = "${rate}×"; gravity = Gravity.CENTER; contentDescription = "Kecepatan baca"
            M3.Type.apply(this, M3.Type.R.LabelLarge, s.onSecondaryContainer)
            background = M3.Shape(s, d, { it.secondaryContainer }, null, 0f, -1f, { it.onSecondaryContainer })
        }
        speed.setOnClickListener {
            rate = if (rate >= 2f) 0.75f else rate + 0.25f
            speed.text = "${rate}×"
            act.getSharedPreferences("s", 0).edit().putFloat("ttsRate", rate).apply()
            tts?.setSpeechRate(rate)
            if (playing) speak()
        }
        val play = iconButton("pause", "Jeda", s.onPrimary) { if (playing) pause() else if (ready) { playing = true; speak() } }.apply {
            setPadding(px(16), px(16), px(16), px(16))
            background = M3.Shape(s, d, { it.primary }, null, 0f, -1f, { it.onPrimary })
        }
        toggle = play
        val label = TextView(act).apply { gravity = Gravity.CENTER; M3.Type.apply(this, M3.Type.R.LabelMedium, s.onSurfaceVariant) }
        progress = label
        val row = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            fun cell(v: View, w: Int, h: Int) = addView(FrameLayout(act).apply { addView(v, FrameLayout.LayoutParams(w, h, Gravity.CENTER)) },
                LinearLayout.LayoutParams(0, px(64), 1f))
            cell(speed, px(56), px(36))
            cell(iconButton("skip_prev", "Kalimat sebelumnya", s.onSurface) { jump(-1) }, px(48), px(48))
            cell(play, px(56), px(56))
            cell(iconButton("skip_next", "Kalimat berikutnya", s.onSurface) { jump(1) }, px(48), px(48))
            cell(iconButton("close", "Tutup pembacaan", s.onSurfaceVariant) { stop() }, px(48), px(48))
        }
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(8), px(10), px(8), px(6))
            background = M3.Shape(s, d, { it.surfaceContainerHigh }, null, 0f, px(28) / d, { it.onSurface })
            elevation = 6 * d
            isClickable = true   // ketukan di kartu tidak tembus ke teks di belakangnya
            addView(label)
            addView(row)
        }
        bar = card
        host.post { relayout() }
        host.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(px(12), 0, px(12), px(12)) })
        host.viewTreeObserver.addOnPreDrawListener(place)
        showState()
    }
}
