package com.example.util

import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.functions.FirebaseFunctionsException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException

class NoInternetException(
    message: String = "No internet connection. Please connect to the internet and try again."
) : Exception(message)

class ServerUnavailableException(
    message: String = "Unable to reach server. Please check your connection and try again."
) : Exception(message)

class AuthExpiredException(
    message: String = "Your session has expired. Please sign in again."
) : Exception(message)

class StorageServiceException(
    message: String = "Photo storage service is temporarily unavailable. Please try again."
) : Exception(message)

class DatabasePermissionException(
    message: String = "You do not have permission to perform this action."
) : Exception(message)

class ServerTimeoutException(
    message: String = "Server request timed out. Please try again."
) : Exception(message)

class MemberIdAllocationException(
    message: String = "Unable to generate a unique Member ID right now. Please try again."
) : Exception(message)

object BondlyErrorClassifier {

    const val MSG_NO_INTERNET = "No internet connection. Please connect to the internet and try again."
    const val MSG_SERVER_UNAVAILABLE = "Unable to connect to live server. Please check your connection and try again."
    const val MSG_AUTH_EXPIRED = "Your session has expired. Please sign in again."
    const val MSG_STORAGE_UNAVAILABLE = "Upload server is temporarily unreachable. Please try again later."
    const val MSG_STORAGE_FAILED = "Photo storage service could not complete the upload. Please try again."
    const val MSG_PERMISSION_DENIED = "Access denied. Please ensure your profile is complete or verify permissions."
    const val MSG_TIMEOUT = "Server request timed out. Please check your connection and try again."
    const val MSG_BUSY = "The server is busy right now. Please try again in a moment."
    const val MSG_MEMBER_ID_FAILED = "Unable to generate a unique Member ID right now. Please try again."
    const val MSG_GENERIC = "Something went wrong. Please check your connection and try again."

    fun getUserFriendlyMessage(throwable: Throwable?): String {
        if (throwable == null) return MSG_GENERIC
        val rawMsg = throwable.message?.trim() ?: ""

        return when {
            throwable is NoInternetException -> rawMsg.ifBlank { MSG_NO_INTERNET }
            throwable is ServerUnavailableException -> rawMsg.ifBlank { MSG_SERVER_UNAVAILABLE }
            throwable is AuthExpiredException -> rawMsg.ifBlank { MSG_AUTH_EXPIRED }
            throwable is StorageServiceException -> rawMsg.ifBlank { MSG_STORAGE_FAILED }
            throwable is DatabasePermissionException -> rawMsg.ifBlank { MSG_PERMISSION_DENIED }
            throwable is ServerTimeoutException -> rawMsg.ifBlank { MSG_TIMEOUT }
            throwable is MemberIdAllocationException -> rawMsg.ifBlank { MSG_MEMBER_ID_FAILED }

            throwable is UnknownHostException -> MSG_NO_INTERNET
            throwable is ConnectException -> MSG_SERVER_UNAVAILABLE
            throwable is SocketTimeoutException || throwable is TimeoutException -> MSG_TIMEOUT

            throwable is FirebaseAuthInvalidUserException || throwable is FirebaseAuthRecentLoginRequiredException ->
                MSG_AUTH_EXPIRED

            throwable is FirebaseFirestoreException -> {
                when (throwable.code) {
                    FirebaseFirestoreException.Code.UNAVAILABLE -> MSG_SERVER_UNAVAILABLE
                    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> MSG_TIMEOUT
                    FirebaseFirestoreException.Code.ABORTED -> MSG_BUSY
                    FirebaseFirestoreException.Code.PERMISSION_DENIED -> MSG_PERMISSION_DENIED
                    FirebaseFirestoreException.Code.UNAUTHENTICATED -> MSG_AUTH_EXPIRED
                    else -> rawMsg.ifBlank { MSG_SERVER_UNAVAILABLE }
                }
            }

            throwable is FirebaseFunctionsException -> {
                when (throwable.code) {
                    FirebaseFunctionsException.Code.UNAVAILABLE -> MSG_SERVER_UNAVAILABLE
                    FirebaseFunctionsException.Code.DEADLINE_EXCEEDED -> MSG_TIMEOUT
                    FirebaseFunctionsException.Code.ABORTED -> MSG_BUSY
                    FirebaseFunctionsException.Code.PERMISSION_DENIED -> MSG_PERMISSION_DENIED
                    FirebaseFunctionsException.Code.UNAUTHENTICATED -> MSG_AUTH_EXPIRED
                    FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED -> sanitizeUserFacingMessage(rawMsg, MSG_MEMBER_ID_FAILED)
                    else -> sanitizeUserFacingMessage(rawMsg, MSG_SERVER_UNAVAILABLE)
                }
            }

            rawMsg.contains("No internet", ignoreCase = true) ||
                rawMsg.contains("network connection", ignoreCase = true) -> MSG_NO_INTERNET

            rawMsg.contains("PERMISSION_DENIED", ignoreCase = true) -> MSG_PERMISSION_DENIED
            rawMsg.contains("UNAVAILABLE", ignoreCase = true) -> MSG_SERVER_UNAVAILABLE
            rawMsg.contains("timeout", ignoreCase = true) -> MSG_TIMEOUT
            rawMsg.contains("session", ignoreCase = true) || rawMsg.contains("unauthenticated", ignoreCase = true) -> MSG_AUTH_EXPIRED

            else -> sanitizeUserFacingMessage(rawMsg, MSG_GENERIC)
        }
    }

    private val CALL_TECH_REGEX = Regex(
        "\\b(webrtc|web\\s*tcr|ice|sdp|stun|turn|peerconnection)\\b",
        RegexOption.IGNORE_CASE
    )
    private val INTERNAL_TECH_REGEX = Regex(
        "\\b(firestore|firebase|fcm|imgbb|admob|agora|sdk|ssv|ml\\s*kit|security\\s*rules|database\\s*permissions)\\b",
        RegexOption.IGNORE_CASE
    )

    fun sanitizeUserFacingMessage(rawMsg: String?, fallback: String = MSG_GENERIC): String {
        val clean = rawMsg?.trim().orEmpty()
        if (clean.isEmpty()) return fallback
        if (CALL_TECH_REGEX.containsMatchIn(clean)) {
            return "Connection interrupted. Please check your internet connection."
        }
        if (INTERNAL_TECH_REGEX.containsMatchIn(clean)) {
            return fallback
        }
        return clean
    }
}

/**
 * Determines whether a FirebaseFunctionsException represents a genuine server-side business rule
 * rejection (which should be surfaced directly to the user) versus an undeployed/unreachable
 * Cloud Function transport error (which must fall back to the verified Firestore path).
 *
 * Specifically: an undeployed Cloud Function returns HTTP 404, which the Firebase Functions
 * Android SDK surfaces as FirebaseFunctionsException(code = Code.NOT_FOUND, message = "NOT_FOUND").
 */
object BondlyCallableFallbackPolicy {

    private val RAW_TRANSPORT_MESSAGES = setOf(
        "NOT_FOUND",
        "UNIMPLEMENTED",
        "UNAVAILABLE",
        "INTERNAL",
        "UNKNOWN",
        "DEADLINE_EXCEEDED",
        "PERMISSION_DENIED",
        "FAILED_PRECONDITION"
    )

    fun isUndeployedOrTransportError(code: FirebaseFunctionsException.Code, message: String?): Boolean {
        val trimmed = message?.trim().orEmpty()
        if (code == FirebaseFunctionsException.Code.NOT_FOUND ||
            code == FirebaseFunctionsException.Code.UNIMPLEMENTED ||
            code == FirebaseFunctionsException.Code.UNAVAILABLE ||
            code == FirebaseFunctionsException.Code.INTERNAL ||
            code == FirebaseFunctionsException.Code.UNKNOWN ||
            code == FirebaseFunctionsException.Code.DEADLINE_EXCEEDED
        ) {
            return true
        }
        if (trimmed.isEmpty() || trimmed.uppercase() in RAW_TRANSPORT_MESSAGES) {
            return true
        }
        return false
    }

    /**
     * Returns true ONLY when a deployed Cloud Function returned an explicit business validation
     * error message (e.g., blocked user, already matched, quota reached) that should be returned
     * immediately without falling back to Firestore.
     */
    fun shouldSurfaceBusinessError(code: FirebaseFunctionsException.Code, message: String?): Boolean {
        if (isUndeployedOrTransportError(code, message)) return false
        return code == FirebaseFunctionsException.Code.ALREADY_EXISTS ||
            code == FirebaseFunctionsException.Code.FAILED_PRECONDITION ||
            code == FirebaseFunctionsException.Code.PERMISSION_DENIED ||
            code == FirebaseFunctionsException.Code.INVALID_ARGUMENT ||
            code == FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED
    }
}

/**
 * Pure deterministic helpers for canonical Bondly match/request document IDs and schema-bounded
 * participant display snapshots.
 */
object BondlyMatchKeyHelper {

    fun canonicalMatchId(uidA: String, uidB: String): String {
        val a = uidA.trim()
        val b = uidB.trim()
        return if (a < b) "${a}_$b" else "${b}_$a"
    }

    fun canonicalRequestId(senderUid: String, receiverUid: String): String {
        return "${senderUid.trim()}_${receiverUid.trim()}"
    }

    fun resolveParticipantDisplayName(profileName: String?, fallbackName: String?): String {
        return profileName?.trim()?.takeIf { it.isNotBlank() }?.take(80)
            ?: fallbackName?.trim()?.takeIf { it.isNotBlank() }?.take(80)
            ?: "Mini Match Member"
    }

    fun resolveParticipantPhotoUrl(profilePhotos: List<String>?, fallbackPhoto: String?): String {
        val primary = profilePhotos?.firstOrNull { it.isNotBlank() }?.trim()
        val chosen = primary ?: fallbackPhoto?.trim().orEmpty()
        return chosen.take(1000)
    }
}

