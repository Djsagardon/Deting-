package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import com.example.ui.theme.BondlyTheme
import com.example.util.BondlyImageCache
import com.example.util.BondlyImageTier

/**
 * Lightweight animated shimmer placeholder aligned with Bondly light & dark themes.
 */
@Composable
fun BondlyShimmerBox(
    modifier: Modifier = Modifier
) {
    val baseColor = BondlyTheme.colors.shimmerBase
    val highlightColor = BondlyTheme.colors.border.copy(alpha = if (BondlyTheme.colors.isDark) 0.55f else 0.72f)
    val transition = rememberInfiniteTransition(label = "bondly_shimmer")
    val translate by transition.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "bondly_shimmer_translate"
    )

    val brush = Brush.linearGradient(
        colors = listOf(baseColor, highlightColor, baseColor),
        start = Offset(translate, 0f),
        end = Offset(translate + 320f, 320f)
    )

    Box(
        modifier = modifier
            .background(brush)
            .testTag("image_shimmer_placeholder")
    )
}

/**
 * Standardized cached image loader for Bondly profile photos, avatars, thumbnails, and chat images.
 *
 * Features:
 * - Reuses memoized Coil [coil.request.ImageRequest] across recompositions
 * - Applies tier-specific downsampling + RGB_565 decoding for thumbnails and avatars
 * - Displays an animated shimmer placeholder while loading (no blank areas)
 * - Displays a clean fallback icon or optional Retry button on error
 * - Automatically cancels offscreen requests when leaving composition
 */
@Composable
fun BondlyNetworkImage(
    model: String?,
    contentDescription: String?,
    tier: BondlyImageTier,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    showRetryOnError: Boolean = false,
    allowCrossfade: Boolean = true,
    fallbackContent: (@Composable () -> Unit)? = null
) {
    val trimmedModel = model?.trim().orEmpty()
    if (trimmedModel.isEmpty()) {
        Box(
            modifier = modifier.background(BondlyTheme.colors.cardElevated),
            contentAlignment = Alignment.Center
        ) {
            if (fallbackContent != null) {
                fallbackContent()
            } else {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = contentDescription,
                    tint = BondlyTheme.colors.textMuted,
                    modifier = Modifier.size(if (tier == BondlyImageTier.AVATAR_SMALL) 22.dp else 44.dp)
                )
            }
        }
        return
    }

    val context = LocalContext.current
    var retryCount by remember(trimmedModel) { mutableIntStateOf(0) }
    val request = remember(context, trimmedModel, tier, retryCount, allowCrossfade) {
        BondlyImageCache.buildRequest(
            context = context,
            model = trimmedModel,
            tier = tier,
            cacheVersion = retryCount,
            allowCrossfade = allowCrossfade
        )
    }

    SubcomposeAsyncImage(
        model = request,
        contentDescription = contentDescription,
        contentScale = contentScale,
        alignment = alignment,
        modifier = modifier,
        loading = {
            BondlyShimmerBox(modifier = Modifier.fillMaxSize())
        },
        error = {
            if (fallbackContent != null && !showRetryOnError) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(BondlyTheme.colors.cardElevated),
                    contentAlignment = Alignment.Center
                ) {
                    fallbackContent()
                }
            } else {
                BondlyImageErrorPlaceholder(
                    contentDescription = contentDescription,
                    compact = tier == BondlyImageTier.AVATAR_SMALL,
                    showRetry = showRetryOnError,
                    onRetry = { retryCount++ }
                )
            }
        }
    )
}

@Composable
private fun BondlyImageErrorPlaceholder(
    contentDescription: String?,
    compact: Boolean,
    showRetry: Boolean,
    onRetry: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BondlyTheme.colors.cardElevated),
        contentAlignment = Alignment.Center
    ) {
        if (compact) {
            Icon(
                imageVector = Icons.Default.Person,
                contentDescription = contentDescription,
                tint = BondlyTheme.colors.textMuted,
                modifier = Modifier.size(20.dp)
            )
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.BrokenImage,
                    contentDescription = contentDescription,
                    tint = BondlyTheme.colors.textMuted,
                    modifier = Modifier.size(30.dp)
                )
                if (showRetry) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = BondlyTheme.colors.surface.copy(alpha = 0.92f),
                        modifier = Modifier
                            .clickable(onClick = onRetry)
                            .testTag("image_retry_button")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Retry loading image",
                                tint = BondlyTheme.colors.brandPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Retry",
                                color = BondlyTheme.colors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}
