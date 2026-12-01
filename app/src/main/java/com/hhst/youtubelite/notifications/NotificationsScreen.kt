package com.hhst.youtubelite.notifications

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.home.presentation.LoadingSpinner
import com.hhst.youtubelite.home.presentation.PillButton
import com.hhst.youtubelite.ui.design.*
import com.liskovsoft.youtubeapi.videoinfo.V2.Notice
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
fun NotificationsScreen(
    state: NotificationsUiState,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
    onRefresh: () -> Unit,
    onNext: () -> Unit,
    onOpen: (Notice) -> Unit,
    onRead: (Notice) -> Unit,
    onHide: (Notice) -> Unit,
    onRetryAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberLazyListState()
    val latestState by rememberUpdatedState(state)
    val latestNext by rememberUpdatedState(onNext)
    LaunchedEffect(scroll, state.generation) {
        snapshotFlow {
            val current = latestState
            val layout = scroll.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            val nearEnd = current.notices.isEmpty() ||
                lastVisible >= maxOf(0, maxOf(layout.totalItemsCount, current.notices.size) - 4)
            current.nextKey?.takeIf {
                current.signedIn && current.loaded && !current.loading && !current.loadingMore &&
                    !current.failed && !current.moreFailed && nearEnd
            }
        }.distinctUntilChanged().collect { cursor -> if (cursor != null) latestNext() }
    }
    Column(modifier.fillMaxSize().background(DesignTokens.Background).testTag("notifications-screen")) {
        Row(Modifier.fillMaxWidth().heightIn(min = DesignTokens.TopBarHeight), verticalAlignment = Alignment.CenterVertically) {
            NotificationIconButton(AppIcon.Back, stringResource(R.string.a11y_back),
                Modifier.testTag("notifications-back"), onBack)
            AppText(stringResource(R.string.settings_notifications), Modifier.weight(1f).semantics { heading() },
                size = 20, line = 28, weight = FontWeight.Medium)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DesignTokens.Border))
        RefreshableContent(value = state, refreshing = state.loading && state.loaded, onRefresh = onRefresh,
            modifier = Modifier.weight(1f).fillMaxWidth(), enabled = state.signedIn,
            contentKey = state.generation, tag = "notifications-refresh", canPull = { !scroll.canScrollBackward },
            retainContentInState = true) { current ->
            when {
                !current.signedIn -> Column(Modifier.fillMaxSize().padding(24.dp).testTag("notifications-signed-out"),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    AppText(stringResource(R.string.ui_sign_in_to_continue), size = 16, line = 24)
                    Spacer(Modifier.height(16.dp))
                    PillButton(stringResource(R.string.ui_sign_in), onClick = onSignIn)
                }
                current.loading && !current.loaded -> NotificationsSkeleton(Modifier.fillMaxSize().testTag("notifications-loading"))
                current.failed && !current.loaded -> NotificationRetry("notifications-error", onRefresh)
                else -> LazyColumn(Modifier.widthIn(max = 840.dp).fillMaxSize().testTag("notifications-list"), state = scroll,
                    contentPadding = PaddingValues(vertical = 8.dp)) {
                    if (current.failed) item { NotificationRetry("notifications-refresh-error", onRefresh) }
                    if (current.failedAction != null) item { NotificationRetry("notifications-action-error", onRetryAction) }
                    if (current.notices.isEmpty()) item {
                        Box(Modifier.fillMaxWidth().heightIn(min = 160.dp).testTag("notifications-empty"), contentAlignment = Alignment.Center) {
                            AppText(stringResource(R.string.ui_no_results_found), size = 16, line = 24)
                        }
                    }
                    itemsIndexed(current.notices, key = { index, notice ->
                        notice.id?.takeIf(String::isNotBlank)?.let { "notification-id:$it" } ?: "notification-position:$index"
                    }) { index, notice ->
                        val pending = current.pending.any { notificationIdentity(it) == notificationIdentity(notice) }
                        NotificationRow(notice, index, pending, { onOpen(notice) }, { onRead(notice) }, { onHide(notice) })
                    }
                    if (current.loadingMore) item {
                        Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) { LoadingSpinner() }
                    } else if (current.moreFailed) item { NotificationRetry("notifications-next-error", onNext) }
                    else if (current.nextKey != null) item {
                        Box(Modifier.fillMaxWidth().padding(16.dp).testTag("notifications-more"), contentAlignment = Alignment.Center) {
                            PillButton(stringResource(R.string.load_more), onClick = onNext)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationRow(notice: Notice, index: Int, pending: Boolean, onOpen: () -> Unit, onRead: () -> Unit, onHide: () -> Unit) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction()
    val title = notice.message ?: notice.title ?: notice.author ?: stringResource(R.string.settings_notifications)
    Row(Modifier.fillMaxWidth().testTag("notification-$index").padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.Top) {
        Row(Modifier.weight(1f).heightIn(min = 88.dp).clip(RoundedCornerShape(8.dp))
            .appStateLayer(interactions, 8.dp)
            .hoverable(interactions, enabled = notice.destination != null)
            .clickable(interactionSource = interactions, indication = null, role = Role.Button,
                enabled = notice.destination != null, onClick = { haptic(); onOpen() })
            .testTag("notification-open-$index").padding(vertical = 16.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.Top) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(DesignTokens.Surface), contentAlignment = Alignment.Center) {
                val avatar = notice.avatar
                if (avatar.isNullOrBlank()) AppIcon(AppIcon.Bell, color = DesignTokens.Secondary)
                else Artwork(avatar, Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (notice.read == false) {
                        Box(Modifier.size(7.dp).background(DesignTokens.Red, CircleShape).testTag("notification-unread-$index"))
                        Spacer(Modifier.width(8.dp))
                    }
                    AppText(title, size = 14, line = 20, maxLines = 4,
                        weight = if (notice.read == false) FontWeight.Medium else FontWeight.Normal)
                }
                notice.published?.let { AppText(it, Modifier.padding(top = 6.dp), size = 12, line = 18, color = DesignTokens.Secondary) }
            }
            notice.thumbnail?.let {
                Artwork(it, Modifier.padding(start = 12.dp).size(80.dp, 48.dp).clip(RoundedCornerShape(6.dp)))
            }
        }
        Column(Modifier.padding(top = 4.dp)) {
            if (pending) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { LoadingSpinner() }
            else {
                if (notice.readCommand != null && notice.read != true)
                    NotificationIconButton(AppIcon.Check, stringResource(R.string.ui_i_ve_already_seen_it),
                        Modifier.testTag("notification-read-$index"), onRead)
                if (!notice.hideKey.isNullOrBlank())
                    NotificationIconButton(AppIcon.Close, stringResource(R.string.verification_banner_dismiss),
                        Modifier.testTag("notification-hide-$index"), onHide)
            }
        }
    }
}

@Composable
private fun NotificationIconButton(icon: AppIcon, description: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction()
    Box(modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).appStateLayer(interactions, 8.dp)
        .hoverable(interactions).clickable(interactionSource = interactions, indication = null,
            role = Role.Button, onClick = { haptic(); onClick() })
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        AppIcon(icon)
    }
}

@Composable
private fun NotificationRetry(tag: String, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp).testTag(tag), horizontalAlignment = Alignment.CenterHorizontally) {
        AppText(stringResource(R.string.ui_something_went_wrong_please_try_again), size = 14, line = 20)
        Spacer(Modifier.height(12.dp))
        PillButton(stringResource(R.string.retry), onClick = onRetry)
    }
}

@Composable
private fun NotificationsSkeleton(modifier: Modifier = Modifier) {
    val brush = rememberShimmerBrush()
    Column(
        modifier.widthIn(max = 840.dp).fillMaxSize().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(7) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 84.dp).padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                SkeletonCircle(40.dp, brush)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SkeletonTextLine(0.92f, 14.dp, SkeletonRadius.SUBTITLE, brush)
                    SkeletonTextLine(0.36f, 11.dp, SkeletonRadius.SUBTITLE, brush)
                }
                SkeletonBox(Modifier.size(80.dp, 45.dp), radiusDp = 6, brush = brush)
                Spacer(Modifier.width(40.dp))
            }
        }
    }
}
