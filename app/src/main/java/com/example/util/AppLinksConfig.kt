package com.example.util

/**
 * Centralized configuration for verified external contact methods, official social media pages,
 * and app download / Play Store URLs.
 *
 * Leave any field blank ("") until the official verified value is provided by the app owner.
 * Never populate fabricated email addresses, social media handles, or fake download links.
 */
object AppLinksConfig {
    // Verified Contact Us details (configure before public release)
    const val SUPPORT_EMAIL: String = ""
    const val SUPPORT_WEBSITE_URL: String = ""
    const val SUPPORT_HOURS: String = ""

    // Verified Official Social Media URLs (configure before public release)
    const val INSTAGRAM_URL: String = ""
    const val FACEBOOK_URL: String = ""
    const val YOUTUBE_URL: String = ""

    // Verified App Download / Play Store / App Link URL (configure before public release)
    const val PLAY_STORE_URL: String = ""
    const val APP_DOWNLOAD_URL: String = ""

    /**
     * Returns the verified download link to include in Member ID invitations,
     * preferring the Play Store URL when configured, or empty string if neither is set.
     */
    val effectiveDownloadUrl: String
        get() = PLAY_STORE_URL.trim().ifBlank { APP_DOWNLOAD_URL.trim() }

    /**
     * Validates that a URL uses http/https before launching an external VIEW intent.
     */
    fun isValidHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.startsWith("https://") || trimmed.startsWith("http://")
    }
}
