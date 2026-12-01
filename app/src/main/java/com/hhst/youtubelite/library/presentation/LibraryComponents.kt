package com.hhst.youtubelite.library.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.dearrow.VideoArtwork
import com.hhst.youtubelite.dearrow.rememberDeArrowTitle
import com.hhst.youtubelite.home.presentation.PillButton
import com.hhst.youtubelite.library.domain.*
import com.hhst.youtubelite.playlist.domain.PlaylistSummary
import com.hhst.youtubelite.ui.design.*
import com.hhst.youtubelite.ui.design.Artwork
import com.hhst.youtubelite.ui.design.labelResource

@Composable
internal fun LibraryArtwork(asset: String, modifier: Modifier = Modifier) {
    Artwork(asset, modifier)
}

@Composable
internal fun LibraryMessageCard(title: String, message: String, tag: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag(tag).padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Column(Modifier.widthIn(max = 392.dp).fillMaxWidth().messageCardShadow()
            .background(DesignTokens.Background, RoundedCornerShape(12.dp))
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            AppText(libraryMessageText(title), size = 24, line = 32, weight = FontWeight.Black, align = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            AppText(libraryMessageText(message), size = 14, line = 20, color = DesignTokens.Secondary, align = TextAlign.Center)
            if (action != null) {
                Spacer(Modifier.height(20.dp))
                action()
                Spacer(Modifier.height(12.dp))
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
internal fun YouSkeleton(tag: String = "you-skeleton") {
    val brush = rememberShimmerBrush()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .testTag(tag).clearAndSetSemantics {}.padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SkeletonCircle(40.dp, brush)
            SkeletonBox(Modifier.width(164.dp).height(32.dp), SkeletonRadius.TITLE, brush)
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            repeat(6) {
                SkeletonBox(Modifier.fillMaxWidth().height(36.dp), SkeletonRadius.TITLE, brush)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SkeletonBox(Modifier.width(96.dp).height(18.dp), SkeletonRadius.TITLE, brush)
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(2) {
                    Column(Modifier.width(175.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SkeletonBox(Modifier.fillMaxWidth().aspectRatio(16f / 9f), radiusDp = 8, brush = brush)
                        SkeletonBox(Modifier.fillMaxWidth(.82f).height(24.dp), SkeletonRadius.SUBTITLE, brush)
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SkeletonBox(Modifier.width(108.dp).height(18.dp), SkeletonRadius.TITLE, brush)
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(2) {
                    Column(Modifier.width(160.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SkeletonBox(Modifier.fillMaxWidth().aspectRatio(16f / 9f), SkeletonRadius.CARD, brush)
                        SkeletonBox(Modifier.fillMaxWidth(.82f).height(24.dp), SkeletonRadius.SUBTITLE, brush)
                    }
                }
            }
        }
    }
}

@Composable
internal fun HistorySkeleton(tag: String = "history-skeleton") {
    val brush = rememberShimmerBrush()
    Column(
        Modifier.fillMaxSize().testTag(tag).clearAndSetSemantics {}.padding(top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SkeletonBox(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp).width(96.dp).height(20.dp), SkeletonRadius.TITLE, brush)
        repeat(6) {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 48.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                SkeletonBox(Modifier.size(width = 160.dp, height = 90.dp), SkeletonRadius.CARD, brush)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SkeletonTextLine(0.95f, 14.dp, SkeletonRadius.TITLE, brush)
                    SkeletonTextLine(0.74f, 14.dp, SkeletonRadius.TITLE, brush)
                    SkeletonTextLine(0.55f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                }
            }
        }
    }
}

@Composable
internal fun PlaylistsCollectionSkeleton(tag: String = "playlists-skeleton") {
    val brush = rememberShimmerBrush()
    Column(
        Modifier.fillMaxSize().testTag(tag).clearAndSetSemantics {}.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(6) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SkeletonBox(Modifier.size(width = 120.dp, height = 68.dp), SkeletonRadius.CARD, brush)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SkeletonTextLine(0.84f, 15.dp, SkeletonRadius.SUBTITLE, brush)
                    SkeletonTextLine(0.52f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                }
            }
        }
    }
}

@Composable
internal fun SubscriptionsSkeleton(tag: String = "subscriptions-skeleton", width: Float = 400f) {
    val brush = rememberShimmerBrush()
    val columns = when {
        width >= 900f -> 3
        width >= 600f -> 2
        else -> 1
    }
    Column(
        Modifier.fillMaxSize().testTag(tag).clearAndSetSemantics {}
            .padding(horizontal = if (columns > 1) 16.dp else 0.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        val rows = if (columns > 1) 2 else 3
        repeat(rows) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.GridGap),
            ) {
                repeat(columns) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SkeletonBox(
                            Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                            radiusDp = if (columns == 1 && width < 528f) 0 else SkeletonRadius.CARD,
                            brush = brush,
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = if (columns == 1) 12.dp else 0.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            SkeletonCircle(36.dp, brush)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SkeletonTextLine(0.92f, 14.dp, SkeletonRadius.TITLE, brush)
                                SkeletonTextLine(0.70f, 14.dp, SkeletonRadius.TITLE, brush)
                                SkeletonTextLine(0.55f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryError(tag: String, onRetry: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag(tag).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        AppText(stringResource(R.string.ui_something_went_wrong), size = 20, line = 28, weight = FontWeight.Bold)
        AppText(stringResource(R.string.ui_please_try_again), Modifier.padding(top = 8.dp, bottom = 20.dp), color = DesignTokens.Secondary)
        PillButton(stringResource(R.string.retry), onRetry)
    }
}

@Composable
internal fun LibraryRowItem(row: LibraryRow, icon: AppIcon, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp).clickable(role = Role.Button, onClick = onOpen)
        .testTag("library-row-${row.name}").padding(start = 16.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        AppIcon(icon)
        Spacer(Modifier.width(24.dp))
        AppText(stringResource(row.labelResource), size = 14, line = 22)
    }
}

@Composable
internal fun HistoryCard(entry: HistoryEntry, compact: Boolean, onOpen: () -> Unit, onMenu: () -> Unit) {
    val displayTitle = rememberDeArrowTitle(entry.videoId, entry.title)
    val policy by KeywordFilters.state.collectAsState()
    if (policy.rules.blocks(displayTitle)) return
    Row(Modifier.fillMaxWidth().heightIn(min = 90.dp).testTag("history-item-${entry.id}")) {
        Box(Modifier.padding(start = 12.dp).width(160.dp).height(90.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onOpen)
            .semanticsLabel("${entry.title}, ${entry.duration}")) {
            VideoArtwork(entry.videoId, entry.artwork, Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.BottomEnd).padding(5.dp)
                .background(if (entry.duration == "LIVE") DesignTokens.Red else Color.Black.copy(alpha = 0.75f), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp)) {
                AppText(entry.duration, size = 12, line = 18, weight = FontWeight.Medium, color = Color.White)
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Column(Modifier.padding(start = 8.dp, end = 48.dp)
                .clickable(role = Role.Button, onClick = onOpen)) {
                AppText(displayTitle, size = 14, exactLineHeight = 17.5.sp, maxLines = if (compact) 3 else 1)
                AppText(entry.author, size = 12, line = 15, color = DesignTokens.Secondary, maxLines = 1)
                if (entry.views.isNotEmpty()) {
                    AppText(entry.views, size = 12, line = 15, color = DesignTokens.Secondary, maxLines = 1)
                }
            }
            AppIconButton(AppIcon.More, stringResource(R.string.a11y_more_actions_for, entry.title),
                modifier = Modifier.align(Alignment.TopEnd), diameter = 48.dp) { onMenu() }
        }
    }
}

private fun Modifier.semanticsLabel(label: String) = this.then(Modifier.semantics { contentDescription = label })

/** Card width mirrors the shorts shelf so library shelves stay aligned. */
@Composable
internal fun PlaylistShelf(playlists: List<PlaylistSummary>, onOpen: (String) -> Unit) {
    LazyRow(Modifier.fillMaxWidth().testTag("library-playlists-shelf"),
        horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
        items(playlists, key = { it.id }) { playlist ->
            Column(Modifier.width(160.dp).testTag("library-playlist-${playlist.id}")
                .clickable(role = Role.Button) { onOpen(playlist.id) }) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(12.dp))) {
                    LibraryArtwork(playlist.artwork, Modifier.fillMaxSize())
                    Row(Modifier.align(Alignment.BottomEnd).padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(AppIcon.Playlist, Modifier.size(12.dp), color = Color.White)
                        Spacer(Modifier.width(4.dp))
                        AppText(playlist.videoCount?.let { contentNumber(it.toLong()) } ?: playlist.countLabel().orEmpty(), size = 12, line = 18, color = Color.White, maxLines = 1)
                    }
                }
                AppText(playlist.titleLabel(), Modifier.padding(top = 6.dp), size = 14, line = 20, weight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun HistoryShelf(entries: List<HistoryEntry>, onOpen: (String) -> Unit) {
    val policy by KeywordFilters.state.collectAsState()
    LazyRow(Modifier.fillMaxWidth().testTag("library-history-shelf"),
        horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
        items(entries, key = { it.id }) { entry ->
            val displayTitle = rememberDeArrowTitle(entry.videoId, entry.title)
            if (policy.rules.blocks(displayTitle)) return@items
            Column(Modifier.width(175.dp).testTag("library-history-${entry.id}")
                .clickable(role = Role.Button) { onOpen(entry.videoId) }) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(8.dp))) {
                    VideoArtwork(entry.videoId, entry.artwork, Modifier.fillMaxSize())
                    entry.progress?.let { progress ->
                        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.Black.copy(alpha = 0.5f))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(DesignTokens.Red))
                        }
                    }
                }
                AppText(displayTitle, Modifier.padding(top = 6.dp), size = 14, line = 20, maxLines = 2)
            }
        }
    }
}

@Composable
private fun libraryMessageText(text: String): String = when (text) {
    "Don't miss new videos" -> stringResource(R.string.ui_don_t_miss_new_videos)
    "Sign in to see updates from your favorite YouTube channels" -> stringResource(R.string.ui_sign_in_to_see_updates_from_your_favorite_youtube_channels)
    "Keep track of what you watch" -> stringResource(R.string.ui_keep_track_of_what_you_watch)
    "Watch and like videos to see your history here." -> stringResource(R.string.ui_watch_and_like_videos_to_see_your_history_here)
    "Keep your favorite videos together" -> stringResource(R.string.ui_keep_your_favorite_videos_together)
    "Sign in to create and manage playlists." -> stringResource(R.string.ui_sign_in_to_create_and_manage_playlists)
    "No videos" -> stringResource(R.string.ui_no_videos)
    "Videos you watch will show up here." -> stringResource(R.string.ui_videos_you_watch_will_show_up_here)
    "No playlists" -> stringResource(R.string.ui_no_playlists)
    "Playlists you create will show up here." -> stringResource(R.string.ui_playlists_you_create_will_show_up_here)
    else -> text
}
