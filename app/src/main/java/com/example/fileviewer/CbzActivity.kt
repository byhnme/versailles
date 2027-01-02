package com.example.fileviewer

import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.zip.ZipFile
import kotlin.concurrent.thread

/** Pembaca komik CBZ: halaman digulir ke bawah, gambar dibuka satu per satu sesuai kebutuhan. */
class CbzActivity : AppCompatActivity() {
    private var zip: ZipFile? = null
    private var copy: File? = null
    private lateinit var list: RecyclerView
    private var key = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = Uri.parse(intent.getStringExtra("uri") ?: run { finish(); return })
        key = "cbz_$uri"
        val info = TextView(this).apply { setTextColor(Color.WHITE); gravity = Gravity.CENTER; text = "Membuka…" }
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); fitsSystemWindows = true; addView(info, FrameLayout.LayoutParams(-1, -1)) }
        setContentView(frame)
        SystemNav.transparent(window, true)
        thread {
            try {
                val file = File.createTempFile("komik", ".cbz", cacheDir)
                copy = file
                contentResolver.openInputStream(uri)!!.use { i -> file.outputStream().use { i.copyTo(it) } }
                val z = ZipFile(file)
                zip = z
                val names = z.entries().asSequence().map { it.name }.joinToString("\n")
                val pages = (if (EpubCore.available) EpubCore().comicPages(names) ?: "" else "").split('\n').filter { it.isNotEmpty() }
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    if (pages.isEmpty()) info.text = "Tidak ada gambar di arsip ini" else show(frame, info, z, pages)
                }
            } catch (e: Exception) { runOnUiThread { info.text = Lang.t("Gagal membuka komik: ${e.message}", "Couldn't open comic: ${e.message}") } }
        }
    }

    private fun show(frame: FrameLayout, info: TextView, z: ZipFile, pages: List<String>) {
        val width = resources.displayMetrics.widthPixels
        fun decode(name: String) = try {
            val entry = z.getEntry(name)
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            z.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, o) }
            var sample = 1
            while (o.outWidth / (sample * 2) >= width) sample *= 2
            z.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        } catch (e: Throwable) { null }
        class Holder(val image: ImageView) : RecyclerView.ViewHolder(image)
        list = FastScrollRecycler(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = object : RecyclerView.Adapter<Holder>() {
                override fun getItemCount() = pages.size
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(ImageView(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(-1, -2); adjustViewBounds = true
                })
                override fun onBindViewHolder(holder: Holder, position: Int) {
                    val view = holder.image
                    view.tag = position
                    view.setImageDrawable(null)
                    view.minimumHeight = width
                    thread {
                        val bitmap = decode(pages[position])
                        view.post { if (view.tag == position) { view.minimumHeight = 0; view.setImageBitmap(bitmap) } }
                    }
                }
            }
        }
        frame.removeView(info)
        frame.addView(list, FrameLayout.LayoutParams(-1, -1))
        list.scrollToPosition(getSharedPreferences("s", 0).getInt(key, 0).coerceIn(0, pages.size - 1))
    }

    override fun onPause() {
        if (::list.isInitialized) (list.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition()
            ?.let { if (it >= 0) getSharedPreferences("s", 0).edit().putInt(key, it).apply() }
        super.onPause()
    }

    override fun onDestroy() {
        try { zip?.close() } catch (e: Exception) { }
        copy?.delete()
        super.onDestroy()
    }
}
