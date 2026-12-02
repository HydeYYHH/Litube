package com.hhst.youtubelite.ui.design

import android.graphics.Bitmap

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import java.util.EnumMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.unit.Density
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.ui.components.VerifiedAccountAvatar
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.AppStyle
import com.hhst.youtubelite.ui.theme.AppTheme as ThemeAppTheme
import kotlin.math.ceil

object DesignTokens {
    val Background: Color @Composable get() = LocalAppColors.current.background
    val Panel: Color @Composable get() = AppStyle.Panel
    val Ink: Color @Composable get() = LocalAppColors.current.ink
    val Secondary: Color @Composable get() = LocalAppColors.current.secondary
    /** Grey inset containers (chips, fields, cards); use [Panel] for an overlay's body. */
    val Surface: Color @Composable get() = LocalAppColors.current.surface
    val Ghost: Color @Composable get() = LocalAppColors.current.ghost
    val Border: Color @Composable get() = LocalAppColors.current.border
    val NavigationDivider: Color @Composable get() = LocalAppColors.current.navigationDivider
    val Scrim: Color @Composable get() = LocalAppColors.current.scrim
    val MenuScrim: Color @Composable get() = LocalAppColors.current.menuScrim
    val StateLayer: Color @Composable get() = LocalAppColors.current.stateLayer
    val Red: Color @Composable get() = LocalAppColors.current.red
    val Link: Color @Composable get() = LocalAppColors.current.link
    val Font = FontFamily(
        Font(R.font.roboto_regular, FontWeight.Normal), Font(R.font.roboto_medium, FontWeight.Medium),
        Font(R.font.roboto_bold, FontWeight.Bold),
        Font(R.font.roboto_bold, FontWeight.Black),
    )
    val TopBarHeight = 48.dp
    val BottomBarHeight = 56.dp
    val GridGap = 16.dp
    @Composable
    fun text(size: Int = 14, line: Int = 20, weight: FontWeight = FontWeight.Normal, color: Color = Ink) = TextStyle(
        color = color, fontFamily = Font, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )
}

/** The one theme entry: follows the appearance setting and shares the color palette. */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val darkTheme = AppAppearance.dark ?: isSystemInDarkTheme()
    val context = LocalContext.current
    // Re-read on every resume: the system animator scale may change while the process lives.
    val motion = remember { mutableStateOf(readMotionScale(context.contentResolver)) }
    LifecycleResumeEffect(Unit) {
        motion.value = readMotionScale(context.contentResolver)
        onPauseOrDispose { }
    }
    CompositionLocalProvider(LocalMotionScale provides motion.value, LocalHideShorts provides rememberHideShorts()) {
        ThemeAppTheme(darkTheme = darkTheme) { NavigationScrollScope { content() } }
    }
}

fun ComponentActivity.setAppContent(drawBackground: Boolean = true, content: @Composable () -> Unit) {
    val verifiedAvatar = !ContentRepositories.fixtures(intent)
    setContent {
        AppTheme {
            VerifiedAccountAvatar(verifiedAvatar) {
                Box(Modifier.fillMaxSize().then(if (drawBackground) Modifier.background(DesignTokens.Background) else Modifier)) { content() }
            }
        }
    }
}

/** Draws the message card shadow without platform elevation. */
fun Modifier.messageCardShadow() = drawWithCache {
    // Convert the Gaussian standard deviation to BlurMaskFilter's radius.
    val sigma = 8.dp.toPx()
    val blur = ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0f)
    val padding = ceil(blur * 2).toInt()
    val bitmap = Bitmap.createBitmap(ceil(size.width).toInt() + 2 * padding,
        ceil(size.height).toInt() + 2 * padding, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33000000
        maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
    }
    val left = padding.toFloat()
    val top = padding + 4.dp.toPx()
    Canvas(bitmap).drawRoundRect(left, top, left + size.width, top + size.height, 12.dp.toPx(), 12.dp.toPx(), paint)
    val shadow = bitmap.asImageBitmap()
    onDrawBehind { drawImage(shadow, topLeft = Offset(-left, -left)) }
}

@Composable
fun AppText(
    text: String, modifier: Modifier = Modifier, size: Int = 14, line: Int = 20,
    weight: FontWeight = FontWeight.Normal, color: Color = DesignTokens.Ink,
    maxLines: Int = Int.MAX_VALUE, align: TextAlign? = null,
    exactLineHeight: TextUnit? = null,
) {
    BasicText(text, modifier, style = DesignTokens.text(size, line, weight, color).copy(textAlign = align ?: TextAlign.Start,
        lineHeight = exactLineHeight ?: line.sp),
        maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
fun ShortsLogo(modifier: Modifier = Modifier) {
    Box(modifier.size(24.dp)) {
        AppIcon(AppIcon.ShortsBody, color = DesignTokens.Red)
        AppIcon(AppIcon.ShortsPlay, color = Color.White)
    }
}

/** Localized content description for plain tap targets; keeps a11y labels out of code strings. */
@Composable
fun Modifier.appDescription(@StringRes id: Int, vararg args: Any): Modifier {
    val description = stringResource(id, *args)
    return semantics { contentDescription = description }
}

@Composable
fun Modifier.appPaneTitle(@StringRes id: Int, vararg args: Any): Modifier {
    val title = stringResource(id, *args)
    return semantics { paneTitle = title }
}

private val iconPathCache = EnumMap<AppIcon, List<Path>>(AppIcon::class.java)

private fun cachedIconPaths(icon: AppIcon): List<Path> = synchronized(iconPathCache) {
    iconPathCache.getOrPut(icon) {
        icon.paths.map { raw ->
            val path = PathParser().parsePathString(raw).toPath().asAndroidPath()
            if (icon.sourceUnit != 24f) {
                val matrix = Matrix()
                matrix.postScale(24f / icon.sourceUnit, 24f / icon.sourceUnit)
                matrix.postTranslate(0f, -icon.sourceTop * 24f / icon.sourceUnit)
                path.transform(matrix)
            }
            path.asComposePath()
        }
    }
}

@Composable
fun AppIcon(icon: AppIcon, modifier: Modifier = Modifier, color: Color = DesignTokens.Ink) {
    val paths = remember(icon) { cachedIconPaths(icon) }
    val mirrored = icon.mirrorsInRtl && LocalLayoutDirection.current == LayoutDirection.Rtl
    val drawStyle = remember(icon.strokeWidth) {
        if (icon.strokeWidth > 0f) Stroke(width = icon.strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        else Fill
    }
    Spacer(modifier.size(24.dp).drawBehind {
        val sx = size.width / 24f
        val sy = size.height / 24f
        withTransform({
            if (mirrored) scale(scaleX = -1f, scaleY = 1f)
            scale(scaleX = sx, scaleY = sy, pivot = Offset.Zero)
        }) {
            paths.forEach { path -> drawPath(path = path, color = color, style = drawStyle) }
        }
    })
}

@Composable
fun AppIconButton(
    icon: AppIcon, description: String, modifier: Modifier = Modifier,
    diameter: Dp = 48.dp, background: Color = Color.Transparent, color: Color = DesignTokens.Ink,
    enabled: Boolean = true, pending: Boolean = false, onClick: () -> Unit,
) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction()
    Box(modifier.size(diameter).clip(CircleShape)
        .then(if (background != Color.Transparent) Modifier.background(background) else Modifier)
        .appStateLayer(interactions, diameter / 2)
        .hoverable(interactions, enabled = enabled)
        .clickable(interactionSource = interactions, indication = null, enabled = enabled, role = Role.Button, onClick = { haptic(); onClick() })
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        if (pending) ActionProgress(color = color)
        else AppIcon(icon, color = if (enabled) color else color.copy(alpha = 0.4f))
    }
}

@Composable
fun LitubeMark(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.ic_litube_mark), contentDescription = stringResource(R.string.a11y_litube), modifier = modifier)
}

@Composable
fun LitubeBrand(modifier: Modifier = Modifier) {
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        LitubeMark(Modifier.size(28.dp))
        Spacer(Modifier.width(3.dp))
        AppText(stringResource(R.string.app_name), size = 22, line = 28, weight = FontWeight.Black)
    }
    }
}
