package com.example.fileviewer

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray

/** Lihat sumber dalam dialog: berwarna, tautan bisa diketuk (CSS/JS dibuka di sini juga), Kembali ke berkas sebelumnya. */
class SourceViewer(
    private val a: Activity, private val bg: Int, private val fg: Int, private val accent: Int, private val dark: Boolean,
    private val load: (String) -> String,            // dipanggil di thread latar
    private val openPage: (String) -> Unit,          // gambar/halaman lain dibuka di tab baru
    private val save: (String, String) -> Unit,      // (alamat, isi)
) {
    private val core = EpubCore()
    private val back = ArrayList<String>()
    private var url = ""
    private var source = ""
    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var scroll: ScrollView
    private lateinit var dialog: Dialog
    private lateinit var spinner: ImageView

    private fun dp(n: Int) = (n * a.resources.displayMetrics.density).toInt()

    fun show(start: String, fallback: String) {
        dialog = object : Dialog(a) {
            @Deprecated("Deprecated in Java")
            override fun onBackPressed() { if (back.isEmpty()) dismiss() else open(back.removeAt(back.lastIndex), "", false) }
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        fun button(icon: String, run: () -> Unit) = ImageView(a).apply {
            AppIcons.set(a, this, icon, fg); setPadding(dp(7), dp(7), dp(7), dp(7)); setOnClickListener { run() }
        }
        title = TextView(a).apply { setTextColor(fg); setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        body = TextView(a).apply {
            typeface = Typeface.MONOSPACE; textSize = 11f; setTextColor(fg); setLinkTextColor(accent); tag = "keepFont"
            setPadding(dp(14), dp(8), dp(14), dp(14)); movementMethod = LinkMovementMethod.getInstance()
        }
        scroll = FastScrollTextScroll(a).apply { addView(body) }
        val head = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(6), dp(6), dp(2))
            addView(button("chev_l") { @Suppress("DEPRECATION") dialog.onBackPressed() }, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("file") {
                (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("sumber", source))
                android.widget.Toast.makeText(a, Lang.t("Disalin", "Copied"), android.widget.Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(button("save") { save(url, source) }, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(button("close") { dialog.dismiss() }, LinearLayout.LayoutParams(dp(40), dp(40)))
        }
        dialog.setContentView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(20).toFloat() }
            addView(head)
            spinner = spinnerImage(a, accent, dp(36))
            addView(android.widget.FrameLayout(a).apply {
                addView(scroll, android.widget.FrameLayout.LayoutParams(-1, -1))
                addView(spinner, android.widget.FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        dialog.window?.setBackgroundDrawable(ColorDrawable(0))
        val m = a.resources.displayMetrics
        dialog.window?.setLayout((m.widthPixels * 0.95f).toInt(), (m.heightPixels * 0.85f).toInt())
        dialog.show()
        open(start, fallback, false)
    }

    private fun open(next: String, fallback: String, remember: Boolean) {
        if (remember) back.add(url)
        url = next; title.text = next; body.text = ""; spinner.visibility = View.VISIBLE
        Thread {
            val text = load(next).ifEmpty { fallback }
            val shown = text.take(150_000)   // dibatasi supaya tidak macet; Simpan menulis seluruhnya
            val spans = if (EpubCore.available) core.sourceSpans(shown) ?: "[]" else "[]"
            a.runOnUiThread {
                if (url != next || !dialog.isShowing) return@runOnUiThread
                source = text
                spinner.visibility = View.GONE
                body.text = if (text.isEmpty()) SpannableString(Lang.t("Tidak bisa dibaca", "Couldn't read it")) else color(shown, JSONArray(spans))
                scroll.scrollTo(0, 0)
                scroll.post { scroll.scrollBy(0, 1); scroll.scrollBy(0, -1) }   // pegangan langsung terlihat
            }
        }.start()
    }

    private fun color(text: String, spans: JSONArray): SpannableString {
        val s = SpannableString(text)
        val colors = if (dark) intArrayOf(0xFFE57BD0.toInt(), 0xFF9CDC8C.toInt(), 0xFF8A8A8A.toInt()) else intArrayOf(0xFF881280.toInt(), 0xFF1A1AA6.toInt(), 0xFF5F7F5F.toInt())
        for (i in 0 until spans.length()) {
            val x = spans.getJSONArray(i)
            val from = x.getInt(0); val to = x.getInt(1); val kind = x.getInt(2)
            if (from >= to || to > text.length) continue
            val span: Any = if (kind < 3) ForegroundColorSpan(colors[kind]) else {
                val link = text.substring(from, to)
                object : ClickableSpan() { override fun onClick(widget: View) = follow(link) }
            }
            s.setSpan(span, from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return s
    }

    private fun follow(link: String) {
        val full = try { java.net.URL(java.net.URL(url), link.replace("&amp;", "&")).toString() } catch (e: Throwable) { return }
        if (!full.startsWith("http")) return
        val ext = full.substringBefore('?').substringBefore('#').substringAfterLast('.').lowercase()
        if (ext in setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "mp4", "webm", "woff", "woff2", "ttf")) { dialog.dismiss(); openPage(full) }
        else open(full, "", true)
    }
}
