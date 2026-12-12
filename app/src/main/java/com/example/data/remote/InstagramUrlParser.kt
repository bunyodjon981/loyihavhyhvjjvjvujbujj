package com.example.data.remote

import java.net.URI

object InstagramUrlParser {

    private val reservedPaths = setOf(
        "p", "reel", "reels", "stories", "explore", "accounts", "direct", "tv", "about", "legal", "developer"
    )

    private val validUsernameRegex = Regex("^[A-Za-z0-9._]{1,30}$")

    /**
     * Parses either a full Instagram profile URL (e.g., https://www.instagram.com/cristiano/?igsh=...)
     * or a plain username / @username into a normalized lowercase username.
     */
    fun extractUsername(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val candidate = if (trimmed.contains("instagram.com", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            val normalizedUrl = if (trimmed.startsWith("http", ignoreCase = true)) {
                trimmed
            } else {
                "https://$trimmed"
            }
            val pathSegments = runCatching {
                URI(normalizedUrl).path.orEmpty()
                    .split("/")
                    .filter { it.isNotBlank() }
            }.getOrElse { emptyList() }

            val first = pathSegments.firstOrNull()?.removePrefix("@") ?: return null
            if (first.lowercase() in reservedPaths) return null
            first
        } else {
            trimmed.removePrefix("@").trim().substringBefore("?").substringBefore("/")
        }

        val cleaned = candidate.trim()
        return if (validUsernameRegex.matches(cleaned)) cleaned.lowercase() else null
    }
}
