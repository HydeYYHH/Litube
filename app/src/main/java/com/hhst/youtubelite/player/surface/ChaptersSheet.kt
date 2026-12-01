package com.hhst.youtubelite.player.surface

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.extractor.Chapter
import com.hhst.youtubelite.player.sponsor.SponsorBlockManager
import com.hhst.youtubelite.ui.design.Artwork
import com.hhst.youtubelite.ui.theme.SettingsTokens
import kotlinx.coroutines.launch

@Composable
fun ChapterEntryChip(
    chapters: List<Chapter>,
    hasSegments: Boolean,
    positionState: State<Long>,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    textSizeSp: Int = PlayerUi.CHROME_TEXT_SP,
) {
    if (chapters.isEmpty() && !hasSegments) return
    // 4 Hz ticks recompute the index; the chip recomposes only when the label changes.
    val label by remember(chapters, positionState) {
        derivedStateOf {
            val index = PlayerUi.chapterIndexAt(chapters, positionState.value)
            chapters.getOrNull(index)?.title?.takeIf { it.isNotBlank() }
        }
    }
    val chaptersLabel = stringResource(R.string.chapters)
    val text = label ?: chaptersLabel
    Row(
        modifier = modifier
            .semantics { contentDescription = "$chaptersLabel: $text" }
            .heightIn(min = 32.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.50f))
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
            .testTag("player-chapter-entry"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = textSizeSp.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier
                .padding(start = 2.dp)
                .size(14.dp),
        )
    }
}

@Composable
fun ChaptersSheet(
    chapters: List<Chapter>,
    segments: List<SponsorBlockManager.Segment>,
    positionState: State<Long>,
    fallbackThumb: String?,
    onSeek: (Long, String) -> Unit,
    onPreviewSeek: (Long, String) -> Unit = onSeek,
    onDismiss: () -> Unit,
    durationMs: Long = 0,
    loopedChapterIndex: Int? = null,
    onLoopChapter: (Int?) -> Unit = {},
    onShareChapter: (Long) -> Unit = {},
) {
    var preview by remember { mutableStateOf<Chapter?>(null) }
    val currentIndex by remember(chapters, positionState) {
        derivedStateOf { PlayerUi.chapterIndexAt(chapters, positionState.value) }
    }
    val previewChapter = preview
    if (previewChapter != null) {
        val startMs = previewChapter.startSeconds * 1000L
        val title = previewChapter.title.ifBlank { stringResource(R.string.chapters) }
        SegmentPreviewDialog(
            title = title,
            timeLabel = chapterRange(chapters, chapters.indexOf(previewChapter), durationMs),
            thumbnailUrl = previewChapter.previewUrl ?: fallbackThumb,
            onJump = {
                onPreviewSeek(startMs, title)
                preview = null
            },
            onDismiss = { preview = null },
        )
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Locate once on open; later scrolls are the user's.
    LaunchedEffect(Unit) {
        val index = PlayerUi.chapterIndexAt(chapters, positionState.value)
        if (index > 0) listState.scrollToItem(index)
    }
    val currentVisible by remember(currentIndex, chapters) {
        derivedStateOf {
            if (currentIndex !in chapters.indices) true
            else {
                val targetKey = "chapter-$currentIndex-${chapters[currentIndex].startSeconds}"
                listState.layoutInfo.visibleItemsInfo.any { it.key == targetKey }
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.chapters),
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
            PlayerIconButton(
                icon = R.drawable.ic_close,
                contentDescription = stringResource(R.string.close),
                onClick = onDismiss,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("chapters-sheet-close"),
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        Box(Modifier.weight(1f, fill = false).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chapters-sheet-list"),
                contentPadding = PaddingValues(bottom = if (currentIndex >= 0) 76.dp else 16.dp),
            ) {
                if (chapters.isEmpty() && segments.isEmpty()) {
                    item("empty") {
                        Text(
                            text = stringResource(R.string.no_chapters),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = SettingsTokens.BODY_SIZE.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                        )
                    }
                }
                itemsIndexed(chapters, key = { index, chapter -> "chapter-$index-${chapter.startSeconds}" }) { index, chapter ->
                    ChapterRow(
                        chapter = chapter,
                        timeLabel = PlayerUi.formatTime(chapter.startSeconds * 1000L),
                        fallbackThumb = fallbackThumb,
                        current = index == currentIndex,
                        looped = loopedChapterIndex == index,
                        onSeek = onSeek,
                        onPreview = { preview = chapter },
                        onLoop = { onLoopChapter(index) },
                        onShare = { onShareChapter(chapter.startSeconds * 1000L) },
                    )
                }
                if (segments.isNotEmpty()) {
                    item("segments-header") {
                        Text(
                            text = stringResource(R.string.skippable_segments),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = SettingsTokens.DETAIL_SIZE.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                    itemsIndexed(segments, key = { index, segment -> "segment-$index-${segment.startMs}" }) { _, segment ->
                        val activeSegment = positionState.value in segment.startMs until segment.endMs
                        SegmentRow(
                            segment = segment,
                            fallbackThumb = fallbackThumb,
                            active = activeSegment,
                            onSeek = onSeek,
                        )
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = currentIndex in chapters.indices && !currentVisible,
                enter = fadeIn() + slideInVertically { it / 2 },
                exit = fadeOut() + slideOutVertically { it / 2 },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.onSurface,
                    contentColor = MaterialTheme.colorScheme.surface,
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            scope.launch {
                                if (currentIndex in chapters.indices) {
                                    listState.animateScrollToItem(currentIndex)
                                }
                            }
                        }
                        .testTag("chapters-sync-video"),
                ) {
                    Text(
                        text = stringResource(R.string.sync_to_video),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

private fun chapterRange(chapters: List<Chapter>, index: Int, durationMs: Long): String {
    val start = chapters[index].startSeconds * 1000L
    val end = chapters.getOrNull(index + 1)?.startSeconds?.times(1000L)
        ?.takeIf { it > start } ?: durationMs.takeIf { it > start }
    return "${PlayerUi.formatTime(start)} – ${end?.let(PlayerUi::formatTime) ?: "…"}"
}

@Composable
private fun TimestampPill(text: String, modifier: Modifier = Modifier) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val bg = if (isDark) Color(0xFF1C3854) else Color(0xFFE1F0FF)
    val fg = if (isDark) Color(0xFF5CA8FF) else Color(0xFF065FD4)
    Box(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun ChapterRow(
    chapter: Chapter,
    timeLabel: String,
    fallbackThumb: String?,
    current: Boolean,
    looped: Boolean,
    onSeek: (Long, String) -> Unit,
    onPreview: () -> Unit,
    onLoop: () -> Unit,
    onShare: () -> Unit,
) {
    val startMs = chapter.startSeconds * 1000L
    val title = chapter.title.ifBlank { stringResource(R.string.chapters) }
    val thumb = chapter.previewUrl?.takeIf { it.isNotBlank() } ?: fallbackThumb?.takeIf { it.isNotBlank() }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val accentBlue = if (isDark) Color(0xFF5CA8FF) else Color(0xFF065FD4)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (current) Modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                else Modifier,
            )
            .combinedClickable(onClick = { onSeek(startMs, title) }, onLongClick = onPreview)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("chapter-row-${chapter.startSeconds}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier
                .size(124.dp, 70.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Artwork(
                    thumb,
                    Modifier.fillMaxSize().testTag("chapter-artwork-${chapter.startSeconds}"),
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_play),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp).testTag("chapter-artwork-${chapter.startSeconds}"),
                )
            }
        }
        if (current) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = title,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClick = onShare),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_share),
                                contentDescription = stringResource(R.string.share_chapter),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Box(
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .then(
                                    if (looped) Modifier.background(accentBlue.copy(alpha = 0.16f))
                                    else Modifier,
                                )
                                .clickable(role = Role.Button, onClick = onLoop),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_playback_end_loop),
                                contentDescription = stringResource(
                                    if (looped) R.string.chapter_loop_active else R.string.chapter_loop,
                                ),
                                tint = if (looped) accentBlue else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                TimestampPill(timeLabel)
            }
        } else {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                TimestampPill(timeLabel)
            }
        }
    }
}

@Composable
private fun SegmentRow(
    segment: SponsorBlockManager.Segment,
    fallbackThumb: String?,
    active: Boolean,
    onSeek: (Long, String) -> Unit,
) {
    val label = stringResource(PlayerUi.segmentLabelRes(segment.category))
    val thumb = fallbackThumb?.takeIf { it.isNotBlank() }
    val accent = PlayerUi.segmentColor(segment.category)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (active) Modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                else Modifier,
            )
            .clickable { onSeek(segment.endMs, label) }
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("segment-row-${segment.startMs}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier
                .size(124.dp, 70.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (thumb != null) {
                Artwork(thumb, Modifier.fillMaxSize())
            }
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(accent),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Text(
                    text = label,
                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
            TimestampPill("${PlayerUi.formatTime(segment.startMs)} – ${PlayerUi.formatTime(segment.endMs)}")
        }
    }
}
