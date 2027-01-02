package com.example.fileviewer

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Satu baris daftar yang bisa digeser: geser ke kiri = aksi hapus, geser ke kanan = ganti nama.
 * Aksi baru dijalankan bila baris digeser melewati ambang lalu dilepas; baris kembali ke tempatnya dulu
 * dan dialog konfirmasi (dari pemanggil) muncul sesudahnya, jadi tidak ada yang terhapus tanpa konfirmasi.
 * Gesekan vertikal tetap menggulir daftar seperti biasa; ketuk dan tahan di baris tidak berubah.
 *
 * [delUnder] / [renUnder]: tampilan di balik baris (ikon + label) yang dibuat pemanggil supaya memakai ikon dan font aplikasi.
 */
class SwipeRow(
    ctx: Context,
    private val content: View,
    surface: Int,
    private val delUnder: View?, delBg: Int,
    private val renUnder: View?, renBg: Int,
    private val onDelete: (() -> Unit)?,
    private val onRename: (() -> Unit)?
) : FrameLayout(ctx) {

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var armed = false

    private val delLayer = FrameLayout(ctx)
    private val renLayer = FrameLayout(ctx)
    private val holder = FrameLayout(ctx)

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    init {
        if (delUnder != null) {
            delLayer.setBackgroundColor(delBg); delLayer.visibility = View.GONE
            delLayer.addView(delUnder, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(24) })
            addView(delLayer, FrameLayout.LayoutParams(-1, -1))
        }
        if (renUnder != null) {
            renLayer.setBackgroundColor(renBg); renLayer.visibility = View.GONE
            renLayer.addView(renUnder, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(24) })
            addView(renLayer, FrameLayout.LayoutParams(-1, -1))
        }
        // baris sendiri tembus pandang; latar polos supaya warna di baliknya tidak tembus saat digeser
        holder.background = ColorDrawable(surface)
        holder.addView(content, FrameLayout.LayoutParams(-1, -2))
        addView(holder, FrameLayout.LayoutParams(-1, -2))
    }

    private fun allowed(dx: Float) = if (dx < 0) onDelete != null else onRename != null

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; dragging = false }
            MotionEvent.ACTION_MOVE -> if (!dragging) {
                val dx = e.x - downX; val dy = e.y - downY
                if (abs(dx) > slop && abs(dx) > abs(dy) * 1.5f && allowed(dx)) {
                    dragging = true; armed = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                    downX = e.x   // mulai dari titik ini supaya baris tidak melompat
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return dragging
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> follow(e.x - downX)
            MotionEvent.ACTION_UP -> release()
            MotionEvent.ACTION_CANCEL -> { dragging = false; settle(null) }
        }
        return true
    }

    private fun threshold() = width * 0.32f

    private fun follow(raw: Float) {
        var off = raw * 0.85f
        if (off < 0 && onDelete == null) off = 0f
        if (off > 0 && onRename == null) off = 0f
        val cap = width * 0.6f
        off = off.coerceIn(-cap, cap)
        holder.translationX = off
        delLayer.visibility = if (off < 0) View.VISIBLE else View.GONE
        renLayer.visibility = if (off > 0) View.VISIBLE else View.GONE
        val prog = (abs(off) / threshold()).coerceIn(0f, 1f)
        val under = if (off < 0) delUnder else renUnder
        under?.alpha = 0.45f + 0.55f * prog
        under?.scaleX = 0.9f + 0.1f * prog; under?.scaleY = 0.9f + 0.1f * prog
        val now = abs(off) >= threshold()
        if (now != armed) { armed = now; try { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) } catch (ex: Throwable) { } }
    }

    private fun release() {
        dragging = false
        val off = holder.translationX
        val act = if (armed && off < 0) onDelete else if (armed && off > 0) onRename else null
        settle(act)
    }

    /** Baris meluncur kembali ke tempatnya; [act] (bila ada) dijalankan setelah animasi selesai. */
    private fun settle(act: (() -> Unit)?) {
        armed = false
        holder.animate().translationX(0f).setDuration(220).setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction {
                delLayer.visibility = View.GONE; renLayer.visibility = View.GONE
                act?.invoke()
            }.start()
    }
}
