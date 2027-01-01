package com.example.data.webrtc

/**
 * Pure, JVM-testable WebRTC signaling & ICE candidate validation helpers.
 * Shared by [WebRtcCallManager] and [com.example.ui.screens.CallScreen].
 */
object CallSignalingPolicy {

    /**
     * Canonical deduplication key for an ICE candidate based on SDP content rather than
     * Firestore document ID alone.
     */
    fun iceCandidateKey(sdpMid: String?, sdpMLineIndex: Int, sdp: String?): String {
        val mid = sdpMid.orEmpty().trim()
        val body = sdp.orEmpty().trim()
        return "$mid|$sdpMLineIndex|$body"
    }

    /**
     * Returns true only when the candidate contains a non-blank SDP payload.
     */
    fun isValidIceCandidate(sdp: String?): Boolean = !sdp.isNullOrBlank()

    /**
     * Determines whether a remote SDP offer should be processed (non-blank and distinct from
     * the last processed offer, allowing ICE-restart offers through).
     */
    fun shouldProcessRemoteOffer(offerSdp: String?, lastProcessedOfferSdp: String?): Boolean {
        val clean = offerSdp?.trim().orEmpty()
        if (clean.isEmpty()) return false
        return clean != lastProcessedOfferSdp?.trim()
    }

    /**
     * Determines whether a remote SDP answer should be processed (non-blank and distinct from
     * the last processed answer, allowing ICE-restart answers through).
     */
    fun shouldProcessRemoteAnswer(answerSdp: String?, lastProcessedAnswerSdp: String?): Boolean {
        val clean = answerSdp?.trim().orEmpty()
        if (clean.isEmpty()) return false
        return clean != lastProcessedAnswerSdp?.trim()
    }

    /**
     * Terminal call statuses that cannot be reopened and must terminate active ringing/media.
     */
    val TERMINAL_STATUSES: Set<String> = setOf(
        "ended",
        "rejected",
        "missed",
        "busy",
        "timeout",
        "failed"
    )

    fun isTerminalStatus(status: String?): Boolean =
        status?.trim()?.lowercase() in TERMINAL_STATUSES
}

/**
 * Lightweight, non-thread-safe deduplicator for remote ICE candidates.
 * Callers must invoke on a single thread (e.g., Main thread or synchronized block).
 */
class IceCandidateDeduplicator {
    private val seenKeys = mutableSetOf<String>()

    /**
     * Returns true if this candidate is valid and has not been seen yet (and marks it seen).
     */
    fun markIfNew(sdpMid: String?, sdpMLineIndex: Int, sdp: String?): Boolean {
        if (!CallSignalingPolicy.isValidIceCandidate(sdp)) return false
        val key = CallSignalingPolicy.iceCandidateKey(sdpMid, sdpMLineIndex, sdp)
        return seenKeys.add(key)
    }

    fun clear() {
        seenKeys.clear()
    }

    fun size(): Int = seenKeys.size
}
