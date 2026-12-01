package com.hhst.youtubelite.home.presentation

import androidx.compose.foundation.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.player.engine.PlaybackApi
import org.koin.core.context.GlobalContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.dearrow.VideoArtwork
import com.hhst.youtubelite.dearrow.rememberDeArrowTitle
import com.hhst.youtubelite.home.domain.*
import com.hhst.youtubelite.playlist.presentation.PlaylistCover
import com.hhst.youtubelite.post.domain.PostDetailAction
import com.hhst.youtubelite.post.domain.PostIdentity
import com.hhst.youtubelite.post.presentation.PostCardInteractions
import com.hhst.youtubelite.ui.design.*
import com.hhst.youtubelite.ui.design.Artwork
import com.hhst.youtubelite.watch.domain.VideoRating
import com.hhst.youtubelite.watch.domain.WatchProvisionalStore
import com.hhst.youtubelite.watch.domain.toProvisional
import com.hhst.youtubelite.data.media.ContentRepositories

@Composable
internal fun FeedCard(item: FeedItem, compact: Boolean, windowWidth: Float, live: Boolean = false, onAction: (HomeAction) -> Unit,
    postInteractions: PostCardInteractions? = null, onFiltered: (String) -> Unit = {}) {
    when (item) {
        is FeedItem.Video -> VideoCard(item, compact, onAction, onFiltered)
        is FeedItem.Mix -> MixCard(item, compact, live, onAction, onFiltered)
        is FeedItem.Playlist -> {
            val playlist = item.summary
            val open = { onAction(HomeAction.Navigate(HomeNavigationRequest.Playlist(playlist.id))) }
            Column(Modifier.padding(horizontal = if (compact) 12.dp else 0.dp).testTag("feed-item-${item.id}")) {
                PlaylistCover(
                    playlist, Modifier.fillMaxWidth().aspectRatio(16f / 9f), open)
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).padding(top = 8.dp)) {
                    AppText(playlist.titleLabel(), size = 16, line = 22, weight = FontWeight.Medium, maxLines = 2)
                    if (playlist.ownerLabel().isNotBlank()) AppText(playlist.ownerLabel(),
                        Modifier.padding(top = 2.dp), size = 12, line = 18, color = DesignTokens.Secondary, maxLines = 1)
                }
            }
        }
        is FeedItem.Shorts -> ShortsShelf(item, windowWidth, live, onAction, onFiltered)
        is FeedItem.Post -> Box(
            if (compact) Modifier.fillMaxWidth()
            else Modifier.layout { measurable, constraints ->
                val extra = 32.dp.roundToPx()
                val bounded = constraints.hasBoundedWidth
                val targetW = if (bounded) constraints.maxWidth + extra else constraints.maxWidth
                val placeable = measurable.measure(
                    if (bounded) constraints.copy(minWidth = targetW, maxWidth = targetW) else constraints
                )
                val layoutW = if (bounded) constraints.maxWidth else placeable.width
                layout(layoutW, placeable.height) {
                    placeable.placeRelative((layoutW - placeable.width) / 2, 0)
                }
            },
        ) { PostCard(item, live, onAction, postInteractions) }
    }
}

@Composable
private fun Avatar(asset: String, author: String, channelId: String, onAction: (HomeAction) -> Unit, size: Dp = 36.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).clickable(role = Role.Button) {
        onAction(HomeAction.Navigate(HomeNavigationRequest.Channel(channelId)))
    }.testTag("channel-$channelId").semanticsLabel(stringResource(R.string.a11y_go_to_channel , author))) {
        Artwork(asset, Modifier.fillMaxSize())
    }
}

private fun Modifier.semanticsLabel(label: String) = this.then(Modifier.semantics { contentDescription = label })

@Composable
private fun VideoCard(item: FeedItem.Video, compact: Boolean, onAction: (HomeAction) -> Unit,
    onFiltered: (String) -> Unit) {
    val displayTitle = rememberDeArrowTitle(item.id, item.title)
    val badge = if (item.live) stringResource(R.string.player_live) else item.duration
    val policy by KeywordFilters.state.collectAsState()
    if (policy.rules.blocks(displayTitle)) {
        LaunchedEffect(item.id, displayTitle, onFiltered) { onFiltered(item.id) }
        return
    }
    val openWatch = {
        WatchProvisionalStore.put(item.toProvisional())
        onAction(HomeAction.Navigate(HomeNavigationRequest.Watch(item.id)))
    }
    Column(Modifier.testTag("feed-item-${item.id}").pointerInput(item.id) {
        awaitPointerEventScope {
            while (true) {
                awaitFirstDown(requireUnconsumed = false)
                GlobalContext.getOrNull()?.let { koin ->
                    if (koin.getOrNull<ExtensionManager>()?.isEnabled(PreferenceKeys.DATA_SAVER) != true) {
                        koin.getOrNull<PlaybackApi>()?.preparePlayback(item.id)
                        koin.getOrNull<ContentRepositories>()?.prefetchWatch(item.id)
                    }
                }
            }
        }
    }) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(if (compact) 0.dp else 12.dp))
            .clickable(role = Role.Button) { openWatch() }
            .semanticsLabel(if (badge.isBlank()) item.title else stringResource(R.string.a11y_title_duration, item.title, badge))) {
            VideoArtwork(item.id, item.artwork, Modifier.fillMaxSize())
            if (badge.isNotBlank()) {
                Box(Modifier.align(Alignment.BottomEnd).padding(8.dp).background(if (item.live) DesignTokens.Red else Color.Black.copy(alpha = 0.75f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)) {
                    AppText(badge, size = 12, line = 16, weight = FontWeight.Medium, color = Color.White)
                }
            }
            item.progress?.let { progress ->
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.Black.copy(alpha = 0.5f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(DesignTokens.Red))
                }
            }
        }
        Row(Modifier.padding(start = if (compact) 12.dp else 0.dp, top = 8.dp), verticalAlignment = Alignment.Top) {
            Avatar(item.avatar.orEmpty(), item.author, item.channelId, onAction, size = 36.dp)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                Column(Modifier.padding(end = if (compact) 12.dp else 0.dp).clickable(role = Role.Button) { openWatch() }) {
                    AppText(displayTitle, Modifier.padding(end = 24.dp), size = 16, line = 22, weight = FontWeight.Medium, maxLines = 2)
                    AppText(listOf(item.author, item.metadata).filter(String::isNotBlank).joinToString(" · "), Modifier.padding(top = 2.dp), size = 12, line = 18, color = DesignTokens.Secondary, maxLines = 1)
                }
                // Sampled menu anchors: phone right inset 2px, grid +10px overhang, top -6px.
                AppIconButton(AppIcon.More, stringResource(R.string.a11y_more_actions_for, item.title),
                    modifier = Modifier.align(Alignment.TopEnd).offset(x = if (compact) (-2).dp else 10.dp, y = (-6).dp),
                    diameter = 40.dp) { onAction(HomeAction.OpenMenu(item.id)) }
            }
        }
    }
}

@Composable
private fun MixCard(item: FeedItem.Mix, compact: Boolean, live: Boolean, onAction: (HomeAction) -> Unit,
    onFiltered: (String) -> Unit) {
    val displayTitle = rememberDeArrowTitle(item.id, item.title)
    val policy by KeywordFilters.state.collectAsState()
    if (policy.rules.blocks(displayTitle)) {
        LaunchedEffect(item.id, displayTitle, onFiltered) { onFiltered(item.id) }
        return
    }
    Column(Modifier.testTag("feed-item-${item.id}")) {
        Box(Modifier.padding(horizontal = if (compact) 12.dp else 0.dp).padding(top = if (compact) 10.dp else 0.dp).fillMaxWidth().offset(y = if (compact) 0.dp else (-2).dp)) {
            if (compact) Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth().aspectRatio(16f / 9).offset(y = (-8).dp).background(Color(item.palette.stackColor).copy(alpha = 0.5f), RoundedCornerShape(12.dp)))
            Box(Modifier.padding(horizontal = 8.dp).fillMaxWidth().aspectRatio(16f / 9).offset(y = (-5).dp).background(Color(item.palette.stackColor), RoundedCornerShape(12.dp)))
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button) {
                    WatchProvisionalStore.put(item.toProvisional())
                    onAction(HomeAction.Navigate(HomeNavigationRequest.Watch(item.id)))
                }.semanticsLabel(item.title)) {
                VideoArtwork(item.id, item.artwork, Modifier.fillMaxSize())
                Row(Modifier.align(Alignment.BottomEnd).padding(8.dp).height(24.dp).background(Color(item.palette.badgeColor), RoundedCornerShape(4.dp)).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    AppIcon(AppIcon.Mix, Modifier.size(12.dp), Color.White)
                    AppText(stringResource(R.string.ui_mix), size = 12, line = 16, color = Color.White)
                }
            }
        }
        Row(Modifier.padding(start = if (compact) 16.dp else 4.dp, top = 12.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.weight(1f)) {
                Column(Modifier.padding(end = 40.dp)) {
                    AppText(displayTitle, weight = FontWeight.Medium, maxLines = 2, exactLineHeight = 17.5.sp)
                    AppText(item.authors, Modifier.padding(top = if (compact) 3.dp else 8.dp), size = 12, line = 18, color = DesignTokens.Secondary, maxLines = 2)
                }
                AppIconButton(AppIcon.More, stringResource(R.string.a11y_more_actions_for, item.title),
                    modifier = Modifier.align(Alignment.TopEnd).offset(y = (-8).dp),
                    diameter = 40.dp) { onAction(HomeAction.OpenMenu(item.id, FeedMenuKind.Mix)) }
            }
        }
    }
}

@Composable
private fun ShortsShelf(item: FeedItem.Shorts, windowWidth: Float, live: Boolean, onAction: (HomeAction) -> Unit,
    onFiltered: (String) -> Unit) {
    val policy by KeywordFilters.state.collectAsState()
    val columns = HomeLayout.shortsColumns(windowWidth)
    val gap = if (windowWidth < 600f) 8.dp else 16.dp
    val videos = item.videos.take(if (windowWidth < 600f) 4 else columns).mapNotNull { video ->
        key(video.id) {
            val title = rememberDeArrowTitle(video.id, video.title)
            if (policy.rules.blocks(title)) {
                LaunchedEffect(video.id, title, onFiltered) { onFiltered(video.id) }
                null
            } else video.copy(title = title)
        }
    }
    if (videos.isEmpty()) {
        LaunchedEffect(item.id, onFiltered) { onFiltered(item.id) }
        return
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = if (windowWidth < 528f) 16.dp else 0.dp)
        .padding(top = if (windowWidth < 528f) 12.dp else 0.dp).testTag("shorts-shelf")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ShortsLogo(Modifier.offset(y = (-1.667).dp))
            AppText(stringResource(R.string.ui_shorts), Modifier.padding(start = 12.dp).weight(1f), size = 18, line = 26, weight = FontWeight.Bold)
            if (!live) AppIconButton(AppIcon.More, stringResource(R.string.a11y_shorts_options), diameter = 40.dp) { onAction(HomeAction.OpenMenu(item.id, FeedMenuKind.Shorts)) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            videos.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { video ->
                        Box(Modifier.weight(1f).aspectRatio(2f / 3f).testTag("short-${video.id}")
                            .clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) {
                            onAction(HomeAction.Navigate(HomeNavigationRequest.Shorts(video.id)))
                        }.semanticsLabel(video.title)) {
                            VideoArtwork(video.id, video.artwork, Modifier.fillMaxSize())
                            Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.7f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.6f))))
                            if (video.isNew) AppText(stringResource(R.string.ui_new), Modifier.padding(5.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                                size = 12, line = 18, weight = FontWeight.Medium, color = Color.White)
                            if (!live) AppIconButton(AppIcon.More, stringResource(R.string.a11y_more_actions_for, video.title), modifier = Modifier.align(Alignment.TopEnd), diameter = 40.dp, color = Color.White) { onAction(HomeAction.OpenMenu(video.id, FeedMenuKind.Short)) }
                            AppText(video.title, Modifier.align(Alignment.BottomStart).padding(start = 8.dp, end = 8.dp, bottom = 12.dp),
                                size = 14, line = 20, color = Color.White, maxLines = 2)
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun PostCard(item: FeedItem.Post, live: Boolean, onAction: (HomeAction) -> Unit, interactions: PostCardInteractions?) {
    val interaction = interactions?.posts?.get(item.postId)
    val rating = interaction?.post?.rating ?: VideoRating.None
    val pending = interaction?.pendingAction
    fun rate(liked: Boolean) {
        if (interactions != null) interactions.perform(PostIdentity(item.channelId, item.postId), if (liked) PostDetailAction.Like else PostDetailAction.Dislike)
        else onAction(HomeAction.Navigate(HomeNavigationRequest.PostFeedback(item.postId, liked, item.channelId)))
    }
    Column(Modifier.fillMaxWidth().testTag("community-post")) {
        Row(Modifier.padding(start = 12.dp, top = 12.dp).fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(48.dp)) { Avatar(item.artwork, item.author, item.channelId, onAction, size = 40.dp) }
            Column(Modifier.weight(1f).heightIn(min = 48.dp)) {
                AppText(item.author, size = 14, line = 20, weight = FontWeight.Medium)
                AppText(item.age, size = 14, line = 20, color = DesignTokens.Secondary)
            }
            Box(Modifier.size(width = 44.dp, height = 48.dp)) {
                if (!live) AppIconButton(AppIcon.More, stringResource(R.string.a11y_post_actions), modifier = Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)) { onAction(HomeAction.OpenMenu(item.id, FeedMenuKind.Post)) }
            }
        }
        AppText(item.text, Modifier.padding(12.dp).clickable(role = Role.Button) {
            onAction(HomeAction.Navigate(HomeNavigationRequest.OpenPost(item.channelId, item.postId)))
        }.testTag("post-body-${item.id}"), size = 16, line = 22, maxLines = 3)
        val density = LocalDensity.current
        val fallbackWidth = LocalConfiguration.current.screenWidthDp.dp
        var measuredWidth by remember { mutableStateOf<Dp?>(null) }
        val imageWidth = ((measuredWidth ?: fallbackWidth) - 48.dp).coerceAtLeast(1.dp)
        Box(Modifier.fillMaxWidth().onSizeChanged { size ->
            if (size.width > 0) measuredWidth = with(density) { size.width.toDp() }
        }) {
            LazyRow(Modifier.testTag("post-images-${item.id}"), contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(item.images.size) { index ->
                    Box(Modifier.size(imageWidth).clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) {
                            if (interactions?.openImages != null) interactions.openImages.invoke(item.images, index)
                            else onAction(HomeAction.Navigate(HomeNavigationRequest.OpenPost(item.channelId, item.postId)))
                        }.testTag("post-image-${item.id}-$index")) {
                        Artwork(item.images[index], Modifier.fillMaxSize())
                        if (item.images.size > 1) Box(Modifier.align(Alignment.TopEnd).padding(12.dp).size(36.dp, 24.dp)
                            .background(Color(0xFF0F0F0F), CircleShape), contentAlignment = Alignment.Center) {
                            AppText("${index + 1}/${item.images.size}", size = 14, line = 20, color = Color.White)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIconButton(AppIcon.Like, stringResource(R.string.a11y_like_post), diameter = 40.dp,
                modifier = Modifier.testTag("post-like-${item.postId}").semantics { selected = rating == VideoRating.Like },
                enabled = pending == null, pending = pending == PostDetailAction.Like,
                background = if (rating == VideoRating.Like) DesignTokens.Red.copy(alpha = 0.12f) else Color.Transparent,
                color = if (rating == VideoRating.Like) DesignTokens.Red else DesignTokens.Ink) { rate(true) }
            AppText(interaction?.post?.likes ?: item.likes, Modifier.widthIn(min = 40.dp), size = 14, line = 20)
            AppIconButton(AppIcon.Dislike, stringResource(R.string.a11y_dislike_post), diameter = 40.dp,
                modifier = Modifier.testTag("post-dislike-${item.postId}").semantics { selected = rating == VideoRating.Dislike },
                enabled = pending == null, pending = pending == PostDetailAction.Dislike,
                background = if (rating == VideoRating.Dislike) DesignTokens.Red.copy(alpha = 0.12f) else Color.Transparent,
                color = if (rating == VideoRating.Dislike) DesignTokens.Red else DesignTokens.Ink) { rate(false) }
            Spacer(Modifier.weight(1f))
            Row(Modifier.clickable(role = Role.Button) { onAction(HomeAction.Navigate(HomeNavigationRequest.PostComments(item.postId, item.channelId))) }
                .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIcon(AppIcon.Comment)
                AppText(item.comments, Modifier.padding(start = 6.dp), size = 14, line = 20, weight = FontWeight.Medium)
            }
        }
    }
}
