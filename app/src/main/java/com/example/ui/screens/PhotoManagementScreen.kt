package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.model.UserProfile
import com.example.data.repository.BondlyRepository
import com.example.data.upload.PhotoSlotState
import com.example.data.upload.ProfilePhotoUploadManager
import com.example.ui.components.BondlyNetworkImage
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.components.PrimaryButton
import com.example.ui.theme.*
import com.example.ui.viewmodel.BondlySessionUiViewModel
import com.example.util.BondlyImageTier

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoManagementScreen(
    currentUserId: String = "",
    profile: UserProfile,
    repository: BondlyRepository,
    sessionUiViewModel: BondlySessionUiViewModel = viewModel(),
    onBack: () -> Unit
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current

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

    val multiPhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(5)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            sessionUiViewModel.onPhotoManagementMultipleSelected(context, uris, currentUserId)
        }
    }

    val singlePhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        sessionUiViewModel.onPhotoManagementSingleSelected(context, uri, currentUserId)
    }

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
                            color = palette.textPrimary,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (successCount == 5) "All 5 photos uploaded" else "5 photos required for full visibility",
                            color = if (successCount == 5) OnlineGreen else palette.textMuted,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = palette.textPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.background)
            )
        },
        containerColor = palette.background
    ) { innerPadding ->
        BondlyScreenContainer(
            innerPadding = innerPadding,
            maxWidth = 640.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp)
            ) {
            if (failedSlots.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = palette.destructiveSoft,
                    border = BorderStroke(1.dp, ErrorRed.copy(alpha = 0.5f)),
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
                                color = palette.textPrimary,
                                style = MaterialTheme.typography.labelLarge
                            )
                            val firstError = failedSlots.firstOrNull()?.second?.errorMessage ?: "Connection error"
                            Text(
                                text = firstError,
                                color = palette.textSecondary,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(
                            onClick = {
                                uploadManager.retryAllFailed(context, currentUserId)
                            }
                        ) {
                            Text("Retry All", color = palette.brandPrimary, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }

            PrimaryButton(
                text = if (isSequentialUploading) "Add / Replace Photos (Uploading...)" else "Select Up to 5 Photos Together",
                onClick = {
                    multiPhotoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.PhotoLibrary,
                        contentDescription = null,
                        tint = TextWhite,
                        modifier = Modifier.size(19.dp)
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("select_all_photos_button")
            )

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "Tap \"Set Primary\" on any uploaded photo to make it your main profile cover shown across Discover, Matches, and Chat. All 5 photos stay saved.",
                color = palette.textMuted,
                style = MaterialTheme.typography.bodySmall
            )

            Spacer(modifier = Modifier.height(14.dp))

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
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
                                is PhotoSlotState.Uploading -> Unit
                                else -> {
                                    sessionUiViewModel.targetSinglePhotoSlotIndex = slotIndex
                                    singlePhotoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                }
                            }
                        },
                        onDeleteClick = { uploadManager.clearSlot(slotIndex, currentUserId) },
                        onRetryClick = { uploadManager.retrySlot(context, slotIndex, currentUserId) },
                        onSetPrimaryClick = {
                            uploadManager.promoteSlotToPrimary(slotIndex, currentUserId) { result ->
                                if (result.isSuccess) {
                                    android.widget.Toast.makeText(
                                        context,
                                        "Primary profile photo updated!",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    android.widget.Toast.makeText(
                                        context,
                                        result.exceptionOrNull()?.localizedMessage ?: "Failed to update primary photo.",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    )
                }
            }
            }
        }
    }
}

@Composable
private fun PhotoSlotCard(
    slotIndex: Int,
    isPrimary: Boolean,
    slotState: PhotoSlotState,
    isUploadingThis: Boolean,
    onSlotClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onRetryClick: () -> Unit,
    onSetPrimaryClick: () -> Unit
) {
    val palette = BondlyTheme.colors
    val borderColor = when {
        slotState is PhotoSlotState.Success -> OnlineGreen
        isUploadingThis || slotState is PhotoSlotState.Uploading -> palette.brandPrimary
        slotState is PhotoSlotState.Failed -> ErrorRed
        slotState is PhotoSlotState.Selected -> BondlyGold
        isPrimary -> palette.brandPrimary.copy(alpha = 0.7f)
        else -> palette.border
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(185.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(palette.card)
            .border(1.5.dp, borderColor, RoundedCornerShape(20.dp))
            .clickable(enabled = !isUploadingThis) { onSlotClick() }
            .testTag("photo_slot_$slotIndex"),
        contentAlignment = Alignment.Center
    ) {
        val displayUrl = slotState.displayUrl

        if (!displayUrl.isNullOrEmpty() && (slotState is PhotoSlotState.Success || slotState is PhotoSlotState.Selected || slotState is PhotoSlotState.Uploading)) {
            BondlyNetworkImage(
                model = displayUrl,
                contentDescription = "Photo Slot ${slotIndex + 1}",
                tier = BondlyImageTier.CARD_THUMB,
                contentScale = ContentScale.Crop,
                showRetryOnError = true,
                modifier = Modifier.fillMaxSize()
            )

            if (isPrimary) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = BondlyPink,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = null,
                            tint = TextWhite,
                            modifier = Modifier.size(11.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "Primary Photo",
                            color = TextWhite,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (slotState is PhotoSlotState.Success) {
                if (isPrimary) {
                    Surface(
                        shape = CircleShape,
                        color = OnlineGreen,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(8.dp)
                            .size(24.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Uploaded",
                                tint = TextWhite,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                } else {
                    Surface(
                        onClick = onSetPrimaryClick,
                        shape = RoundedCornerShape(12.dp),
                        color = Color.Black.copy(alpha = 0.78f),
                        border = BorderStroke(1.dp, BondlyPink.copy(alpha = 0.85f)),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(8.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("set_primary_photo_$slotIndex")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.StarOutline,
                                contentDescription = "Set as primary photo",
                                tint = BondlyPink,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Set Primary",
                                color = TextWhite,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            if (!isUploadingThis) {
                IconButton(
                    onClick = onDeleteClick,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(32.dp)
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

        if (isUploadingThis || slotState is PhotoSlotState.Uploading) {
            val uploading = slotState as? PhotoSlotState.Uploading
            val progressPct = uploading?.progressPercent ?: 0
            val progressFraction = (progressPct / 100f).coerceIn(0.05f, 1f)
            val label = uploading?.statusLabel?.takeIf { it.isNotBlank() }
                ?: if (progressPct > 0) "Uploading $progressPct%" else "Uploading..."
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier.size(34.dp),
                        color = BondlyPink,
                        trackColor = Color.White.copy(alpha = 0.25f),
                        strokeWidth = 3.dp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(label, color = TextWhite, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("Please wait...", color = TextLightGrey, fontSize = 10.sp)
                }
            }
        }

        if (slotState is PhotoSlotState.Failed) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.cardElevated.copy(alpha = 0.96f))
                    .padding(10.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Default.Warning, contentDescription = "Upload Failed", tint = ErrorRed, modifier = Modifier.size(28.dp))
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Upload Failed", color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = slotState.errorMessage,
                        color = palette.textSecondary,
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = onRetryClick,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.brandPrimary),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier
                            .height(32.dp)
                            .testTag("retry_slot_$slotIndex")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = TextWhite, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Retry", fontSize = 11.sp, color = TextWhite)
                    }
                }
            }
        }

        if (slotState is PhotoSlotState.Empty) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = palette.brandPrimarySoft,
                    modifier = Modifier.size(46.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.AddAPhoto,
                            contentDescription = "Add photo to slot ${slotIndex + 1}",
                            tint = if (isPrimary) palette.brandPrimary else palette.textMuted,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (isPrimary) "Slot 1 (Primary)" else "Slot ${slotIndex + 1}",
                    color = if (isPrimary) palette.brandPrimary else palette.textPrimary,
                    fontWeight = if (isPrimary) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 12.sp
                )
                Text("Tap to choose", color = palette.textMuted, fontSize = 10.sp)
            }
        }
    }
}
