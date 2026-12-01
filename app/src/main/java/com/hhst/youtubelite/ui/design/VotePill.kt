package com.hhst.youtubelite.ui.design

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.watch.domain.VideoRating
import kotlinx.coroutines.launch

/**
 * Unified YouTube / YouTube Music joined Like | Dislike capsule: icon fill + spring pop + subtle expanding ring pulse instead of a split half-box fill.
 */
@Composable
fun VotePill(
    rating: VideoRating,
    onLike: () -> Unit,
    onDislike: () -> Unit,
    modifier: Modifier = Modifier,
    pendingRating: VideoRating? = null,
    likeLabel: String? = null,
    dislikeLabel: String? = null,
    enabled: Boolean = true,
    containerColor: Color = DesignTokens.Surface,
    contentColor: Color = DesignTokens.Ink,
    activeContentColor: Color = contentColor,
    dividerColor: Color = DesignTokens.Border,
    pillHeight: Dp = 36.dp,
    iconSize: Dp = 18.dp,
    likeTestTag: String? = null,
    dislikeTestTag: String? = null,
) {
    val motionScale = LocalMotionScale.current
    val haptic = rememberHapticAction()
    val liked = rating == VideoRating.Like
    val disliked = rating == VideoRating.Dislike

    val likeScale = remember { Animatable(1f) }
    val likeTilt = remember { Animatable(0f) }
    val likeBurst = remember { Animatable(0f) }
    val dislikeScale = remember { Animatable(1f) }
    val dislikeTilt = remember { Animatable(0f) }

    LaunchedEffect(liked) {
        if (liked && motionScale > 0f) {
            launch {
                likeScale.snapTo(1.24f)
                likeScale.animateTo(1f, spring(dampingRatio = 0.52f, stiffness = 520f))
            }
            launch {
                likeTilt.snapTo(-14f)
                likeTilt.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 460f))
            }
            launch {
                likeBurst.snapTo(0.01f)
                likeBurst.animateTo(1f, tween(motionDuration(340, motionScale), easing = FastOutSlowInEasing))
                likeBurst.snapTo(0f)
            }
        } else {
            likeScale.snapTo(1f)
            likeTilt.snapTo(0f)
            likeBurst.snapTo(0f)
        }
    }

    LaunchedEffect(disliked) {
        if (disliked && motionScale > 0f) {
            launch {
                dislikeScale.snapTo(1.20f)
                dislikeScale.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 520f))
            }
            launch {
                dislikeTilt.snapTo(12f)
                dislikeTilt.animateTo(0f, spring(dampingRatio = 0.58f, stiffness = 460f))
            }
        } else {
            dislikeScale.snapTo(1f)
            dislikeTilt.snapTo(0f)
        }
    }

    val likeTint by animateColorAsState(
        targetValue = if (liked) activeContentColor else contentColor.copy(alpha = 0.85f),
        animationSpec = tween(motionDuration(150, motionScale)),
        label = "vote-like-tint",
    )
    val dislikeTint by animateColorAsState(
        targetValue = if (disliked) activeContentColor else contentColor.copy(alpha = 0.85f),
        animationSpec = tween(motionDuration(150, motionScale)),
        label = "vote-dislike-tint",
    )
    val likeDesc = stringResource(R.string.ui_like_this_video)
    val dislikeDesc = stringResource(R.string.ui_dislike_this_video)
    val likeInteractions = rememberAppInteractions()
    val dislikeInteractions = rememberAppInteractions()
    val likePressed by likeInteractions.collectIsPressedAsState()
    val dislikePressed by dislikeInteractions.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if ((likePressed || dislikePressed) && motionScale > 0f) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.56f, stiffness = 560f),
        label = "vote-pill-press-scale",
    )
    val halfRadius = pillHeight / 2

    Box(
        modifier = modifier.heightIn(min = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .heightIn(min = pillHeight)
                .clip(CircleShape)
                .background(containerColor),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .then(if (likeTestTag != null) Modifier.testTag(likeTestTag) else Modifier)
                    .heightIn(min = pillHeight)
                    .clip(RoundedCornerShape(topStart = halfRadius, bottomStart = halfRadius))
                    .appStateLayer(likeInteractions, halfRadius)
                    .hoverable(likeInteractions, enabled = enabled)
                    .toggleable(
                        value = liked,
                        interactionSource = likeInteractions,
                        indication = null,
                        enabled = enabled,
                        role = Role.Checkbox,
                    ) {
                        haptic()
                        onLike()
                    }
                    .semantics {
                        contentDescription = likeDesc
                        selected = liked
                    }
                    .padding(start = 14.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(iconSize)
                        .drawBehind {
                            val p = likeBurst.value
                            if (p > 0f && p < 1f) {
                                val radius = size.minDimension * (0.52f + p * 0.72f)
                                val alpha = (1f - p) * 0.40f
                                drawCircle(
                                    color = activeContentColor.copy(alpha = alpha),
                                    radius = radius,
                                    style = Stroke(width = (2.2f * (1f - p * 0.5f)).dp.toPx()),
                                )
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (pendingRating == VideoRating.Like) {
                        ActionProgress(Modifier.size(iconSize - 2.dp), color = activeContentColor)
                    } else {
                        AppIcon(
                            icon = if (liked) AppIcon.LikeFilled else AppIcon.Like,
                            modifier = Modifier
                                .size(iconSize)
                                .then(if (likeTestTag != null) Modifier.testTag("$likeTestTag-icon") else Modifier)
                                .graphicsLayer {
                                    scaleX = likeScale.value
                                    scaleY = likeScale.value
                                    rotationZ = likeTilt.value
                                },
                            color = likeTint,
                        )
                    }
                }
                if (!likeLabel.isNullOrBlank()) {
                    AnimatedContent(
                        targetState = likeLabel,
                        transitionSpec = {
                            if (motionScale > 0f) {
                                (fadeIn(tween(motionDuration(140, motionScale))) +
                                    slideInVertically(tween(motionDuration(140, motionScale))) { if (liked) it / 3 else -it / 3 })
                                    .togetherWith(
                                        fadeOut(tween(motionDuration(100, motionScale))) +
                                            slideOutVertically(tween(motionDuration(100, motionScale))) { if (liked) -it / 3 else it / 3 },
                                    )
                            } else {
                                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                            }
                        },
                        label = "vote-like-count",
                    ) { countText ->
                        AppText(
                            text = countText,
                            modifier = if (likeTestTag != null) Modifier.testTag("$likeTestTag-count") else Modifier,
                            size = 13,
                            line = 18,
                            weight = if (liked) FontWeight.SemiBold else FontWeight.Medium,
                            color = likeTint,
                            maxLines = 1,
                        )
                    }
                }
            }

            Box(
                Modifier
                    .width(1.dp)
                    .height(pillHeight * 0.52f)
                    .background(dividerColor),
            )

            Row(
                modifier = Modifier
                    .then(if (dislikeTestTag != null) Modifier.testTag(dislikeTestTag) else Modifier)
                    .heightIn(min = pillHeight)
                    .clip(RoundedCornerShape(topEnd = halfRadius, bottomEnd = halfRadius))
                    .appStateLayer(dislikeInteractions, halfRadius)
                    .hoverable(dislikeInteractions, enabled = enabled)
                    .toggleable(
                        value = disliked,
                        interactionSource = dislikeInteractions,
                        indication = null,
                        enabled = enabled,
                        role = Role.Checkbox,
                    ) {
                        haptic()
                        onDislike()
                    }
                    .semantics {
                        contentDescription = dislikeDesc
                        selected = disliked
                    }
                    .padding(start = 12.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (pendingRating == VideoRating.Dislike) {
                    ActionProgress(Modifier.size(iconSize - 2.dp), color = activeContentColor)
                } else {
                    AppIcon(
                        icon = if (disliked) AppIcon.DislikeFilled else AppIcon.Dislike,
                        modifier = Modifier
                            .size(iconSize)
                            .then(if (dislikeTestTag != null) Modifier.testTag("$dislikeTestTag-icon") else Modifier)
                            .graphicsLayer {
                                scaleX = dislikeScale.value
                                scaleY = dislikeScale.value
                                rotationZ = dislikeTilt.value
                            },
                        color = dislikeTint,
                    )
                }
                if (!dislikeLabel.isNullOrBlank()) {
                    AppText(
                        text = dislikeLabel,
                        modifier = if (dislikeTestTag != null) Modifier.testTag("$dislikeTestTag-count") else Modifier,
                        size = 13,
                        line = 18,
                        weight = if (disliked) FontWeight.SemiBold else FontWeight.Medium,
                        color = dislikeTint,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
