package com.example.fileviewer

import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.Window

/** Navigasi HP transparan: layar digambar sampai tepi bawah. Root dengan fitsSystemWindows menjaga isi tetap di atas tombol,
 *  sehingga di belakang tombol terlihat latar layar itu sendiri. */
object SystemNav {
    @Suppress("DEPRECATION")
    fun transparent(w: Window, dark: Boolean) {
        w.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
        var flags = w.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        if (Build.VERSION.SDK_INT >= 26) flags =
            if (dark) flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv() else flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        w.decorView.systemUiVisibility = flags
    }
}
