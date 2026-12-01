package com.hhst.youtubelite.ui.about

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.home.presentation.LoadingSpinner
import com.hhst.youtubelite.ui.components.ConstrainedPage
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppIconButton
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.LitubeMark
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.appStateLayer
import com.hhst.youtubelite.ui.design.motionDuration
import com.hhst.youtubelite.ui.design.rememberAppInteractions
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.showMessage
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@Composable
fun AboutScreen(
    label: String,
    version: String,
    onClose: () -> Unit,
    pending: Set<AboutOperation>,
    messages: Map<String, String>,
    onSource: () -> Unit,
    onUpdate: () -> Unit,
    onRelease: () -> Unit,
    onClear: () -> Unit,
    onExport: () -> Unit,
    onSave: () -> Unit = {},
) {
    val context = LocalContext.current
    val haptic = rememberHapticAction()
    val motionScale = LocalMotionScale.current
    var logoTaps by remember { mutableIntStateOf(0) }
    val logoSpin = remember { Animatable(0f) }
    val logoScale = remember { Animatable(1f) }
    val haloPulse = remember { Animatable(0f) }

    LaunchedEffect(logoTaps) {
        if (logoTaps <= 0 || motionScale <= 0f) return@LaunchedEffect
        coroutineScope {
            launch {
                val target = logoSpin.value + 360f
                logoSpin.animateTo(target, spring(dampingRatio = 0.62f, stiffness = 240f))
            }
            launch {
                logoScale.snapTo(0.88f)
                logoScale.animateTo(1.1f, spring(dampingRatio = 0.45f, stiffness = 460f))
                logoScale.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 400f))
            }
            launch {
                haloPulse.snapTo(0.01f)
                haloPulse.animateTo(1f, tween(motionDuration(480, motionScale), easing = FastOutSlowInEasing))
                haloPulse.snapTo(0f)
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(DesignTokens.Background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Row(
            Modifier.fillMaxWidth().height(DesignTokens.TopBarHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIconButton(AppIcon.Back, stringResource(R.string.navigate_back), onClick = onClose)
            AppText(
                stringResource(R.string.about),
                Modifier.padding(end = 16.dp),
                size = 20,
                line = 28,
                weight = FontWeight.Medium,
                maxLines = 1,
            )
        }
        ConstrainedPage(Modifier.weight(1f), maxWidth = 720.dp) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                val badgeInteractions = rememberAppInteractions()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val ringColor = DesignTokens.Ink
                    Box(
                        Modifier
                            .size(56.dp)
                            .drawBehind {
                                val p = haloPulse.value
                                if (p > 0f && p < 1f) {
                                    drawCircle(
                                        color = ringColor.copy(alpha = (1f - p) * 0.28f),
                                        radius = (size.minDimension * 0.5f) * (1f + p * 0.45f),
                                        style = Stroke(width = (2f * (1f - p * 0.5f)).dp.toPx()),
                                    )
                                }
                            }
                            .graphicsLayer {
                                scaleX = logoScale.value
                                scaleY = logoScale.value
                                rotationZ = logoSpin.value
                            }
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                haptic()
                                logoTaps++
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        LitubeMark(Modifier.size(42.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        AppText(label, size = 18, line = 24, weight = FontWeight.Bold, color = DesignTokens.Ink)
                        if (version.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Box(
                                Modifier
                                    .clip(CircleShape)
                                    .appStateLayer(badgeInteractions, 12.dp)
                                    .clickable(
                                        interactionSource = badgeInteractions,
                                        indication = null,
                                        role = Role.Button,
                                    ) {
                                        haptic()
                                        val summary = "$label v$version (Android ${Build.VERSION.RELEASE}, ${Build.MODEL})"
                                        context.getSystemService(ClipboardManager::class.java)
                                            ?.setPrimaryClip(ClipData.newPlainText("version", summary))
                                        context.showMessage(R.string.copied)
                                    }
                                    .padding(vertical = 2.dp),
                            ) {
                                AppText(
                                    "v$version · Android ${Build.VERSION.RELEASE}",
                                    size = 13,
                                    line = 18,
                                    weight = FontWeight.Normal,
                                    color = DesignTokens.Secondary,
                                )
                            }
                        }
                    }
                }

                AboutRow(AppIcon.Globe, stringResource(R.string.about_source), onClick = onSource)
                AboutRow(AppIcon.Refresh, stringResource(R.string.about_check_update),
                    enabled = AboutOperation.CheckUpdate.canStart(pending), pending = AboutOperation.CheckUpdate in pending,
                    tag = "about-check-update", onClick = onUpdate)
                AboutRow(AppIcon.Bookmark, stringResource(R.string.about_releases), onClick = onRelease)

                Box(
                    Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(DesignTokens.Border),
                )

                AboutRow(AppIcon.Delete, stringResource(R.string.about_clear_cache),
                    enabled = AboutOperation.ClearCache.canStart(pending), pending = AboutOperation.ClearCache in pending,
                    tag = "about-clear-cache", onClick = onClear)
                AboutRow(AppIcon.Share, stringResource(R.string.about_export_logs),
                    enabled = AboutOperation.ShareLogs.canStart(pending), pending = AboutOperation.ShareLogs in pending,
                    tag = "about-share-logs", onClick = onExport)
                AboutRow(AppIcon.Download, stringResource(R.string.about_save_logs),
                    enabled = AboutOperation.SaveLogs.canStart(pending), pending = AboutOperation.SaveLogs in pending,
                    tag = "about-save-logs", onClick = onSave)

                AboutOperation.entries.forEach { task ->
                    val message = messages[task.name].orEmpty()
                    AnimatedVisibility(visible = message.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                .fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(DesignTokens.Surface).padding(horizontal = 16.dp, vertical = 12.dp)
                                .testTag("about-result-${task.name}"),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val title = stringResource(when (task) {
                                AboutOperation.CheckUpdate -> R.string.about_check_update
                                AboutOperation.ClearCache -> R.string.about_clear_cache
                                AboutOperation.ShareLogs -> R.string.about_export_logs
                                AboutOperation.SaveLogs -> R.string.about_save_logs
                            })
                            AppText(title, size = 12, line = 16, weight = FontWeight.Medium, color = DesignTokens.Secondary)
                            AppText(message, size = 13, line = 18, color = DesignTokens.Secondary)
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun AboutRow(icon: AppIcon, label: String, enabled: Boolean = true, pending: Boolean = false,
                     tag: String = "", onClick: () -> Unit) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction()
    val working = stringResource(R.string.about_working)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .testTag(tag)
            .semantics { if (pending) stateDescription = working }
            .appStateLayer(interactions, 0.dp)
            .hoverable(interactions, enabled = enabled)
            .clickable(interactionSource = interactions, indication = null, enabled = enabled, role = Role.Button) {
                haptic()
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val alpha = if (enabled) 1f else 0.4f
        AppIcon(icon, Modifier.size(22.dp), color = DesignTokens.Ink.copy(alpha = alpha))
        Spacer(Modifier.width(20.dp))
        AppText(
            label,
            Modifier.weight(1f),
            size = 15,
            line = 22,
            color = DesignTokens.Ink.copy(alpha = alpha),
        )
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (pending) LoadingSpinner() else Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = DesignTokens.Secondary.copy(alpha = alpha),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
