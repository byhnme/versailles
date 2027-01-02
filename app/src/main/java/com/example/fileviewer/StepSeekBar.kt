package com.example.fileviewer

import android.content.Context
import android.widget.SeekBar

/** SeekBar yang bisa digeser per langkah lewat kode (tombol − dan +): pendengar perubahannya dipanggil seperti saat disentuh jari. */
class StepSeekBar(ctx: Context) : SeekBar(ctx) {
    private var l: OnSeekBarChangeListener? = null

    override fun setOnSeekBarChangeListener(listener: OnSeekBarChangeListener?) {
        l = listener
        super.setOnSeekBarChangeListener(listener)
    }

    fun step(d: Int) {
        val np = (progress + d).coerceIn(0, max)
        if (np == progress) return
        l?.onStartTrackingTouch(this)
        progress = np
        l?.onProgressChanged(this, np, true)
        l?.onStopTrackingTouch(this)
    }
}
