package com.idm.mobile.cookies

import android.content.Context
import android.util.Log
import com.idm.mobile.IdmApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class BrowserCookie(
    val domain: String,
    val hostOnly: Boolean,
    val path: String,
    val secure: Boolean,
    val httpOnly: Boolean,
    val session: Boolean,
    val expirationDate: Long,
    val name: String,
    val value: String
)

data class ExportedCookieSnapshot(
    val cookieFile: File,
    val userAgent: String,
    val cookieCount: Int
)

object CookieBridgeManager {

    private const val TAG = "CookieBridgeManager"
    private const val PORT_READY_TIMEOUT_MS = 8_000L
    private const val REQUEST_TIMEOUT_MS = 6_000L

    @Volatile
    private var activePort: WebExtension.Port? = null

    @Volatile
    private var portReadySignal = CompletableDeferred<WebExtension.Port>()

    private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()

    private val _sessionStatuses = MutableStateFlow(
        SocialPlatform.entries.associateWith { false }
    )
    val sessionStatuses: StateFlow<Map<SocialPlatform, Boolean>> = _sessionStatuses.asStateFlow()

    fun onPortConnected(port: WebExtension.Port) {
        activePort = port
        if (!portReadySignal.isCompleted) {
            portReadySignal.complete(port)
        }
        Log.i(TAG, "Native cookie bridge port connected")
    }

    fun onPortDisconnected(port: WebExtension.Port) {
        if (activePort === port) {
            activePort = null
            portReadySignal = CompletableDeferred()
            pendingRequests.entries.forEach { (id, deferred) ->
                if (!deferred.isCompleted) {
                    deferred.completeExceptionally(IllegalStateException("Cookie bridge disconnected"))
                }
                pendingRequests.remove(id)
            }
            Log.w(TAG, "Native cookie bridge port disconnected")
        }
    }

    fun handlePortResponse(json: JSONObject) {
        val requestId = json.optString("requestId", "")
        if (requestId.isBlank()) return
        val deferred = pendingRequests.remove(requestId) ?: return
        if (!deferred.isCompleted) {
            deferred.complete(json)
        }
    }

    /**
     * Ensures GeckoRuntime & built-in WebExtension are alive (important when triggered from
     * ShareDownloadActivity / DownloadForegroundService before MainActivity was opened)
     * and waits until the WebExtension cookie port connects.
     */
    private suspend fun awaitPort(context: Context): WebExtension.Port? {
        activePort?.let { return it }

        // Lazily spin up GeckoRuntime on main thread inside the main app process so the built-in
        // WebExtension starts and opens the native port to Gecko's persistent cookie store.
        withContext(Dispatchers.Main.immediate) {
            runCatching {
                (context.applicationContext as? IdmApplication)?.geckoRuntime
            }.onFailure {
                Log.e(TAG, "Failed to initialize GeckoRuntime for cookie bridge", it)
            }
        }

        activePort?.let { return it }
        return withTimeoutOrNull(PORT_READY_TIMEOUT_MS) {
            portReadySignal.await()
        }
    }

    private suspend fun sendPortRequest(context: Context, payload: JSONObject): JSONObject? {
        val port = awaitPort(context) ?: run {
            Log.w(TAG, "Cookie bridge port unavailable (timed out)")
            return null
        }

        val requestId = UUID.randomUUID().toString()
        payload.put("requestId", requestId)

        val responseDeferred = CompletableDeferred<JSONObject>()
        pendingRequests[requestId] = responseDeferred

        try {
            withContext(Dispatchers.Main.immediate) {
                port.postMessage(payload)
            }
            return withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                responseDeferred.await()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cookie bridge request failed: ${e.message}")
            return null
        } finally {
            pendingRequests.remove(requestId)
        }
    }

    suspend fun fetchPlatformCookies(
        context: Context,
        platform: SocialPlatform
    ): Pair<List<BrowserCookie>, String> = withContext(Dispatchers.IO) {
        val req = JSONObject().apply {
            put("action", "get_cookies")
            put("domains", JSONArray(platform.cookieDomains))
        }
        val resp = sendPortRequest(context, req) ?: return@withContext emptyList<BrowserCookie>() to ""
        if (!resp.optBoolean("ok", false)) {
            Log.w(TAG, "get_cookies error for ${platform.id}: ${resp.optString("error")}")
            return@withContext emptyList<BrowserCookie>() to ""
        }

        val userAgent = resp.optString("userAgent", "").trim()
        val arr = resp.optJSONArray("cookies") ?: return@withContext emptyList<BrowserCookie>() to userAgent
        val result = ArrayList<BrowserCookie>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name", "")
            if (name.isBlank()) continue
            result.add(
                BrowserCookie(
                    domain = obj.optString("domain", ""),
                    hostOnly = obj.optBoolean("hostOnly", false),
                    path = obj.optString("path", "/").ifBlank { "/" },
                    secure = obj.optBoolean("secure", false),
                    httpOnly = obj.optBoolean("httpOnly", false),
                    session = obj.optBoolean("session", false),
                    expirationDate = obj.optLong("expirationDate", 0L),
                    name = name,
                    value = obj.optString("value", "")
                )
            )
        }
        result to userAgent
    }

    /**
     * Checks real auth session cookies (never random tracking cookies!) to avoid false green lights:
     * - TikTok: sessionid or sid_tt
     * - Instagram: sessionid or ds_user_id
     * - X (Twitter): auth_token
     * - YouTube: SAPISID or __Secure-3PAPISID
     */
    fun hasRealAuthSession(platform: SocialPlatform, cookies: List<BrowserCookie>): Boolean {
        val nowSec = System.currentTimeMillis() / 1000L
        return cookies.any { c ->
            c.name in platform.authCookieNames &&
                c.value.isNotBlank() &&
                (c.session || c.expirationDate == 0L || c.expirationDate > nowSec)
        }
    }

    suspend fun isLoggedIn(context: Context, platform: SocialPlatform): Boolean {
        val (cookies, _) = fetchPlatformCookies(context, platform)
        val loggedIn = hasRealAuthSession(platform, cookies)
        _sessionStatuses.update { it + (platform to loggedIn) }
        return loggedIn
    }

    suspend fun refreshAllSessionStatuses(context: Context): Map<SocialPlatform, Boolean> =
        withContext(Dispatchers.IO) {
            val updated = LinkedHashMap<SocialPlatform, Boolean>()
            for (platform in SocialPlatform.entries) {
                val (cookies, _) = fetchPlatformCookies(context, platform)
                updated[platform] = hasRealAuthSession(platform, cookies)
            }
            _sessionStatuses.value = updated
            updated
        }

    suspend fun clearPlatformCookies(context: Context, platform: SocialPlatform): Int =
        withContext(Dispatchers.IO) {
            val req = JSONObject().apply {
                put("action", "clear_cookies")
                put("domains", JSONArray(platform.cookieDomains))
            }
            val resp = sendPortRequest(context, req)
            val removed = resp?.optInt("removedCount", 0) ?: 0
            Log.i(TAG, "Cleared $removed cookies for ${platform.displayName}")
            // Re-verify live status right after clearing
            val (remaining, _) = fetchPlatformCookies(context, platform)
            val stillLoggedIn = hasRealAuthSession(platform, remaining)
            _sessionStatuses.update { it + (platform to stillLoggedIn) }
            removed
        }

    /**
     * If the user has a valid live session for [platform] in GeckoView, exports a temporary
     * Netscape-format cookies.txt photocopy into cacheDir alongside GeckoView's exact User-Agent.
     * Caller MUST delete [ExportedCookieSnapshot.cookieFile] inside a finally block!
     */
    suspend fun exportTempCookiesIfLoggedIn(
        context: Context,
        platform: SocialPlatform
    ): ExportedCookieSnapshot? = withContext(Dispatchers.IO) {
        val (cookies, userAgent) = fetchPlatformCookies(context, platform)
        val loggedIn = hasRealAuthSession(platform, cookies)
        _sessionStatuses.update { it + (platform to loggedIn) }
        if (!loggedIn) {
            return@withContext null
        }

        val tempDir = File(context.cacheDir, "temp_cookies").apply { mkdirs() }
        val tempFile = File(tempDir, "temp_cookies_${platform.id}_${UUID.randomUUID()}.txt")
        writeNetscapeCookiesFile(tempFile, cookies)
        Log.i(TAG, "Exported ${cookies.size} live cookies for ${platform.displayName} to ${tempFile.name}")
        ExportedCookieSnapshot(
            cookieFile = tempFile,
            userAgent = userAgent,
            cookieCount = cookies.size
        )
    }

    private fun writeNetscapeCookiesFile(file: File, cookies: List<BrowserCookie>) {
        val sb = StringBuilder(cookies.size * 96)
        sb.append("# Netscape HTTP Cookie File\n")
        sb.append("# Generated by SwiftDM for a single yt-dlp request.\n\n")
        for (c in cookies) {
            val rawDomain = c.domain.trim()
            if (rawDomain.isBlank()) continue
            // Netscape rule: includeSubdomains == TRUE iff domain starts with '.'
            val includeSubdomains = !c.hostOnly || rawDomain.startsWith(".")
            val formattedDomain = if (includeSubdomains) {
                if (rawDomain.startsWith(".")) rawDomain else ".$rawDomain"
            } else {
                rawDomain.removePrefix(".")
            }
            val subFlag = if (includeSubdomains) "TRUE" else "FALSE"
            val path = c.path.ifBlank { "/" }
            val secureFlag = if (c.secure) "TRUE" else "FALSE"
            val expiry = if (c.session || c.expirationDate <= 0L) 0L else c.expirationDate
            // Sanitize tabs/newlines in name/value
            val cleanName = c.name.replace("\t", "").replace("\r", "").replace("\n", "")
            val cleanValue = c.value.replace("\t", "").replace("\r", "").replace("\n", "")
            sb.append(formattedDomain).append('\t')
                .append(subFlag).append('\t')
                .append(path).append('\t')
                .append(secureFlag).append('\t')
                .append(expiry).append('\t')
                .append(cleanName).append('\t')
                .append(cleanValue).append('\n')
        }
        file.writeText(sb.toString(), Charsets.UTF_8)
    }
}
