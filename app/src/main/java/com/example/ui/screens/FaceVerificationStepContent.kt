package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.theme.*
import com.example.verification.FaceIssueCategory
import com.example.verification.FaceVerificationStatus
import com.example.verification.FrameQualityAnalyzer
import com.example.verification.LiveSelfieVerifier
import com.example.verification.LivenessChallengeTracker
import com.example.verification.LivenessFrameInput
import com.example.verification.LivenessStage
import com.example.verification.PhotoMatchEvaluation
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private enum class SelfieUiMode {
    CONSENT,
    CAMERA_ACTIVE,
    ANALYZING,
    PASSED,
    FAILED,
    MANUAL_REVIEW
}

@Composable
fun FaceVerificationStepContent(
    uploadedPhotoUrls: List<String>,
    photosStillUploading: Boolean,
    initialStatus: String,
    initialAttempts: Int,
    onVerificationResult: (
        status: String,
        method: String,
        reason: String,
        attempts: Int,
        consentGiven: Boolean
    ) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    val verifier = remember { LiveSelfieVerifier() }
    val livenessTracker = remember { LivenessChallengeTracker() }
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    val isFrameProcessing = remember { AtomicBoolean(false) }
    val captureTriggered = remember { AtomicBoolean(false) }

    var uiMode by remember {
        mutableStateOf(
            when (initialStatus) {
                FaceVerificationStatus.SELFIE_CHECKED_CLIENT,
                FaceVerificationStatus.VERIFIED -> SelfieUiMode.PASSED
                FaceVerificationStatus.MANUAL_REVIEW_REQUESTED -> SelfieUiMode.MANUAL_REVIEW
                else -> SelfieUiMode.CONSENT
            }
        )
    }
    var consentChecked by remember { mutableStateOf(false) }
    var attempts by remember { mutableIntStateOf(initialAttempts) }
    var guidanceText by remember { mutableStateOf("Position your face inside the oval guide") }
    var countdownSeconds by remember { mutableStateOf<Int?>(null) }
    var activeIssue by remember { mutableStateOf<FaceIssueCategory?>(null) }
    var lastEvaluation by remember { mutableStateOf<PhotoMatchEvaluation?>(null) }
    var cameraErrorText by remember { mutableStateOf<String?>(null) }
    var cameraPermissionDenied by remember { mutableStateOf(false) }
    var imageCaptureRef by remember { mutableStateOf<ImageCapture?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            verifier.close()
            analyzerExecutor.shutdownNow()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            cameraPermissionDenied = false
            cameraErrorText = null
            livenessTracker.reset()
            captureTriggered.set(false)
            uiMode = SelfieUiMode.CAMERA_ACTIVE
        } else {
            cameraPermissionDenied = true
            activeIssue = FaceIssueCategory.CAMERA_PERMISSION
            cameraErrorText = "Camera permission is required to capture a live selfie. You can grant permission or request manual review below."
        }
    }

    fun startCameraWithConsent() {
        val hasCamera = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (hasCamera) {
            cameraPermissionDenied = false
            cameraErrorText = null
            livenessTracker.reset()
            captureTriggered.set(false)
            uiMode = SelfieUiMode.CAMERA_ACTIVE
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun processCapturedBitmap(bitmap: Bitmap) {
        uiMode = SelfieUiMode.ANALYZING
        attempts += 1
        coroutineScope.launch {
            val result = try {
                verifier.verifySelfieAgainstPhotos(bitmap, uploadedPhotoUrls)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            lastEvaluation = result
            if (result.passed) {
                uiMode = SelfieUiMode.PASSED
                onVerificationResult(
                    FaceVerificationStatus.SELFIE_CHECKED_CLIENT,
                    FaceVerificationStatus.METHOD_MLKIT_ON_DEVICE,
                    result.message,
                    attempts,
                    true
                )
            } else {
                activeIssue = result.issueCategory
                uiMode = SelfieUiMode.FAILED
                onVerificationResult(
                    FaceVerificationStatus.FAILED_RETRYABLE,
                    FaceVerificationStatus.METHOD_MLKIT_ON_DEVICE,
                    result.message,
                    attempts,
                    true
                )
            }
        }
    }

    fun triggerAutoCapture() {
        val capture = imageCaptureRef ?: return
        if (!captureTriggered.compareAndSet(false, true)) return

        capture.takePicture(
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bitmap = imageProxyToBitmap(image, verifier)
                    image.close()
                    if (bitmap != null) {
                        processCapturedBitmap(bitmap)
                    } else {
                        captureTriggered.set(false)
                        activeIssue = FaceIssueCategory.PROCESSING_ERROR
                        lastEvaluation = PhotoMatchEvaluation(
                            passed = false,
                            referenceFacesDetected = 0,
                            totalPhotosChecked = uploadedPhotoUrls.size,
                            matchedPhotosCount = 0,
                            averageSimilarity = 0f,
                            issueCategory = FaceIssueCategory.PROCESSING_ERROR,
                            message = "Could not decode camera image. Please retry."
                        )
                        uiMode = SelfieUiMode.FAILED
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    captureTriggered.set(false)
                    activeIssue = FaceIssueCategory.CAMERA_ERROR
                    cameraErrorText = "Camera capture error: ${exception.localizedMessage ?: "Please retry."}"
                    uiMode = SelfieUiMode.FAILED
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Live Selfie Verification",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = TextWhite
        )
        Text(
            text = "On-device check comparing your live front-camera selfie against your 5 uploaded profile photos.",
            fontSize = 12.sp,
            color = TextMuted
        )

        when (uiMode) {
            SelfieUiMode.CONSENT -> {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                    border = BorderStroke(1.dp, CharcoalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.VerifiedUser, contentDescription = null, tint = BondlyPink)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                "Biometric Privacy & Consent",
                                color = TextWhite,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                        }
                        Text(
                            "• Purpose: Confirm a real person is present and roughly matches the faces in your 5 uploaded photos.\n" +
                                "• On-device processing: Your live selfie is analyzed temporarily in device memory using Google ML Kit Face Detection.\n" +
                                "• Zero retention: Bondly does NOT upload or store your raw live selfie photo or facial measurements.\n" +
                                "• Limitation notice: This free on-device check helps deter impersonation, but is not equivalent to certified server-side biometric verification or bank-grade liveness detection.\n" +
                                "• Deletion & alternative: You can delete your account anytime in Settings or request manual review if you cannot use the camera.",
                            fontSize = 12.sp,
                            color = TextLightGrey,
                            lineHeight = 18.sp
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { consentChecked = !consentChecked }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = consentChecked,
                                onCheckedChange = { consentChecked = it },
                                modifier = Modifier.testTag("face_consent_checkbox"),
                                colors = CheckboxDefaults.colors(
                                    checkedColor = BondlyPink,
                                    uncheckedColor = CharcoalBorder,
                                    checkmarkColor = TextWhite
                                )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                "I consent to temporary on-device camera processing for this selfie check.",
                                fontSize = 12.sp,
                                color = TextWhite,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        if (photosStillUploading) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = BondlyGold.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, BondlyGold.copy(alpha = 0.5f))
                            ) {
                                Text(
                                    text = "Wait until all 5 photos finish uploading before starting comparison.",
                                    color = BondlyGold,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        if (!cameraErrorText.isNullOrBlank()) {
                            Text(cameraErrorText!!, color = ErrorRed, fontSize = 12.sp)
                        }

                        PrimaryButton(
                            text = "Start Live Selfie Check",
                            enabled = consentChecked && !photosStillUploading && uploadedPhotoUrls.size >= 5,
                            onClick = { startCameraWithConsent() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("start_face_verification_button")
                        )

                        TextButton(
                            onClick = {
                                uiMode = SelfieUiMode.MANUAL_REVIEW
                                onVerificationResult(
                                    FaceVerificationStatus.MANUAL_REVIEW_REQUESTED,
                                    "manual_review_request",
                                    "User requested alternative manual review instead of live selfie.",
                                    attempts,
                                    consentChecked
                                )
                            },
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        ) {
                            Text(
                                "Can't use camera? Request manual review",
                                color = TextLightGrey,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            SelfieUiMode.CAMERA_ACTIVE -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black)
                        .border(2.dp, if (countdownSeconds != null) OnlineGreen else BondlyPink, RoundedCornerShape(20.dp))
                ) {
                    AndroidView(
                        factory = { ctx ->
                            val previewView = PreviewView(ctx).apply {
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                            }
                            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                            cameraProviderFuture.addListener({
                                try {
                                    val cameraProvider = cameraProviderFuture.get()
                                    val preview = Preview.Builder().build().also {
                                        it.surfaceProvider = previewView.surfaceProvider
                                    }
                                    val imageCapture = ImageCapture.Builder()
                                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                                        .build()
                                    imageCaptureRef = imageCapture

                                    val analysis = ImageAnalysis.Builder()
                                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                        .build()

                                    analysis.setAnalyzer(analyzerExecutor) { imageProxy ->
                                        if (captureTriggered.get() || !isFrameProcessing.compareAndSet(false, true)) {
                                            imageProxy.close()
                                            return@setAnalyzer
                                        }
                                        val mediaImage = imageProxy.image
                                        if (mediaImage == null) {
                                            isFrameProcessing.set(false)
                                            imageProxy.close()
                                            return@setAnalyzer
                                        }

                                        val yPlane = imageProxy.planes.firstOrNull()
                                        val yBytes = if (yPlane != null) {
                                            val buf = yPlane.buffer
                                            ByteArray(buf.remaining()).also { buf.get(it) }
                                        } else {
                                            ByteArray(0)
                                        }
                                        val (brightness, sharpness) = FrameQualityAnalyzer.analyzeYPlane(
                                            yBytes = yBytes,
                                            width = imageProxy.width,
                                            height = imageProxy.height,
                                            rowStride = yPlane?.rowStride ?: imageProxy.width
                                        )
                                        val rot = imageProxy.imageInfo.rotationDegrees
                                        val inputImg = InputImage.fromMediaImage(mediaImage, rot)
                                        val frameW = if (rot == 90 || rot == 270) imageProxy.height else imageProxy.width
                                        val frameH = if (rot == 90 || rot == 270) imageProxy.width else imageProxy.height

                                        coroutineScope.launch {
                                            try {
                                                val faces = verifier.detectFaces(inputImg)
                                                val face = faces.firstOrNull()
                                                val box = face?.boundingBox
                                                val update = livenessTracker.processFrame(
                                                    LivenessFrameInput(
                                                        faceCount = faces.size,
                                                        centerXNorm = if (box != null && frameW > 0) box.exactCenterX() / frameW else 0.5f,
                                                        centerYNorm = if (box != null && frameH > 0) box.exactCenterY() / frameH else 0.5f,
                                                        faceWidthNorm = if (box != null && frameW > 0) box.width().toFloat() / frameW else 0f,
                                                        yawDegrees = face?.headEulerAngleY ?: 0f,
                                                        rollDegrees = face?.headEulerAngleZ ?: 0f,
                                                        leftEyeOpenProb = face?.leftEyeOpenProbability,
                                                        rightEyeOpenProb = face?.rightEyeOpenProbability,
                                                        brightness = brightness,
                                                        sharpnessScore = sharpness,
                                                        timestampMs = System.currentTimeMillis()
                                                    )
                                                )
                                                guidanceText = update.prompt
                                                activeIssue = update.issue
                                                countdownSeconds = update.countdownSeconds
                                                if (update.shouldAutoCapture) {
                                                    triggerAutoCapture()
                                                }
                                            } finally {
                                                imageProxy.close()
                                                isFrameProcessing.set(false)
                                            }
                                        }
                                    }

                                    cameraProvider.unbindAll()
                                    cameraProvider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_FRONT_CAMERA,
                                        preview,
                                        imageCapture,
                                        analysis
                                    )
                                } catch (e: Exception) {
                                    cameraErrorText = "Unable to open front camera: ${e.localizedMessage ?: "Hardware unavailable."}"
                                    activeIssue = FaceIssueCategory.CAMERA_ERROR
                                    uiMode = SelfieUiMode.FAILED
                                }
                            }, ContextCompat.getMainExecutor(ctx))
                            previewView
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Face Positioning Oval Guide Overlay
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val ovalW = size.width * 0.62f
                        val ovalH = size.height * 0.72f
                        val left = (size.width - ovalW) / 2f
                        val top = (size.height - ovalH) / 2f
                        drawOval(
                            color = if (countdownSeconds != null) OnlineGreen else Color.White.copy(alpha = 0.85f),
                            topLeft = Offset(left, top),
                            size = Size(ovalW, ovalH),
                            style = Stroke(width = 6f)
                        )
                    }

                    // Countdown badge when auto-capture is imminent
                    countdownSeconds?.let { sec ->
                        if (sec > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.65f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = sec.toString(),
                                    color = OnlineGreen,
                                    fontSize = 36.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    }

                    // Auto-capture guidance banner
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color.Black.copy(alpha = 0.72f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = guidanceText,
                            color = if (activeIssue == null) TextWhite else BondlyGold,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }

                Text(
                    text = "Automatic capture is enabled — no button press needed. Follow the on-screen blink & head-turn prompts.",
                    fontSize = 11.sp,
                    color = TextMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            SelfieUiMode.ANALYZING -> {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = CharcoalCard),
                    border = BorderStroke(1.dp, BondlyPink.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(color = BondlyPink)
                        Text(
                            "Comparing selfie with your 5 photos...",
                            color = TextWhite,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            "Running on-device landmark geometry comparison. Your selfie is processed in memory and not uploaded.",
                            color = TextMuted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            SelfieUiMode.PASSED -> {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = OnlineGreen.copy(alpha = 0.14f)),
                    border = BorderStroke(1.dp, OnlineGreen),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = OnlineGreen, modifier = Modifier.size(26.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("Selfie Check Passed", color = TextWhite, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                        Text(
                            text = lastEvaluation?.message
                                ?: "Your on-device live selfie check is complete. Tap Continue to review Community Rules.",
                            color = TextLightGrey,
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        )
                        Text(
                            text = "Note: Final verified badge status is reviewed by Bondly admins. Your raw selfie was discarded from memory.",
                            color = TextMuted,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            SelfieUiMode.FAILED -> {
                val reasonMsg = cameraErrorText ?: lastEvaluation?.message ?: "We could not complete the selfie check."
                val categoryLabel = when (activeIssue) {
                    FaceIssueCategory.CAMERA_PERMISSION -> "Camera Permission Needed"
                    FaceIssueCategory.CAMERA_ERROR -> "Camera Error"
                    FaceIssueCategory.NETWORK_ERROR -> "Network Issue"
                    FaceIssueCategory.PROCESSING_ERROR -> "Processing Error"
                    FaceIssueCategory.INSUFFICIENT_REFERENCE_FACES -> "Uploaded Photos Unclear"
                    FaceIssueCategory.MULTIPLE_FACES -> "Multiple Faces Detected"
                    FaceIssueCategory.NO_FACE -> "No Face Detected"
                    FaceIssueCategory.POOR_LIGHTING_DARK,
                    FaceIssueCategory.POOR_LIGHTING_BRIGHT -> "Lighting Issue"
                    FaceIssueCategory.BLURRY_IMAGE -> "Image Too Blurry"
                    else -> "Verification Retry Needed"
                }

                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = ErrorRed.copy(alpha = 0.12f)),
                    border = BorderStroke(1.dp, ErrorRed.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = ErrorRed)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(categoryLabel, color = TextWhite, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                        Text(reasonMsg, color = TextLightGrey, fontSize = 12.sp, lineHeight = 18.sp)
                        Text(
                            "You are NOT permanently rejected. Please retry in bright, even lighting with your full face visible.",
                            color = TextMuted,
                            fontSize = 11.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PrimaryButton(
                                text = "Retry Selfie",
                                onClick = {
                                    cameraErrorText = null
                                    startCameraWithConsent()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("retry_face_verification_button")
                            )
                            SecondaryButton(
                                text = "Manual Review",
                                onClick = {
                                    uiMode = SelfieUiMode.MANUAL_REVIEW
                                    onVerificationResult(
                                        FaceVerificationStatus.MANUAL_REVIEW_REQUESTED,
                                        "manual_review_request",
                                        reasonMsg,
                                        attempts,
                                        true
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            SelfieUiMode.MANUAL_REVIEW -> {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = BondlyGold.copy(alpha = 0.12f)),
                    border = BorderStroke(1.dp, BondlyGold.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.SupportAgent, contentDescription = null, tint = BondlyGold)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Manual Review Requested", color = TextWhite, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                        Text(
                            "Your profile is marked for alternative manual review by the Bondly team. You can continue registration now and retry the live selfie check later if needed.",
                            color = TextLightGrey,
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        )
                        TextButton(
                            onClick = {
                                uiMode = SelfieUiMode.CONSENT
                            }
                        ) {
                            Text("Try live selfie again instead", color = BondlyPink, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

private fun imageProxyToBitmap(image: ImageProxy, verifier: LiveSelfieVerifier): Bitmap? {
    return try {
        val raw = if (image.format == ImageFormat.JPEG) {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else {
            val yBuffer = image.planes[0].buffer
            val uBuffer = image.planes[1].buffer
            val vBuffer = image.planes[2].buffer
            val ySize = yBuffer.remaining()
            val uSize = uBuffer.remaining()
            val vSize = vBuffer.remaining()
            val nv21 = ByteArray(ySize + uSize + vSize)
            yBuffer.get(nv21, 0, ySize)
            vBuffer.get(nv21, ySize, vSize)
            uBuffer.get(nv21, ySize + vSize, uSize)
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
            val out = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), 90, out)
            val jpegBytes = out.toByteArray()
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
        } ?: return null
        verifier.rotateAndMirror(raw, image.imageInfo.rotationDegrees).also {
            if (it !== raw && !raw.isRecycled) raw.recycle()
        }
    } catch (_: Exception) {
        null
    }
}
