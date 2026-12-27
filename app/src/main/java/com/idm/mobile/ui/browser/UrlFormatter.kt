package com.idm.mobile.ui.browser

import android.net.Uri
import android.util.Patterns

object UrlFormatter {

    const val DEFAULT_HOME_URL = "https://www.google.com"
    private const val SEARCH_URL_PREFIX = "https://www.google.com/search?q="

    fun formatInput(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return DEFAULT_HOME_URL

        // Already has an explicit scheme (http://, https://, about:, etc.)
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("about:", ignoreCase = true)
        ) {
            return trimmed
        }

        // Localhost or IP with optional port
        if (trimmed.startsWith("localhost", ignoreCase = true) && !trimmed.contains(' ')) {
            return "http://$trimmed"
        }

        // Looks like a domain / URL (no spaces and matches web URL pattern or host.tld)
        if (!trimmed.contains(' ') &&
            (Patterns.WEB_URL.matcher(trimmed).matches() || trimmed.contains('.'))
        ) {
            return "https://$trimmed"
        }

        // Otherwise treat as a search query
        return SEARCH_URL_PREFIX + Uri.encode(trimmed)
    }
}
