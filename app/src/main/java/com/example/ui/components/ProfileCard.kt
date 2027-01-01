package com.example.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.UserProfile
import com.example.ui.theme.*
import com.example.util.BondlyImageCache
import com.example.util.BondlyImageTier
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileCard(
    profile: UserProfile,
    onLike: () -> Unit,
    onPass: () -> Unit,
    onSuperLike: () -> Unit,
    onViewDetails: () -> Unit,
    isProcessing: Boolean = false,
    modifier: Modifier = Modifier
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var photoIndex by remember(profile.userId) { mutableIntStateOf(0) }
    var showFullScreenViewer by remember { mutableStateOf(false) }
    val photos = remember(profile.profilePhotoUrls) {
        profile.profilePhotoUrls.filter { it.isNotBlank() }
    }
    LaunchedEffect(profile.userId, photoIndex, photos) {
        if (photos.size > 1) {
            val nextUrl = photos[(photoIndex + 1) % photos.size]
            BondlyImageCache.preloadThumbnails(
                context = context,
                urls = listOf(nextUrl),
                tier = BondlyImageTier.PROFILE_HERO,
                maxCount = 1
            )
        }
    }
    val isGenuineVerified = remember(profile.verificationStatus, profile.isAdmin) {
        profile.verificationStatus.equals("verified", ignoreCase = true) || profile.isAdmin
    }

    var swipeTriggered by remember(profile.userId) { mutableStateOf(false) }
    var dragOffsetY by remember(profile.userId) { mutableFloatStateOf(0f) }
    val animatedOffsetY by animateFloatAsState(
        targetValue = dragOffsetY,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "card_vertical_offset"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .offset { IntOffset(0, animatedOffsetY.roundToInt()) }
            .pointerInput(profile.userId, isProcessing) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (!isProcessing && !swipeTriggered && dragOffsetY < -200f) {
                            swipeTriggered = true
                            coroutineScope.launch {
                                dragOffsetY = -1200f
                                delay(120)
                                onPass()
                                // Reset offset in case action failed and card stays visible
                                dragOffsetY = 0f
                                swipeTriggered = false
                            }
                        } else {
                            dragOffsetY = 0f
                        }
                    },
                    onDragCancel = {
                        dragOffsetY = 0f
                    },
                    onVerticalDrag = { change, dragAmount ->
                        if (isProcessing || swipeTriggered) return@detectVerticalDragGestures
                        change.consume()
                        if (dragAmount < 0 || dragOffsetY < 0) {
                            dragOffsetY = (dragOffsetY + dragAmount).coerceAtMost(0f)
                        }
                    }
                )
            }
    ) {
        Card(
            modifier = Modifier
                .fillMaxSize()
                .testTag("profile_card_${profile.userId}"),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = palette.card),
            border = BorderStroke(1.dp, palette.border),
            elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 2.dp else 6.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // PHOTO HERO — expands naturally to utilize available vertical space
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .heightIn(min = 220.dp)
                        .clickable {
                            if (photos.size > 1) {
                                photoIndex = (photoIndex + 1) % photos.size
                            } else {
                                onViewDetails()
                            }
                        }
                ) {
                    if (photos.isNotEmpty()) {
                        BondlyNetworkImage(
                            model = photos.getOrElse(photoIndex) { photos[0] },
                            contentDescription = profile.displayName,
                            tier = BondlyImageTier.PROFILE_HERO,
                            contentScale = ContentScale.Crop,
                            showRetryOnError = true,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(palette.cardElevated),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Person,
                                contentDescription = profile.displayName,
                                tint = palette.textMuted,
                                modifier = Modifier.size(72.dp)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(CardOverlayGradient)
                    )

                    // Top Photo Progress Bars
                    if (photos.size > 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            for (i in photos.indices) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(3.5.dp)
                                        .clip(CircleShape)
                                        .background(if (i == photoIndex) TextWhite else TextWhite.copy(alpha = 0.35f))
                                )
                            }
                        }
                    }

                    // Level Badge & Member ID Top Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = if (photos.size > 1) 24.dp else 14.dp, start = 16.dp, end = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LevelBadge(level = profile.userLevel, isAdmin = profile.isAdmin)

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (profile.effectiveMemberId.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0x990C0B13),
                                    border = BorderStroke(1.dp, TextWhite.copy(alpha = 0.22f))
                                ) {
                                    Text(
                                        text = profile.effectiveMemberId,
                                        color = TextWhite,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            if (photos.isNotEmpty()) {
                                IconButton(
                                    onClick = { showFullScreenViewer = true },
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Color(0x990C0B13))
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Fullscreen,
                                        contentDescription = "View Fullscreen",
                                        tint = TextWhite,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Swipe Up Pass Hint
                    if (dragOffsetY < -60f) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xCC0C0B13),
                            border = BorderStroke(1.5.dp, ErrorRed),
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(16.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(22.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("SWIPE UP TO PASS", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = ErrorRed)
                            }
                        }
                    }

                    // Bottom Identity Overlay
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(18.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (profile.age > 0) "${profile.displayName}, ${profile.age}" else profile.displayName,
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = TextWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (isGenuineVerified) {
                                Spacer(modifier = Modifier.width(8.dp))
                                VerifiedBadge()
                            }
                        }

                        if (profile.city.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.LocationOn, contentDescription = null, tint = BondlyRose, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "${profile.city}${if (profile.state.isNotEmpty()) ", ${profile.state}" else ""}",
                                    color = TextWhite.copy(alpha = 0.88f),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }

                // BIO, INTERESTS & ACTION BAR
                Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
                    if (profile.bio.isNotBlank()) {
                        Text(
                            text = profile.bio,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    if (profile.interests.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            profile.interests.take(5).forEach { interest ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = palette.cardElevated,
                                    border = BorderStroke(1.dp, palette.border)
                                ) {
                                    Text(
                                        text = interest,
                                        color = palette.textPrimary,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }

                    // Action Buttons (all >= 48dp touch targets)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { if (!isProcessing) onPass() },
                            enabled = !isProcessing,
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(palette.cardElevated)
                                .border(1.dp, palette.border, CircleShape)
                                .testTag("pass_button")
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Pass", tint = ErrorRed, modifier = Modifier.size(26.dp))
                        }

                        IconButton(
                            onClick = { if (!isProcessing) onSuperLike() },
                            enabled = !isProcessing,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(palette.cardElevated)
                                .border(1.dp, palette.border, CircleShape)
                                .testTag("superlike_button")
                        ) {
                            Icon(Icons.Default.Star, contentDescription = "Super Like", tint = SuperLikeBlue, modifier = Modifier.size(22.dp))
                        }

                        IconButton(
                            onClick = { if (!isProcessing) onViewDetails() },
                            enabled = !isProcessing,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(palette.cardElevated)
                                .border(1.dp, palette.border, CircleShape)
                                .testTag("details_button")
                        ) {
                            Icon(Icons.Default.Info, contentDescription = "Profile Details", tint = BondlyGold, modifier = Modifier.size(22.dp))
                        }

                        IconButton(
                            onClick = { if (!isProcessing) onLike() },
                            enabled = !isProcessing,
                            modifier = Modifier
                                .size(58.dp)
                                .clip(CircleShape)
                                .background(BondlyGradient)
                                .testTag("like_button")
                        ) {
                            if (isProcessing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    color = TextWhite,
                                    strokeWidth = 2.5.dp
                                )
                            } else {
                                Icon(Icons.Default.Favorite, contentDescription = "Match", tint = TextWhite, modifier = Modifier.size(28.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFullScreenViewer && photos.isNotEmpty()) {
        FullScreenImageViewer(
            photoUrls = photos,
            initialIndex = photoIndex,
            onDismiss = { showFullScreenViewer = false }
        )
    }
}
