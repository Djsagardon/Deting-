package com.example.data.webrtc

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.BuildConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.atomic.AtomicBoolean

sealed class CallConnectionState {
    data object Idle : CallConnectionState()
    data object OutgoingRinging : CallConnectionState()
    data object IncomingRinging : CallConnectionState()
    data object Connecting : CallConnectionState()
    data class Connected(val isVideo: Boolean) : CallConnectionState()
    data class Failed(val message: String) : CallConnectionState()
    data class Ended(val reason: String, val durationSeconds: Int) : CallConnectionState()
}

class WebRtcCallManager(
    private val context: Context,
    private val onSendOffer: (String) -> Unit,
    private val onSendAnswer: (String) -> Unit,
    private val onSendIceCandidate: (sdpMid: String, sdpMLineIndex: Int, sdp: String) -> Unit,
    private val onCallEndedCallback: (reason: String, duration: Int) -> Unit,
    private val onLocalMediaStateChanged: (micEnabled: Boolean, cameraEnabled: Boolean) -> Unit = { _, _ -> }
) {
    companion object {
        private const val TAG = "WebRtcCallManager"
        private const val ICE_DISCONNECT_TIMEOUT_MS = 15_000L
        private const val ICE_RESTART_DEBOUNCE_MS = 2_500L
        private val factoryInitLock = Any()
        @Volatile
        private var isFactorySdkInitialized = false
    }

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var durationJob: Job? = null
    private var ringbackJob: Job? = null
    private var disconnectWatchdogJob: Job? = null

    private var eglBaseInstance: EglBase? = null
    private val eglLock = Any()

    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var peerConnection: PeerConnection? = null

    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null

    private var videoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var videoCapturer: VideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null

    private var remoteVideoTrack: VideoTrack? = null
    private var remoteAudioTrack: AudioTrack? = null
    private var localRenderer: SurfaceViewRenderer? = null
    private var remoteRenderer: SurfaceViewRenderer? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var activeNetworkId: Long? = null
    private var lastIceRestartMs: Long = 0L
    private var audioFocusRequest: AudioFocusRequest? = null
    private var toneGenerator: ToneGenerator? = null
    private var ringtone: Ringtone? = null

    private var isVideoCall: Boolean = false
    private var isCaller: Boolean = false
    private var isRemoteDescriptionSet: Boolean = false
    private var hasReceivedRemoteAnswer: Boolean = false
    private var hasStartedAnswer: Boolean = false
    private var lastRemoteOfferSdp: String? = null
    private var lastRemoteAnswerSdp: String? = null
    private var pendingRemoteOfferSdp: String? = null
    private var pendingRemoteAnswerSdp: String? = null
    private var hasEndedOnceOrConnected: Boolean = false
    private val hasEnded = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)
    private val isInitialized = AtomicBoolean(false)
    private val pendingRemoteCandidates = mutableListOf<IceCandidate>()
    private val remoteCandidateDeduplicator = IceCandidateDeduplicator()
    private var attachedLocalSink: SurfaceViewRenderer? = null
    private var attachedRemoteSink: SurfaceViewRenderer? = null

    private val _connectionState = MutableStateFlow<CallConnectionState>(CallConnectionState.Idle)
    val connectionState: StateFlow<CallConnectionState> = _connectionState.asStateFlow()

    private val _isMicMuted = MutableStateFlow(false)
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val _isCameraEnabled = MutableStateFlow(true)
    val isCameraEnabled: StateFlow<Boolean> = _isCameraEnabled.asStateFlow()

    private val _isFrontCamera = MutableStateFlow(true)
    val isFrontCamera: StateFlow<Boolean> = _isFrontCamera.asStateFlow()

    private val _isSpeakerOn = MutableStateFlow(true)
    val isSpeakerOn: StateFlow<Boolean> = _isSpeakerOn.asStateFlow()

    private val _callDurationSeconds = MutableStateFlow(0)
    val callDurationSeconds: StateFlow<Int> = _callDurationSeconds.asStateFlow()

    private val _mediaErrorMessage = MutableStateFlow<String?>(null)
    val mediaErrorMessage: StateFlow<String?> = _mediaErrorMessage.asStateFlow()

    private var localRendererInitialized = false
    private var remoteRendererInitialized = false

    private fun getOrCreateEglBase(): EglBase {
        synchronized(eglLock) {
            return eglBaseInstance ?: EglBase.create().also { eglBaseInstance = it }
        }
    }

    fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun initWebRtc(isVideo: Boolean, isCaller: Boolean) {
        if (isReleased.get() || hasEnded.get()) return
        if (!isInitialized.compareAndSet(false, true)) {
            Log.d(TAG, "initWebRtc ignored because already initialized")
            return
        }

        this.isVideoCall = isVideo
        this.isCaller = isCaller
        _callDurationSeconds.value = 0
        _mediaErrorMessage.value = null
        _isFrontCamera.value = true
        _isSpeakerOn.value = isVideo // Default speaker for video, earpiece for voice
        isRemoteDescriptionSet = false
        hasReceivedRemoteAnswer = false
        hasStartedAnswer = false
        hasEndedOnceOrConnected = false
        lastRemoteOfferSdp = null
        lastRemoteAnswerSdp = null
        pendingRemoteOfferSdp = null
        pendingRemoteAnswerSdp = null
        pendingRemoteCandidates.clear()
        remoteCandidateDeduplicator.clear()
        attachedLocalSink = null
        attachedRemoteSink = null

        configureCallAudioSession(_isSpeakerOn.value)

        buildPeerConnectionFactory()
        createLocalTracks(isVideo)
        createPeerConnection()
        registerNetworkCallback()

        // Ensure UI state reflects ACTUAL created & enabled tracks (never report ON when hardware/permission failed)
        val actualMicEnabled = localAudioTrack?.enabled() == true
        val actualCamEnabled = isVideo && (localVideoTrack?.enabled() == true)
        _isMicMuted.value = !actualMicEnabled
        _isCameraEnabled.value = actualCamEnabled
        onLocalMediaStateChanged(actualMicEnabled, actualCamEnabled)

        if (isCaller) {
            _connectionState.value = CallConnectionState.OutgoingRinging
            playOutgoingRingback()
        } else {
            // Receiver has already accepted the call before entering CallScreen;
            // keep incoming ringtone stopped and transition directly to handshake.
            com.example.service.IncomingCallRingtoneController.stop()
            _connectionState.value = CallConnectionState.Connecting
            // Drain any offer that arrived before peerConnection finished initializing
            pendingRemoteOfferSdp?.let { queuedOffer ->
                pendingRemoteOfferSdp = null
                answerIncomingCall(queuedOffer)
            }
        }
    }

    private fun configureCallAudioSession(speakerOn: Boolean) {
        val am = audioManager ?: return
        try {
            requestAudioFocus(am)
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            am.isMicrophoneMute = false
            applySpeakerRouting(am, speakerOn)
        } catch (e: Exception) {
            Log.w(TAG, "Audio session configuration warning: ${e.message}")
        }
    }

    private fun requestAudioFocus(am: AudioManager) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "requestAudioFocus warning: ${e.message}")
        }
    }

    private fun abandonAudioFocus(am: AudioManager) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "abandonAudioFocus warning: ${e.message}")
        }
    }

    private fun applySpeakerRouting(am: AudioManager, speakerOn: Boolean) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devices = am.availableCommunicationDevices
                val targetDevice = if (speakerOn) {
                    devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                } else {
                    devices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                    } ?: devices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                            it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                    } ?: devices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                    }
                }
                if (targetDevice != null) {
                    val routed = am.setCommunicationDevice(targetDevice)
                    if (!routed) {
                        Log.w(TAG, "setCommunicationDevice returned false for type=${targetDevice.type}; falling back")
                        @Suppress("DEPRECATION")
                        am.isSpeakerphoneOn = speakerOn
                    }
                } else {
                    am.clearCommunicationDevice()
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = speakerOn
                }
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = speakerOn
            }
        } catch (e: Exception) {
            Log.w(TAG, "applySpeakerRouting($speakerOn) warning: ${e.message}")
            try {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = speakerOn
            } catch (_: Exception) {}
        }
    }

    private fun buildPeerConnectionFactory() {
        if (peerConnectionFactory != null) return

        val egl = getOrCreateEglBase()
        synchronized(factoryInitLock) {
            if (!isFactorySdkInitialized) {
                val initOptions = PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
                PeerConnectionFactory.initialize(initOptions)
                isFactorySdkInitialized = true
            }
        }

        val adm = JavaAudioDeviceModule.builder(context.applicationContext)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(errorMessage: String?) {
                    Log.e(TAG, "AudioRecord init error: $errorMessage")
                    scope.launch {
                        if (!hasEnded.get() && !isReleased.get()) {
                            _mediaErrorMessage.value = "Microphone initialization failed."
                        }
                    }
                }
                override fun onWebRtcAudioRecordStartError(
                    errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode?,
                    errorMessage: String?
                ) {
                    Log.e(TAG, "AudioRecord start error ($errorCode): $errorMessage")
                    scope.launch {
                        if (!hasEnded.get() && !isReleased.get()) {
                            _mediaErrorMessage.value = "Microphone could not start recording."
                        }
                    }
                }
                override fun onWebRtcAudioRecordError(errorMessage: String?) {
                    Log.e(TAG, "AudioRecord runtime error: $errorMessage")
                }
            })
            .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                override fun onWebRtcAudioTrackInitError(errorMessage: String?) {
                    Log.e(TAG, "AudioTrack init error: $errorMessage")
                    scope.launch {
                        if (!hasEnded.get() && !isReleased.get()) {
                            _mediaErrorMessage.value = "Speaker output initialization failed."
                        }
                    }
                }
                override fun onWebRtcAudioTrackStartError(
                    errorCode: JavaAudioDeviceModule.AudioTrackStartErrorCode?,
                    errorMessage: String?
                ) {
                    Log.e(TAG, "AudioTrack start error ($errorCode): $errorMessage")
                    scope.launch {
                        if (!hasEnded.get() && !isReleased.get()) {
                            _mediaErrorMessage.value = "Speaker output could not start."
                        }
                    }
                }
                override fun onWebRtcAudioTrackError(errorMessage: String?) {
                    Log.e(TAG, "AudioTrack runtime error: $errorMessage")
                }
            })
            .createAudioDeviceModule()
        audioDeviceModule = adm

        val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)

        val options = PeerConnectionFactory.Options()

        peerConnectionFactory = PeerConnectionFactory.builder()
            .setOptions(options)
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
    }

    private fun createLocalTracks(isVideo: Boolean) {
        val factory = peerConnectionFactory ?: return
        val errors = mutableListOf<String>()

        // Audio Track (strictly gated on RECORD_AUDIO permission)
        if (hasAudioPermission()) {
            try {
                val audioConstraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                }
                audioSource = factory.createAudioSource(audioConstraints)
                localAudioTrack = factory.createAudioTrack("bondly_audio_track", audioSource).apply {
                    setEnabled(true)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error creating audio track: ${e.message}", e)
                errors.add("Microphone could not be started.")
                localAudioTrack = null
            }
        } else {
            Log.w(TAG, "RECORD_AUDIO permission not granted; microphone track disabled")
            errors.add("Microphone permission is not granted.")
            localAudioTrack = null
        }

        // Video Track (strictly gated on CAMERA permission)
        if (isVideo) {
            if (hasCameraPermission()) {
                try {
                    videoCapturer = createCameraCapturer()
                    if (videoCapturer != null) {
                        val egl = getOrCreateEglBase()
                        surfaceTextureHelper = SurfaceTextureHelper.create("BondlyCaptureThread", egl.eglBaseContext)
                        videoSource = factory.createVideoSource(videoCapturer!!.isScreencast)
                        videoCapturer!!.initialize(surfaceTextureHelper, context.applicationContext, videoSource!!.capturerObserver)
                        val startedPrimary = try {
                            videoCapturer!!.startCapture(640, 480, 30)
                            true
                        } catch (capErr: Exception) {
                            Log.w(TAG, "Primary 640x480@30 capture failed, trying 320x240@15 fallback: ${capErr.message}")
                            false
                        }
                        if (!startedPrimary) {
                            videoCapturer!!.startCapture(320, 240, 15)
                        }

                        localVideoTrack = factory.createVideoTrack("bondly_video_track", videoSource).apply {
                            setEnabled(true)
                        }

                        // Attach to localRenderer if the SurfaceViewRenderer is already mounted and initialized
                        attachLocalSinkIfNeeded()
                    } else {
                        errors.add("Camera hardware unavailable.")
                        localVideoTrack = null
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error creating video capture: ${e.message}", e)
                    errors.add("Camera could not be started.")
                    localVideoTrack = null
                }
            } else {
                Log.w(TAG, "CAMERA permission not granted; video track disabled")
                errors.add("Camera permission is not granted.")
                localVideoTrack = null
            }
        }

        _mediaErrorMessage.value = if (errors.isEmpty()) null else errors.joinToString(" ")
    }

    private fun createCameraCapturer(): VideoCapturer? {
        val enumerator = if (Camera2Enumerator.isSupported(context)) {
            Camera2Enumerator(context)
        } else {
            Camera1Enumerator(true)
        }

        val deviceNames = enumerator.deviceNames
        // Prefer front camera first
        for (name in deviceNames) {
            if (enumerator.isFrontFacing(name)) {
                val capturer = enumerator.createCapturer(name, null)
                if (capturer != null) return capturer
            }
        }
        // Fallback to back camera
        for (name in deviceNames) {
            if (!enumerator.isFrontFacing(name)) {
                val capturer = enumerator.createCapturer(name, null)
                if (capturer != null) return capturer
            }
        }
        return null
    }

    private fun createPeerConnection() {
        val factory = peerConnectionFactory ?: return

        // Free public Google STUN servers (Spark Free compatible).
        // Optional TURN server may be injected via BuildConfig/env secrets without enabling paid billing.
        val iceServers = mutableListOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun3.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun4.l.google.com:19302").createIceServer()
        )
        val turnUrl = BuildConfig.WEBRTC_TURN_URL.trim()
        if (turnUrl.isNotEmpty()) {
            val turnBuilder = PeerConnection.IceServer.builder(turnUrl)
            val turnUser = BuildConfig.WEBRTC_TURN_USERNAME.trim()
            val turnCred = BuildConfig.WEBRTC_TURN_CREDENTIAL.trim()
            if (turnUser.isNotEmpty()) turnBuilder.setUsername(turnUser)
            if (turnCred.isNotEmpty()) turnBuilder.setPassword(turnCred)
            iceServers.add(turnBuilder.createIceServer())
            Log.i(TAG, "Configured optional TURN relay server.")
        }

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            iceCandidatePoolSize = 10
        }

        val observer = object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate != null && !hasEnded.get() && !isReleased.get()) {
                    val mid = candidate.sdpMid.orEmpty()
                    Log.d(TAG, "Generated ICE Candidate: sdpMid=$mid, index=${candidate.sdpMLineIndex}")
                    scope.launch {
                        if (!hasEnded.get() && !isReleased.get()) {
                            onSendIceCandidate(mid, candidate.sdpMLineIndex, candidate.sdp)
                        }
                    }
                }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                Log.d(TAG, "ICE Connection State: $newState")
                scope.launch {
                    if (hasEnded.get() || isReleased.get()) return@launch
                    when (newState) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            cancelDisconnectWatchdog()
                            stopRingtones()
                            _connectionState.value = CallConnectionState.Connected(isVideoCall)
                            syncTracksAndNotify()
                            startTimer()
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            cancelDisconnectWatchdog()
                            stopRingtones()
                            stopTimer()
                            _connectionState.value = CallConnectionState.Failed(
                                "Unable to connect the call. Please try again."
                            )
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED -> {
                            Log.w(TAG, "ICE connection disconnected; starting reconnect watchdog")
                            if (_connectionState.value is CallConnectionState.Connected) {
                                _connectionState.value = CallConnectionState.Connecting
                            }
                            startDisconnectWatchdog()
                        }
                        PeerConnection.IceConnectionState.CLOSED -> {
                            cancelDisconnectWatchdog()
                            endCall("Call closed")
                        }
                        else -> {}
                    }
                }
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                Log.d(TAG, "PeerConnection State: $newState")
                scope.launch {
                    if (hasEnded.get() || isReleased.get()) return@launch
                    when (newState) {
                        PeerConnection.PeerConnectionState.CONNECTED -> {
                            cancelDisconnectWatchdog()
                            stopRingtones()
                            _connectionState.value = CallConnectionState.Connected(isVideoCall)
                            syncTracksAndNotify()
                            startTimer()
                        }
                        PeerConnection.PeerConnectionState.FAILED -> {
                            cancelDisconnectWatchdog()
                            stopRingtones()
                            stopTimer()
                            _connectionState.value = CallConnectionState.Failed(
                                "Unable to connect the call. Please try again."
                            )
                        }
                        PeerConnection.PeerConnectionState.DISCONNECTED -> {
                            if (_connectionState.value is CallConnectionState.Connected) {
                                _connectionState.value = CallConnectionState.Connecting
                            }
                            startDisconnectWatchdog()
                        }
                        else -> {}
                    }
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track()
                Log.d(TAG, "Received remote track: ${track?.kind()}")
                when (track) {
                    is AudioTrack -> {
                        remoteAudioTrack = track
                        try {
                            track.setEnabled(true)
                            track.setVolume(1.0)
                        } catch (e: Exception) {
                            Log.w(TAG, "Error enabling remote audio track: ${e.message}")
                        }
                    }
                    is VideoTrack -> {
                        remoteVideoTrack = track
                        try {
                            track.setEnabled(true)
                        } catch (_: Exception) {}
                        scope.launch {
                            if (!hasEnded.get() && !isReleased.get()) {
                                attachRemoteSinkIfNeeded()
                            }
                        }
                    }
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState?) {
                Log.d(TAG, "Signaling state: $state")
                scope.launch {
                    if (hasEnded.get() || isReleased.get()) return@launch
                    if (state == PeerConnection.SignalingState.STABLE && !isCaller) {
                        pendingRemoteOfferSdp?.let { queuedOffer ->
                            pendingRemoteOfferSdp = null
                            answerIncomingCall(queuedOffer)
                        }
                    } else if (state == PeerConnection.SignalingState.HAVE_LOCAL_OFFER && isCaller) {
                        pendingRemoteAnswerSdp?.let { queuedAnswer ->
                            pendingRemoteAnswerSdp = null
                            onRemoteAnswerReceived(queuedAnswer)
                        }
                    }
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                Log.d(TAG, "ICE Gathering state: $state")
            }
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        }

        peerConnection = factory.createPeerConnection(rtcConfig, observer)

        // Add local tracks
        localAudioTrack?.let {
            peerConnection?.addTrack(it, listOf("bondly_stream"))
        }
        localVideoTrack?.let {
            peerConnection?.addTrack(it, listOf("bondly_stream"))
        }
    }

    private fun registerNetworkCallback() {
        val cm = connectivityManager ?: return
        if (networkCallback != null) return
        try {
            activeNetworkId = cm.activeNetwork?.networkHandle
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (hasEnded.get() || isReleased.get()) return
                    val newId = network.networkHandle
                    val prevId = activeNetworkId
                    activeNetworkId = newId
                    if (prevId != null && prevId != newId && isCaller) {
                        scope.launch {
                            if (!hasEnded.get() && !isReleased.get()) {
                                Log.i(TAG, "Active network changed ($prevId -> $newId); triggering ICE restart.")
                                attemptIceRestart()
                            }
                        }
                    }
                }
            }
            networkCallback = callback
            val request = NetworkRequest.Builder().build()
            cm.registerNetworkCallback(request, callback)
        } catch (e: Exception) {
            Log.w(TAG, "registerNetworkCallback warning: ${e.message}")
        }
    }

    private fun unregisterNetworkCallback() {
        val callback = networkCallback ?: return
        networkCallback = null
        try {
            connectivityManager?.unregisterNetworkCallback(callback)
        } catch (_: Exception) {}
    }

    private fun attemptIceRestart() {
        val pc = peerConnection ?: return
        if (!isCaller || hasEnded.get() || isReleased.get()) return
        if (pc.signalingState() != PeerConnection.SignalingState.STABLE) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastIceRestartMs < ICE_RESTART_DEBOUNCE_MS) return
        lastIceRestartMs = nowMs

        try {
            pc.restartIce()
        } catch (e: Exception) {
            Log.w(TAG, "restartIce warning: ${e.message}")
        }
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (isVideoCall) "true" else "false"))
        }
        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc != null && !hasEnded.get() && !isReleased.get()) {
                    pc.setLocalDescription(object : SdpObserver {
                        override fun onCreateSuccess(p0: SessionDescription?) {}
                        override fun onSetSuccess() {
                            scope.launch {
                                if (!hasEnded.get() && !isReleased.get()) {
                                    // Clear previous answer marker so the ICE-restart answer is processed
                                    lastRemoteAnswerSdp = null
                                    onSendOffer(desc.description)
                                    pendingRemoteAnswerSdp?.let { queuedAnswer ->
                                        pendingRemoteAnswerSdp = null
                                        onRemoteAnswerReceived(queuedAnswer)
                                    }
                                }
                            }
                        }
                        override fun onCreateFailure(err: String?) {}
                        override fun onSetFailure(err: String?) {
                            Log.w(TAG, "ICE restart setLocalDescription failed: $err")
                        }
                    }, desc)
                }
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(err: String?) {
                Log.w(TAG, "ICE restart createOffer failed: $err")
            }
            override fun onSetFailure(err: String?) {}
        }, constraints)
    }

    private fun startDisconnectWatchdog() {
        if (disconnectWatchdogJob?.isActive == true) return
        if (isCaller) {
            scope.launch {
                delay(2_000L)
                if (!hasEnded.get() && !isReleased.get() &&
                    peerConnection?.iceConnectionState() == PeerConnection.IceConnectionState.DISCONNECTED
                ) {
                    attemptIceRestart()
                }
            }
        }
        disconnectWatchdogJob = scope.launch {
            delay(ICE_DISCONNECT_TIMEOUT_MS)
            if (!hasEnded.get() && !isReleased.get()) {
                val ice = peerConnection?.iceConnectionState()
                if (ice == PeerConnection.IceConnectionState.DISCONNECTED ||
                    ice == PeerConnection.IceConnectionState.FAILED
                ) {
                    stopRingtones()
                    stopTimer()
                    _connectionState.value = CallConnectionState.Failed(
                        "Connection interrupted. Please check your internet connection."
                    )
                }
            }
        }
    }

    private fun cancelDisconnectWatchdog() {
        disconnectWatchdogJob?.cancel()
        disconnectWatchdogJob = null
    }

    /**
     * Immediately stops outgoing ringback tone and transitions caller UI from
     * OutgoingRinging -> Connecting the moment the receiver accepts the call.
     */
    fun onCallAcceptedByRemote() {
        if (hasEnded.get() || isReleased.get()) return
        stopRingtones()
        if (_connectionState.value is CallConnectionState.OutgoingRinging) {
            _connectionState.value = CallConnectionState.Connecting
        }
    }

    fun startOutgoingCall() {
        val pc = peerConnection ?: return
        if (hasEnded.get() || isReleased.get()) return
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (isVideoCall) "true" else "false"))
        }

        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc != null && !hasEnded.get() && !isReleased.get()) {
                    Log.d(TAG, "Offer created successfully")
                    pc.setLocalDescription(object : SdpObserver {
                        override fun onCreateSuccess(p0: SessionDescription?) {}
                        override fun onSetSuccess() {
                            Log.d(TAG, "Set local description (offer) successful")
                            scope.launch {
                                if (!hasEnded.get() && !isReleased.get()) {
                                    onSendOffer(desc.description)
                                    // If answer arrived before setLocalDescription(offer) completed, apply it now
                                    pendingRemoteAnswerSdp?.let { queuedAnswer ->
                                        pendingRemoteAnswerSdp = null
                                        onRemoteAnswerReceived(queuedAnswer)
                                    }
                                }
                            }
                        }
                        override fun onCreateFailure(err: String?) {}
                        override fun onSetFailure(err: String?) {
                            Log.e(TAG, "Set local description (offer) failure: $err")
                            scope.launch {
                                _connectionState.value = CallConnectionState.Failed("Unable to start the call.")
                            }
                        }
                    }, desc)
                }
            }

            override fun onSetSuccess() {}
            override fun onCreateFailure(err: String?) {
                Log.e(TAG, "Create offer failure: $err")
                scope.launch {
                    _connectionState.value = CallConnectionState.Failed("Unable to start the call.")
                }
            }
            override fun onSetFailure(err: String?) {}
        }, constraints)
    }

    fun answerIncomingCall(offerSdp: String) {
        if (hasEnded.get() || isReleased.get() || offerSdp.isBlank()) return
        val pc = peerConnection
        if (pc == null) {
            Log.d(TAG, "Queuing incoming offer until PeerConnection is initialized")
            pendingRemoteOfferSdp = offerSdp
            return
        }
        if (!CallSignalingPolicy.shouldProcessRemoteOffer(offerSdp, lastRemoteOfferSdp)) {
            Log.d(TAG, "Ignoring duplicate or blank offer SDP")
            return
        }
        if (pc.signalingState() != PeerConnection.SignalingState.STABLE) {
            Log.w(TAG, "Unexpected signaling state before setting remote offer: ${pc.signalingState()}; queuing offer")
            pendingRemoteOfferSdp = offerSdp
            return
        }
        hasStartedAnswer = true
        lastRemoteOfferSdp = offerSdp
        stopRingtones()
        if (_connectionState.value !is CallConnectionState.Connected) {
            _connectionState.value = CallConnectionState.Connecting
        }

        val offerDesc = SessionDescription(SessionDescription.Type.OFFER, offerSdp)
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onSetSuccess() {
                if (hasEnded.get() || isReleased.get()) return
                Log.d(TAG, "Set remote description (offer) successful. Creating answer...")
                isRemoteDescriptionSet = true
                drainPendingCandidates()

                val constraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (isVideoCall) "true" else "false"))
                }

                pc.createAnswer(object : SdpObserver {
                    override fun onCreateSuccess(answerDesc: SessionDescription?) {
                        if (answerDesc != null && !hasEnded.get() && !isReleased.get()) {
                            pc.setLocalDescription(object : SdpObserver {
                                override fun onCreateSuccess(p0: SessionDescription?) {}
                                override fun onSetSuccess() {
                                    Log.d(TAG, "Set local description (answer) successful")
                                    scope.launch {
                                        if (!hasEnded.get() && !isReleased.get()) {
                                            onSendAnswer(answerDesc.description)
                                        }
                                    }
                                }
                                override fun onCreateFailure(err: String?) {}
                                override fun onSetFailure(err: String?) {
                                    Log.e(TAG, "Set local description (answer) failure: $err")
                                    scope.launch {
                                        _connectionState.value = CallConnectionState.Failed("Unable to answer the call.")
                                    }
                                }
                            }, answerDesc)
                        }
                    }

                    override fun onSetSuccess() {}
                    override fun onCreateFailure(err: String?) {
                        Log.e(TAG, "Create answer failure: $err")
                        scope.launch {
                            _connectionState.value = CallConnectionState.Failed("Unable to answer the call.")
                        }
                    }
                    override fun onSetFailure(err: String?) {}
                }, constraints)
            }

            override fun onCreateFailure(p0: String?) {}
            override fun onSetFailure(err: String?) {
                Log.e(TAG, "Set remote description (offer) failure: $err")
                hasStartedAnswer = false
                scope.launch {
                    _connectionState.value = CallConnectionState.Failed("Unable to process the incoming call.")
                }
            }
        }, offerDesc)
    }

    fun onRemoteAnswerReceived(answerSdp: String) {
        if (hasEnded.get() || isReleased.get() || answerSdp.isBlank()) return
        val pc = peerConnection
        if (pc == null) {
            Log.d(TAG, "Queuing remote answer until PeerConnection is initialized")
            pendingRemoteAnswerSdp = answerSdp
            return
        }
        if (!CallSignalingPolicy.shouldProcessRemoteAnswer(answerSdp, lastRemoteAnswerSdp)) {
            Log.d(TAG, "Ignoring duplicate or blank remote answer SDP")
            return
        }
        // Immediately stop ringback tone and move caller into Connecting state
        stopRingtones()
        if (_connectionState.value is CallConnectionState.OutgoingRinging) {
            _connectionState.value = CallConnectionState.Connecting
        }

        if (pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
            Log.w(TAG, "Queuing remote answer because signalingState=${pc.signalingState()}")
            pendingRemoteAnswerSdp = answerSdp
            return
        }
        hasReceivedRemoteAnswer = true
        lastRemoteAnswerSdp = answerSdp

        val answerDesc = SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onSetSuccess() {
                if (hasEnded.get() || isReleased.get()) return
                Log.d(TAG, "Set remote description (answer) successful")
                isRemoteDescriptionSet = true
                drainPendingCandidates()
            }
            override fun onCreateFailure(p0: String?) {}
            override fun onSetFailure(err: String?) {
                Log.e(TAG, "Set remote answer description failure: $err")
                hasReceivedRemoteAnswer = false
                scope.launch {
                    _connectionState.value = CallConnectionState.Failed("Unable to complete call connection.")
                }
            }
        }, answerDesc)
    }

    fun addRemoteIceCandidate(sdpMid: String, sdpMLineIndex: Int, sdp: String) {
        if (hasEnded.get() || isReleased.get()) return
        if (!remoteCandidateDeduplicator.markIfNew(sdpMid, sdpMLineIndex, sdp)) {
            return
        }
        val candidate = IceCandidate(sdpMid, sdpMLineIndex, sdp)
        val pc = peerConnection
        if (isRemoteDescriptionSet && pc != null) {
            try {
                val added = pc.addIceCandidate(candidate)
                if (!added) {
                    Log.w(TAG, "addIceCandidate returned false (mid=$sdpMid, idx=$sdpMLineIndex)")
                }
            } catch (e: Exception) {
                Log.w(TAG, "addIceCandidate error: ${e.message}")
            }
        } else {
            pendingRemoteCandidates.add(candidate)
        }
    }

    private fun drainPendingCandidates() {
        val pc = peerConnection ?: return
        val copy = ArrayList(pendingRemoteCandidates)
        pendingRemoteCandidates.clear()
        for (cand in copy) {
            try {
                val added = pc.addIceCandidate(cand)
                if (!added) {
                    Log.w(TAG, "Queued addIceCandidate returned false (mid=${cand.sdpMid}, idx=${cand.sdpMLineIndex})")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Queued addIceCandidate error: ${e.message}")
            }
        }
    }

    private fun syncTracksAndNotify() {
        val micOn = localAudioTrack?.enabled() == true
        val camOn = isVideoCall && (localVideoTrack?.enabled() == true)
        _isMicMuted.value = !micOn
        _isCameraEnabled.value = camOn
        onLocalMediaStateChanged(micOn, camOn)
    }

    private fun attachLocalSinkIfNeeded() {
        val renderer = localRenderer ?: return
        val track = localVideoTrack ?: return
        if (!localRendererInitialized || attachedLocalSink === renderer) return
        try {
            track.addSink(renderer)
            attachedLocalSink = renderer
        } catch (e: Exception) {
            Log.w(TAG, "Error attaching local sink: ${e.message}")
        }
    }

    private fun attachRemoteSinkIfNeeded() {
        val renderer = remoteRenderer ?: return
        val track = remoteVideoTrack ?: return
        if (!remoteRendererInitialized || attachedRemoteSink === renderer) return
        try {
            track.addSink(renderer)
            attachedRemoteSink = renderer
        } catch (e: Exception) {
            Log.w(TAG, "Error attaching remote sink: ${e.message}")
        }
    }

    fun setLocalRenderer(renderer: SurfaceViewRenderer?) {
        if (localRenderer !== renderer) {
            localRenderer?.let { old ->
                try { localVideoTrack?.removeSink(old) } catch (_: Exception) {}
                if (attachedLocalSink === old) attachedLocalSink = null
                if (localRendererInitialized) {
                    try { old.release() } catch (_: Exception) {}
                }
            }
            localRenderer = renderer
            localRendererInitialized = false
        }
        if (renderer != null && !hasEnded.get() && !isReleased.get()) {
            // Always initialize renderer even if localVideoTrack isn't created yet
            // so createLocalTracks() can safely call addSink() later.
            if (!localRendererInitialized) {
                try {
                    val egl = getOrCreateEglBase()
                    renderer.init(egl.eglBaseContext, null)
                    renderer.setZOrderMediaOverlay(true)
                    renderer.setEnableHardwareScaler(true)
                    renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                    renderer.setMirror(_isFrontCamera.value)
                    localRendererInitialized = true
                } catch (e: Exception) {
                    Log.w(TAG, "Local renderer init note: ${e.message}")
                }
            }
            attachLocalSinkIfNeeded()
        }
    }

    fun releaseLocalRendererIfSame(renderer: SurfaceViewRenderer) {
        if (localRenderer === renderer) {
            try { localVideoTrack?.removeSink(renderer) } catch (_: Exception) {}
            if (attachedLocalSink === renderer) attachedLocalSink = null
            if (localRendererInitialized) {
                try { renderer.release() } catch (_: Exception) {}
            }
            localRenderer = null
            localRendererInitialized = false
        }
    }

    fun setRemoteRenderer(renderer: SurfaceViewRenderer?) {
        if (remoteRenderer !== renderer) {
            remoteRenderer?.let { old ->
                try { remoteVideoTrack?.removeSink(old) } catch (_: Exception) {}
                if (attachedRemoteSink === old) attachedRemoteSink = null
                if (remoteRendererInitialized) {
                    try { old.release() } catch (_: Exception) {}
                }
            }
            remoteRenderer = renderer
            remoteRendererInitialized = false
        }
        if (renderer != null && !hasEnded.get() && !isReleased.get()) {
            if (!remoteRendererInitialized) {
                try {
                    val egl = getOrCreateEglBase()
                    renderer.init(egl.eglBaseContext, null)
                    renderer.setZOrderMediaOverlay(false)
                    renderer.setEnableHardwareScaler(true)
                    renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                    renderer.setMirror(false)
                    remoteRendererInitialized = true
                } catch (e: Exception) {
                    Log.w(TAG, "Remote renderer init note: ${e.message}")
                }
            }
            attachRemoteSinkIfNeeded()
        }
    }

    fun releaseRemoteRendererIfSame(renderer: SurfaceViewRenderer) {
        if (remoteRenderer === renderer) {
            try { remoteVideoTrack?.removeSink(renderer) } catch (_: Exception) {}
            if (attachedRemoteSink === renderer) attachedRemoteSink = null
            if (remoteRendererInitialized) {
                try { renderer.release() } catch (_: Exception) {}
            }
            remoteRenderer = null
            remoteRendererInitialized = false
        }
    }

    fun toggleMic() {
        val track = localAudioTrack
        if (track == null) {
            _isMicMuted.value = true
            _mediaErrorMessage.value = "Microphone is unavailable or permission was denied."
            onLocalMediaStateChanged(false, _isCameraEnabled.value)
            return
        }
        val nextEnabled = !track.enabled()
        track.setEnabled(nextEnabled)
        _isMicMuted.value = !nextEnabled
        onLocalMediaStateChanged(nextEnabled, isVideoCall && (localVideoTrack?.enabled() == true))
    }

    fun toggleCamera() {
        val track = localVideoTrack
        if (track == null) {
            _isCameraEnabled.value = false
            if (isVideoCall) {
                _mediaErrorMessage.value = "Camera is unavailable or permission was denied."
            }
            onLocalMediaStateChanged(localAudioTrack?.enabled() == true, false)
            return
        }
        val nextEnabled = !track.enabled()
        track.setEnabled(nextEnabled)
        _isCameraEnabled.value = nextEnabled
        onLocalMediaStateChanged(localAudioTrack?.enabled() == true, nextEnabled)
    }

    fun switchCamera() {
        val capturer = videoCapturer as? CameraVideoCapturer ?: return
        capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontFacing: Boolean) {
                scope.launch {
                    _isFrontCamera.value = isFrontFacing
                    try {
                        localRenderer?.setMirror(isFrontFacing)
                    } catch (_: Exception) {}
                }
            }
            override fun onCameraSwitchError(errorDescription: String?) {
                Log.w(TAG, "switchCamera error: $errorDescription")
                scope.launch {
                    if (!hasEnded.get() && !isReleased.get()) {
                        _mediaErrorMessage.value = "Unable to switch camera."
                    }
                }
            }
        })
    }

    fun toggleSpeaker() {
        val newState = !_isSpeakerOn.value
        _isSpeakerOn.value = newState
        audioManager?.let { applySpeakerRouting(it, newState) }
    }

    private fun playOutgoingRingback() {
        stopRingtones()
        ringbackJob = scope.launch(Dispatchers.IO) {
            try {
                val generator = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70)
                toneGenerator = generator
                while (isActive && !hasEnded.get() && _connectionState.value is CallConnectionState.OutgoingRinging) {
                    generator.startTone(ToneGenerator.TONE_SUP_RINGTONE, 2000)
                    delay(4000L)
                }
            } catch (e: Exception) {
                Log.w(TAG, "ToneGenerator error: ${e.message}")
            }
        }
    }

    fun stopRingtones() {
        com.example.service.IncomingCallRingtoneController.stop()
        ringbackJob?.cancel()
        ringbackJob = null
        try {
            toneGenerator?.stopTone()
            toneGenerator?.release()
            toneGenerator = null
        } catch (_: Exception) {}
        try {
            ringtone?.stop()
            ringtone = null
        } catch (_: Exception) {}
    }

    private fun startTimer() {
        if (durationJob?.isActive == true) return
        if (!hasEndedOnceOrConnected) {
            _callDurationSeconds.value = 0
            hasEndedOnceOrConnected = true
        }
        durationJob = scope.launch {
            while (isActive && !hasEnded.get() && !isReleased.get()) {
                delay(1000L)
                _callDurationSeconds.value += 1
            }
        }
    }

    private fun stopTimer() {
        durationJob?.cancel()
        durationJob = null
    }

    fun endCall(reason: String = "Call ended") {
        if (!hasEnded.compareAndSet(false, true)) {
            stopRingtones()
            return
        }
        cancelDisconnectWatchdog()
        stopRingtones()
        stopTimer()
        val duration = _callDurationSeconds.value
        _connectionState.value = CallConnectionState.Ended(reason, duration)
        cleanupWebRtc()
        onCallEndedCallback(reason, duration)
    }

    private fun cleanupWebRtc() {
        unregisterNetworkCallback()
        try {
            try { localVideoTrack?.let { t -> localRenderer?.let { t.removeSink(it) } } } catch (_: Exception) {}
            try { remoteVideoTrack?.let { t -> remoteRenderer?.let { t.removeSink(it) } } } catch (_: Exception) {}

            if (localRendererInitialized) {
                try { localRenderer?.release() } catch (_: Exception) {}
            }
            if (remoteRendererInitialized) {
                try { remoteRenderer?.release() } catch (_: Exception) {}
            }
            localRenderer = null
            remoteRenderer = null
            attachedLocalSink = null
            attachedRemoteSink = null
            localRendererInitialized = false
            remoteRendererInitialized = false
            remoteVideoTrack = null
            remoteAudioTrack = null
            pendingRemoteCandidates.clear()
            remoteCandidateDeduplicator.clear()
            pendingRemoteOfferSdp = null
            pendingRemoteAnswerSdp = null
            lastRemoteOfferSdp = null
            lastRemoteAnswerSdp = null

            try { videoCapturer?.stopCapture() } catch (_: Exception) {}
            try { videoCapturer?.dispose() } catch (_: Exception) {}
            videoCapturer = null

            try { surfaceTextureHelper?.dispose() } catch (_: Exception) {}
            surfaceTextureHelper = null

            try { localVideoTrack?.dispose() } catch (_: Exception) {}
            localVideoTrack = null

            try { videoSource?.dispose() } catch (_: Exception) {}
            videoSource = null

            try { localAudioTrack?.dispose() } catch (_: Exception) {}
            localAudioTrack = null

            try { audioSource?.dispose() } catch (_: Exception) {}
            audioSource = null

            try { peerConnection?.close() } catch (_: Exception) {}
            try { peerConnection?.dispose() } catch (_: Exception) {}
            peerConnection = null

            try { peerConnectionFactory?.dispose() } catch (_: Exception) {}
            peerConnectionFactory = null

            try { audioDeviceModule?.release() } catch (_: Exception) {}
            audioDeviceModule = null
        } catch (e: Exception) {
            Log.w(TAG, "Error cleaning media session: ${e.message}")
        }

        audioManager?.let { am ->
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am.clearCommunicationDevice()
                }
            } catch (_: Exception) {}
            try { am.isMicrophoneMute = false } catch (_: Exception) {}
            try {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            } catch (_: Exception) {}
            try { am.mode = AudioManager.MODE_NORMAL } catch (_: Exception) {}
            abandonAudioFocus(am)
        }
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        hasEnded.set(true)
        cancelDisconnectWatchdog()
        stopRingtones()
        stopTimer()
        cleanupWebRtc()
        synchronized(eglLock) {
            try {
                eglBaseInstance?.release()
            } catch (_: Exception) {}
            eglBaseInstance = null
        }
        _connectionState.value = CallConnectionState.Idle
        scope.cancel()
    }
}
