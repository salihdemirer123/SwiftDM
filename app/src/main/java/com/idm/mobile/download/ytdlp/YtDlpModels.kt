package com.idm.mobile.download.ytdlp

import android.net.Uri
import com.idm.mobile.ui.i18n.LanguageManager
import java.util.Locale

data class YtDlpFormatOption(
    val id: String,
    val formatSelector: String,
    val label: String,
    val sizeLabel: String,
    val isAudioOnly: Boolean,
    val audioFormat: String,
    val extension: String,
    val estimatedBytes: Long = -1L,
    val directUrl: String = "",
    val directAudioUrl: String = "",
    val directUserAgent: String = "",
    val directReferer: String = "",
    val directCookie: String = ""
)

data class YtDlpVideoResult(
    val sourceUrl: String,
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val options: List<YtDlpFormatOption>
) {
    val formattedDuration: String
        get() {
            if (durationSec <= 0L) return ""
            val h = durationSec / 3600L
            val m = (durationSec % 3600L) / 60L
            val s = durationSec % 60L
            return if (h > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.US, "%d:%02d", m, s)
            }
        }
}

object SupportedPlatformMatcher {

    private val URL_REGEX = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)

    fun extractFirstUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return URL_REGEX.find(text)?.value?.trimEnd('.', ',', ')', ']')
    }

    /**
     * Returns true ONLY when the browser is on an actual downloadable video/media page
     * (never on home feeds, search results, or profile pages).
     */
    fun isDownloadableVideoPageUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        val path = uri.path?.lowercase(Locale.ROOT).orEmpty()

        return when {
            host == "youtu.be" -> path.length > 1

            host == "youtube.com" || host.endsWith(".youtube.com") -> {
                (path.startsWith("/watch") && !uri.getQueryParameter("v").isNullOrBlank()) ||
                    path.startsWith("/shorts/") && path.length > "/shorts/".length ||
                    path.startsWith("/live/") && path.length > "/live/".length
            }

            host == "x.com" || host.endsWith(".x.com") ||
                host == "twitter.com" || host.endsWith(".twitter.com") -> {
                path.contains("/status/")
            }

            host == "instagram.com" || host.endsWith(".instagram.com") -> {
                path.startsWith("/reel/") ||
                    path.startsWith("/reels/") ||
                    path.startsWith("/p/") ||
                    path.startsWith("/tv/")
            }

            host == "vm.tiktok.com" || host == "vt.tiktok.com" -> path.length > 1

            host == "tiktok.com" || host.endsWith(".tiktok.com") -> {
                path.contains("/video/") || path.startsWith("/t/")
            }

            host == "v.redd.it" -> path.length > 1

            host == "reddit.com" || host.endsWith(".reddit.com") -> {
                path.contains("/comments/")
            }

            host == "fb.watch" -> path.length > 1

            host == "facebook.com" || host.endsWith(".facebook.com") -> {
                path.startsWith("/watch") || path.contains("/reel/") || path.contains("/videos/")
            }

            host == "clips.twitch.tv" -> path.length > 1

            host == "twitch.tv" || host.endsWith(".twitch.tv") -> {
                path.startsWith("/videos/") || path.contains("/clip/")
            }

            host == "vimeo.com" || host.endsWith(".vimeo.com") -> {
                path.trim('/').all { it.isDigit() } && path.length > 1
            }

            host == "dailymotion.com" || host.endsWith(".dailymotion.com") || host == "dai.ly" -> {
                path.startsWith("/video/") || (host == "dai.ly" && path.length > 1)
            }

            host == "soundcloud.com" || host.endsWith(".soundcloud.com") -> {
                path.trim('/').split('/').size >= 2
            }

            else -> false
        }
    }

    fun platformDisplayName(url: String?): String {
        val host = runCatching { Uri.parse(url).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        return when {
            host.contains("youtube") || host.contains("youtu.be") -> "YouTube"
            host.contains("instagram") -> "Instagram"
            host.contains("tiktok") -> "TikTok"
            host.contains("twitter") || host == "x.com" || host.endsWith(".x.com") -> "X (Twitter)"
            host.contains("reddit") || host.contains("redd.it") -> "Reddit"
            host.contains("facebook") || host.contains("fb.watch") -> "Facebook"
            host.contains("twitch") -> "Twitch"
            host.contains("vimeo") -> "Vimeo"
            host.contains("soundcloud") -> "SoundCloud"
            host.contains("dailymotion") || host.contains("dai.ly") -> "Dailymotion"
            else -> LanguageManager.strings().mediaFallbackName
        }
    }
}
