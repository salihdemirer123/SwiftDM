package com.idm.mobile.media

import android.util.Log
import com.idm.mobile.cookies.CookieBridgeManager
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

object MediaSnifferBridge {

    private const val TAG = "MediaSnifferBridge"
    private const val EXTENSION_URI = "resource://android/assets/extension/"
    private const val EXTENSION_ID = "idm-media-sniffer@idm.mobile"
    private const val NATIVE_APP_NAME = "idm_media_sniffer"

    private val _detectedMedia = MutableSharedFlow<CapturedMedia>(extraBufferCapacity = 64)
    val detectedMedia: SharedFlow<CapturedMedia> = _detectedMedia.asSharedFlow()

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            val json = message as? JSONObject ?: return
            CookieBridgeManager.handlePortResponse(json)
        }

        override fun onDisconnect(port: WebExtension.Port) {
            CookieBridgeManager.onPortDisconnected(port)
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onMessage(
            nativeApp: String,
            message: Any,
            sender: WebExtension.MessageSender
        ): GeckoResult<Any>? {
            val json = message as? JSONObject ?: return null
            if (json.optString("type") != "media_detected") return null

            val url = json.optString("url", "").trim()
            if (url.isEmpty()) return null

            val media = CapturedMedia(
                url = url,
                contentType = json.optString("contentType", ""),
                contentLength = json.optLong("contentLength", -1L),
                cookie = json.optString("cookie", ""),
                userAgent = json.optString("userAgent", ""),
                referer = json.optString("referer", ""),
                pageUrl = json.optString("pageUrl", ""),
                detectedAt = json.optLong("timestamp", System.currentTimeMillis())
            )
            Log.d(TAG, "Captured media: [${media.formatLabel}] ${media.url}")
            _detectedMedia.tryEmit(media)
            return null
        }

        override fun onConnect(port: WebExtension.Port) {
            port.setDelegate(portDelegate)
            CookieBridgeManager.onPortConnected(port)
        }
    }

    fun install(runtime: GeckoRuntime) {
        runtime.webExtensionController
            .ensureBuiltIn(EXTENSION_URI, EXTENSION_ID)
            .accept(
                { extension ->
                    if (extension != null) {
                        extension.setMessageDelegate(messageDelegate, NATIVE_APP_NAME)
                        Log.i(TAG, "Built-in WebExtension installed & message/port delegate attached: ${extension.id}")
                    } else {
                        Log.e(TAG, "Built-in WebExtension returned null")
                    }
                },
                { throwable ->
                    Log.e(TAG, "Failed to install built-in WebExtension", throwable)
                }
            )
    }
}
