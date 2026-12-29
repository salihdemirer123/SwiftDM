package com.idm.mobile.cookies

import android.net.Uri
import java.util.Locale

enum class SocialPlatform(
    val id: String,
    val displayName: String,
    val loginUrl: String,
    val cookieDomains: List<String>,
    val authCookieNames: Set<String>
) {
    TIKTOK(
        id = "tiktok",
        displayName = "TikTok",
        loginUrl = "https://www.tiktok.com/login",
        cookieDomains = listOf("tiktok.com"),
        authCookieNames = setOf("sessionid", "sid_tt")
    ),
    INSTAGRAM(
        id = "instagram",
        displayName = "Instagram",
        loginUrl = "https://www.instagram.com/accounts/login/",
        cookieDomains = listOf("instagram.com"),
        authCookieNames = setOf("sessionid", "ds_user_id")
    ),
    X_TWITTER(
        id = "x_twitter",
        displayName = "X (Twitter)",
        loginUrl = "https://x.com/i/flow/login",
        cookieDomains = listOf("x.com", "twitter.com"),
        authCookieNames = setOf("auth_token")
    ),
    YOUTUBE(
        id = "youtube",
        displayName = "YouTube",
        loginUrl = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https://m.youtube.com/",
        cookieDomains = listOf("youtube.com", "google.com"),
        authCookieNames = setOf("SAPISID", "__Secure-3PAPISID")
    );

    companion object {
        fun fromUrl(url: String?): SocialPlatform? {
            if (url.isNullOrBlank()) return null
            val host = runCatching { Uri.parse(url).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
            return when {
                host == "tiktok.com" || host.endsWith(".tiktok.com") -> TIKTOK
                host == "instagram.com" || host.endsWith(".instagram.com") -> INSTAGRAM
                host == "x.com" || host.endsWith(".x.com") ||
                    host == "twitter.com" || host.endsWith(".twitter.com") -> X_TWITTER
                host == "youtube.com" || host.endsWith(".youtube.com") ||
                    host == "youtu.be" -> YOUTUBE
                else -> null
            }
        }

        fun fromId(id: String?): SocialPlatform? =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}
