package com.example.fileviewer

import android.app.Activity
import android.app.Application
import android.os.Bundle

/** Memasang penerjemah di setiap layar. */
class VersaillesApp : Application() {
    companion object {
        @Volatile var visible = false   // ada layar aplikasi yang sedang tampil
            private set
    }

    override fun onCreate() {
        super.onCreate()
        Lang.load(this)
        var started = 0
        var leftAt = 0L
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { visible = true; if (started++ == 0 && leftAt > 0 && android.os.SystemClock.elapsedRealtime() - leftAt > 30_000) Lock.locked = true; Lang.watch(a.window.decorView) }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {
                if (a !is LockActivity && Lock.locked && Lock.enabled(a)) a.startActivity(android.content.Intent(a, LockActivity::class.java))
            }
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) { if (--started == 0) { visible = false; leftAt = android.os.SystemClock.elapsedRealtime() } }
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
}
