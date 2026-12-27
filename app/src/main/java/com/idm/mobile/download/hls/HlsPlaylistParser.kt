package com.idm.mobile.download.hls

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.util.Locale

class HlsPlaylistParser(
    private val client: OkHttpClient
) {

    suspend fun fetchAndParse(
        url: String,
        cookie: String,
        userAgent: String,
        referer: String
    ): HlsPlaylist = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .apply {
                if (userAgent.isNotBlank()) header("User-Agent", userAgent)
                if (referer.isNotBlank()) header("Referer", referer)
                if (cookie.isNotBlank()) header("Cookie", cookie)
            }
            .build()

        val call = client.newCall(request)
        val completionHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            call.cancel()
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("M3U8 alınamadı: HTTP ${response.code}")
                }
                val finalUrl = response.request.url.toString()
                val body = response.body?.string()
                    ?: throw IOException("M3U8 içeriği boş")
                parse(body, finalUrl)
            }
        } finally {
            completionHandle?.dispose()
        }
    }

    fun parse(content: String, baseUrl: String): HlsPlaylist {
        val lines = content
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        if (lines.none { it.startsWith("#EXTM3U") }) {
            throw IOException("Geçerli bir HLS (#EXTM3U) çalma listesi değil")
        }

        val isMaster = lines.any { it.startsWith("#EXT-X-STREAM-INF:") }
        return if (isMaster) {
            parseMasterPlaylist(lines, baseUrl)
        } else {
            parseMediaPlaylist(lines, baseUrl)
        }
    }

    private fun parseMasterPlaylist(lines: List<String>, baseUrl: String): HlsPlaylist.MasterPlaylist {
        // Map AUDIO group-id -> resolved audio playlist URI (prefer DEFAULT=YES)
        val audioGroups = mutableMapOf<String, String>()
        val audioDefaultGroups = mutableSetOf<String>()

        for (line in lines) {
            if (line.startsWith("#EXT-X-MEDIA:")) {
                val attrs = parseAttributes(line.substringAfter("#EXT-X-MEDIA:"))
                val type = attrs["TYPE"]?.uppercase(Locale.ROOT)
                val groupId = attrs["GROUP-ID"]
                val uri = attrs["URI"]
                val isDefault = attrs["DEFAULT"]?.equals("YES", ignoreCase = true) == true
                if (type == "AUDIO" && !groupId.isNullOrBlank() && !uri.isNullOrBlank()) {
                    val resolved = resolveUrl(baseUrl, uri)
                    if (isDefault || !audioGroups.containsKey(groupId)) {
                        audioGroups[groupId] = resolved
                        if (isDefault) audioDefaultGroups.add(groupId)
                    }
                }
            }
        }

        val variants = mutableListOf<HlsVariant>()
        val seenVariantUrls = mutableSetOf<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = parseAttributes(line.substringAfter("#EXT-X-STREAM-INF:"))
                // Find the next non-comment URI line
                var nextIdx = i + 1
                while (nextIdx < lines.size && lines[nextIdx].startsWith("#")) {
                    nextIdx++
                }
                if (nextIdx < lines.size) {
                    val variantUrl = resolveUrl(baseUrl, lines[nextIdx])
                    if (seenVariantUrls.add(variantUrl)) {
                        val bandwidth = attrs["BANDWIDTH"]?.toLongOrNull()
                            ?: attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                            ?: 0L
                        val resParts = attrs["RESOLUTION"]?.lowercase(Locale.ROOT)?.split("x")
                        val width = resParts?.getOrNull(0)?.toIntOrNull()
                        val height = resParts?.getOrNull(1)?.toIntOrNull()
                        val codecs = attrs["CODECS"].orEmpty()
                        val name = attrs["NAME"].orEmpty()
                        val audioGroupId = attrs["AUDIO"]
                        val audioUrl = if (!audioGroupId.isNullOrBlank()) audioGroups[audioGroupId] else null

                        variants.add(
                            HlsVariant(
                                url = variantUrl,
                                bandwidth = bandwidth,
                                width = width,
                                height = height,
                                codecs = codecs,
                                name = name,
                                audioUrl = audioUrl
                            )
                        )
                    }
                    i = nextIdx + 1
                    continue
                }
            }
            i++
        }

        if (variants.isEmpty()) {
            throw IOException("Master playlist içinde indirilebilir kalite akışı bulunamadı")
        }

        val sorted = variants.sortedWith(
            compareByDescending<HlsVariant> { it.height ?: 0 }
                .thenByDescending { it.bandwidth }
        )
        return HlsPlaylist.MasterPlaylist(baseUrl = baseUrl, variants = sorted)
    }

    private fun parseMediaPlaylist(lines: List<String>, baseUrl: String): HlsPlaylist.MediaPlaylist {
        var mediaSequence = 0L
        var currentKey: HlsKey? = null
        var currentMapUri: String? = null
        var firstMapUri: String? = null
        var pendingDuration = 0.0
        var totalDuration = 0.0
        var hasFmp4Segment = false
        val segments = mutableListOf<HlsSegment>()

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter("#EXT-X-MEDIA-SEQUENCE:").trim().toLongOrNull() ?: 0L
                }

                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.substringAfter("#EXT-X-KEY:"))
                    val method = attrs["METHOD"]?.uppercase(Locale.ROOT).orEmpty()
                    currentKey = when (method) {
                        "", "NONE" -> null
                        "AES-128" -> {
                            val rawKeyUri = attrs["URI"]
                                ?: throw IOException("AES-128 anahtar URI bilgisi eksik")
                            HlsKey(
                                method = "AES-128",
                                uri = resolveUrl(baseUrl, rawKeyUri),
                                ivHex = attrs["IV"]
                            )
                        }
                        else -> {
                            throw IOException("DRM / desteklenmeyen şifreleme tespit edildi ($method)")
                        }
                    }
                }

                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.substringAfter("#EXT-X-MAP:"))
                    val rawMapUri = attrs["URI"]
                    if (!rawMapUri.isNullOrBlank()) {
                        val resolved = resolveUrl(baseUrl, rawMapUri)
                        currentMapUri = resolved
                        if (firstMapUri == null) firstMapUri = resolved
                        hasFmp4Segment = true
                    }
                }

                line.startsWith("#EXTINF:") -> {
                    val durStr = line.substringAfter("#EXTINF:").substringBefore(',').trim()
                    pendingDuration = durStr.toDoubleOrNull() ?: 0.0
                }

                !line.startsWith("#") -> {
                    val segUrl = resolveUrl(baseUrl, line)
                    val path = segUrl.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
                    if (path.endsWith(".m4s") || path.endsWith(".mp4") || path.endsWith(".cmfv")) {
                        hasFmp4Segment = true
                    }
                    val index = segments.size
                    segments.add(
                        HlsSegment(
                            index = index,
                            sequenceNumber = mediaSequence + index,
                            url = segUrl,
                            durationSec = pendingDuration,
                            key = currentKey,
                            mapUri = currentMapUri
                        )
                    )
                    totalDuration += pendingDuration
                    pendingDuration = 0.0
                }
            }
        }

        if (segments.isEmpty()) {
            throw IOException("HLS çalma listesinde segment bulunamadı")
        }

        return HlsPlaylist.MediaPlaylist(
            baseUrl = baseUrl,
            mediaSequence = mediaSequence,
            mapUri = firstMapUri,
            segments = segments,
            totalDurationSec = totalDuration,
            isFmp4 = hasFmp4Segment || firstMapUri != null
        )
    }

    companion object {
        private val ATTR_REGEX = Regex("""([A-Z0-9\-]+)=("([^"]*)"|([^,]*))""")

        fun parseAttributes(raw: String): Map<String, String> {
            val map = mutableMapOf<String, String>()
            for (match in ATTR_REGEX.findAll(raw)) {
                val key = match.groupValues[1].uppercase(Locale.ROOT)
                val quoted = match.groupValues[3]
                val unquoted = match.groupValues[4]
                val value = if (match.groupValues[2].startsWith("\"")) quoted else unquoted
                map[key] = value.trim()
            }
            return map
        }

        fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String {
            val trimmed = relativeOrAbsolute.trim()
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return trimmed
            }
            return try {
                URI(baseUrl).resolve(trimmed).toString()
            } catch (_: Exception) {
                val baseNoQuery = baseUrl.substringBefore('?').substringBefore('#')
                val prefix = baseNoQuery.substringBeforeLast('/') + "/"
                if (trimmed.startsWith("/")) {
                    val uri = URI(baseUrl)
                    val portPart = if (uri.port > 0) ":${uri.port}" else ""
                    "${uri.scheme}://${uri.host}$portPart$trimmed"
                } else {
                    prefix + trimmed
                }
            }
        }
    }
}
