package com.idm.mobile

import android.app.Application
import com.idm.mobile.media.MediaSnifferBridge
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

class IdmApplication : Application() {

    /**
     * Lazy initialization is critical for GeckoView: GeckoView spawns child processes
     * (content, gpu, crashhelper, etc.) which also instantiate Application.
     * Initializing GeckoRuntime eagerly in onCreate() would recursively start
     * GeckoRuntime inside every child process.
     */
    val geckoRuntime: GeckoRuntime by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val settings = GeckoRuntimeSettings.Builder()
            .javaScriptEnabled(true)
            .consoleOutput(false)
            .build()
        GeckoRuntime.create(this, settings).also { runtime ->
            MediaSnifferBridge.install(runtime)
        }
    }
}
