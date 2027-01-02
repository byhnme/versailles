package com.example.fileviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.widget.ImageView

/** ImageView bersudut membulat yang dipotong lewat clipPath, jadi sudutnya tetap bulat juga saat dipotret untuk animasi fading
 *  (clipToOutline diabaikan saat view digambar ke bitmap). */
class RoundImageView(ctx: Context) : ImageView(ctx) {
    var radiusPx = 0f
    private val path = Path()
    private val rf = RectF()

    override fun draw(c: Canvas) {
        if (radiusPx <= 0f) { super.draw(c); return }
        rf.set(0f, 0f, width.toFloat(), height.toFloat())
        path.reset(); path.addRoundRect(rf, radiusPx, radiusPx, Path.Direction.CW)
        c.save(); c.clipPath(path)
        super.draw(c)
        c.restore()
    }
}
