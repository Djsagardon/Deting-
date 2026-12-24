package com.example.util

/**
 * Formats native Android share messages for Bondly Member ID invitations.
 * Only appends a download/Play Store link when a verified URL is configured.
 */
object ShareMessageFormatter {

    fun formatMemberIdInvite(
        memberId: String,
        downloadUrl: String = AppLinksConfig.effectiveDownloadUrl
    ): String {
        val cleanId = memberId.trim()
        val cleanUrl = downloadUrl.trim().takeIf { AppLinksConfig.isValidHttpUrl(it) }.orEmpty()

        return buildString {
            append("Join me on Mini Match!\n\n")
            if (cleanId.isNotEmpty()) {
                append("My Mini Match Member ID: ")
                append(cleanId)
                append("\n")
            }
            append("Connect with me directly using Search by Member ID inside the app.")
            if (cleanUrl.isNotEmpty()) {
                append("\n\nDownload Mini Match: ")
                append(cleanUrl)
            }
        }
    }
}
