# Modul Rust lewat JNI: nama kelas dan semua metode native harus tetap
-keep class com.example.fileviewer.EpubCore** { *; }
-keepclasseswithmembers class * { native <methods>; }

# jsoup: anotasi opsional
-dontwarn org.jspecify.annotations.**
-dontwarn com.google.re2j.**

# Browser multi-tab: halaman memanggil FVTabs.open(url) lewat JavaScript; metode berlabel ini tidak boleh dihapus/diganti nama oleh R8
-keepattributes JavascriptInterface
-keepclassmembers class com.example.fileviewer.BrowserActivity$TabBridge {
    @android.webkit.JavascriptInterface <methods>;
}
