package com.example.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.model.UserProfile
import com.example.data.repository.BondlyRepository
import com.example.data.upload.PhotoSlotState
import com.example.data.upload.ProfilePhotoUploadManager
import com.example.ui.theme.*
import com.example.ui.viewmodel.BondlySessionUiViewModel
import androidx.lifecycle.viewmodel.compose.viewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoManagementScreen(
    currentUserId: String = "",
    profile: UserProfile,
    repository: BondlyRepository,
    sessionUiViewModel: BondlySessionUiViewModel = viewModel(),
    onBack: () -> Unit
) {
    val context = LocalContext.current

    // Lifecycle-safe upload manager preserved across Photo Picker round-trips & config changes
    val uploadManager = remember(currentUserId, sessionUiViewModel) {
        sessionUiViewModel.getOrCreatePhotoManager(
            userId = currentUserId,
            existingPhotoUrls = profile.profilePhotoUrls,
            repository = repository,
            appContext = context.applicationContext ?: context
        )
    }

    LaunchedEffect(profile.profilePhotoUrls) {
        if (profile.profilePhotoUrls.isNotEmpty()) {
            uploadManager.initializeFromExisting(profile.profilePhotoUrls)
        }
    }

    val photoSlots by uploadManager.slots.collectAsState()
    val isSequentialUploading by uploadManager.isSequentialUploading.collectAsState()
    val activeSlotIndex by uploadManager.activeSlotIndex.collectAsState()

    // Multi-photo picker launcher: Selects up to 5 photos in ONE operation without leaving this screen
    val multiPhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(5)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            sessionUiViewModel.onPhotoManagementMultipleSelected(context, uris, currentUserId)
        }
    }

    // Single-photo picker launcher: Target a specific slot (preserved in ViewModel across picker lifecycle)
    val singlePhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        sessionUiViewModel.onPhotoManagementSingleSelected(context, uri, currentUserId)
    }

    // Count successful and failed slots
    val successCount = photoSlots.count { it is PhotoSlotState.Success }
    val failedSlots = photoSlots.mapIndexedNotNull { idx, state ->
        if (state is PhotoSlotState.Failed) idx to state else null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Manage Photos ($successCount/5)",
                            color = TextWhite,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                        Text(
                            text = if (successCount == 5) "All 5 photos uploaded" else "5 photos required for connection",
                            color = if (successCount == 5) OnlineGreen else TextMuted,
                            fontSize = 11.sp
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = TextWhite
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CharcoalDark)
            )
        },
        containerColor = CharcoalDark
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            if (failedSlots.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ErrorRed.copy(alpha = 0.15f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, ErrorRed.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = ErrorRed,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${failedSlots.size} photo(s) failed to upload",
                                color = TextWhite,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                            val firstError = failedSlots.firstOrNull()?.second?.errorMessage ?: "Connection error"
                            Text(
                                text = firstError,
                                color = TextLightGrey,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(
                            onClick = {
                                failedSlots.forEach { (idx, _) ->
                                    uploadManager.retrySlot(context, idx, currentUserId)
                                }
                            }
                        ) {
                            Text("Retry All", color = BondlyPink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Top action button: Select up to 5 photos together in 1 operation
            Button(
                onClick = {
                    multiPhotoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("select_all_photos_button"),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BondlyPink)
            ) {
                Icon(
                    imageVector = Icons.Default.PhotoLibrary,
                    contentDescription = null,
                    tint = TextWhite,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isSequentialUploading) "Add / Replace Photos (Uploading...)" else "Select Up to 5 Photos Together",
                    fontWeight = FontWeight.Bold,
                    color = TextWhite,
                    fontSize = 14.sp
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Explanation / guidance text
            Text(
                text = "Bondly requires exactly 5 photos. Your 1st photo is your primary profile cover. Uploads proceed securely one at a time via encrypted storage.",
                color = TextLightGrey,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )

            Spacer(modifier = Modifier.height(14.dp))

            // EXACTLY 5 PHOTO SLOTS in a clean, responsive 2-column or 3-column layout
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                items(ProfilePhotoUploadManager.MAX_SLOTS) { slotIndex ->
                    val slotState = photoSlots.getOrElse(slotIndex) { PhotoSlotState.Empty }
                    val isPrimary = slotIndex == 0
                    val isCurrentlyUploadingThisSlot = isSequentialUploading && activeSlotIndex == slotIndex

                    PhotoSlotCard(
                        slotIndex = slotIndex,
                        isPrimary = isPrimary,
                        slotState = slotState,
                        isUploadingThis = isCurrentlyUploadingThisSlot,
                        onSlotClick = {
                            when (slotState) {
                                is PhotoSlotState.Failed -> {
                                    uploadManager.retrySlot(context, slotIndex, currentUserId)
                                }
                                is PhotoSlotState.Uploading -> {
                                    // Busy uploading, ignore clicks
                                }
                                else -> {
                                    sessionUiViewModel.targetSinglePhotoSlotIndex = slotIndex
                                    singlePhotoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                }
                            }
                        },
                        onDeleteClick = {
                            uploadManager.clearSlot(slotIndex, currentUserId)
                        },
                        onRetryClick = {
                            uploadManager.retrySlot(context, slotIndex, currentUserId)
                        }
                    )
                }
            }
        }
    }
}

/**
 * Individual Photo Slot Card supporting Empty, Selected, Uploading, Success, and Failed states.
 */
@Composable
private fun PhotoSlotCard(
    slotIndex: Int,
    isPrimary: Boolean,
    slotState: PhotoSlotState,
    isUploadingThis: Boolean,
    onSlotClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onRetryClick: () -> Unit
) {
    val borderColor = when {
        slotState is PhotoSlotState.Success -> OnlineGreen
        isUploadingThis || slotState is PhotoSlotState.Uploading -> BondlyPink
        slotState is PhotoSlotState.Failed -> ErrorRed
        slotState is PhotoSlotState.Selected -> BondlyGold
        isPrimary -> BondlyPink.copy(alpha = 0.8f)
        else -> CharcoalBorder
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(180.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(CharcoalCard)
            .border(1.5.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable(enabled = !isUploadingThis) { onSlotClick() }
            .testTag("photo_slot_$slotIndex"),
        contentAlignment = Alignment.Center
    ) {
        val displayUrl = slotState.displayUrl

        if (!displayUrl.isNullOrEmpty() && (slotState is PhotoSlotState.Success || slotState is PhotoSlotState.Selected || slotState is PhotoSlotState.Uploading)) {
            // Display loaded image
            AsyncImage(
                model = displayUrl,
                contentDescription = "Photo Slot ${slotIndex + 1}",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            // Primary Cover badge
            if (isPrimary) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = BondlyPink,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    Text(
                        text = "Primary Cover",
                        color = TextWhite,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            // Success checkmark indicator
            if (slotState is PhotoSlotState.Success) {
                Surface(
                    shape = CircleShape,
                    color = OnlineGreen,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .size(22.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Uploaded",
                            tint = CharcoalDark,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // Remove/Delete photo button
            if (!isUploadingThis) {
                IconButton(
                    onClick = onDeleteClick,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.65f))
                        .testTag("delete_photo_slot_$slotIndex")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Remove photo",
                        tint = TextWhite,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // Uploading indicator overlay
        if (isUploadingThis || slotState is PhotoSlotState.Uploading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                        color = BondlyPink,
                        strokeWidth = 3.dp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Uploading...",
                        color = TextWhite,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "via secure cloud",
                        color = TextLightGrey,
                        fontSize = 9.sp
                    )
                }
            }
        }

        // Failed state with retry affordance
        if (slotState is PhotoSlotState.Failed) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(CharcoalCardElevated.copy(alpha = 0.95f))
                    .padding(8.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Upload Failed",
                        tint = ErrorRed,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Upload Failed",
                        color = TextWhite,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = slotState.errorMessage,
                        color = TextLightGrey,
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = onRetryClick,
                        colors = ButtonDefaults.buttonColors(containerColor = BondlyPink),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier
                            .height(28.dp)
                            .testTag("retry_slot_$slotIndex")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            tint = TextWhite,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Retry", fontSize = 11.sp, color = TextWhite)
                    }
                }
            }
        }

        // Empty state placeholder
        if (slotState is PhotoSlotState.Empty) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = CharcoalCardElevated,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.AddAPhoto,
                            contentDescription = "Add photo to slot ${slotIndex + 1}",
                            tint = if (isPrimary) BondlyPink else TextMuted,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (isPrimary) "Slot 1 (Primary)" else "Slot ${slotIndex + 1}",
                    color = if (isPrimary) BondlyPink else TextLightGrey,
                    fontWeight = if (isPrimary) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 12.sp
                )
                Text(
                    text = "Tap to choose",
                    color = TextMuted,
                    fontSize = 10.sp
                )
            }
        }
    }
}
