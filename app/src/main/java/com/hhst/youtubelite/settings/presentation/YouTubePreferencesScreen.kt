package com.hhst.youtubelite.settings.presentation
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs

import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.key
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.hhst.youtubelite.ui.design.AppMotion
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.motionDuration
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MediaSessionIdentity
import com.hhst.youtubelite.navigation.openContentLink
import com.hhst.youtubelite.settings.domain.YouTubePreference
import com.hhst.youtubelite.settings.domain.YouTubePreferenceRun
import com.hhst.youtubelite.settings.domain.YouTubePreferencesPage
import com.hhst.youtubelite.settings.domain.YouTubePreferencesRepository
import com.hhst.youtubelite.settings.domain.YouTubePreferencesSection
import com.hhst.youtubelite.ui.components.AppSwitch
import com.hhst.youtubelite.ui.components.AppTextButton
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.appStateLayer
import com.hhst.youtubelite.ui.design.rememberAppInteractions
import com.hhst.youtubelite.ui.theme.AppStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Display values come from the server; a write completes only after its readback. */
@Composable
fun YouTubePreferencesScreen(repository: YouTubePreferencesRepository, onSignIn: () -> Unit) {
    val identity by MediaSession.changes.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().testTag("youtube-preferences")) {
        if (!identity.signedIn) {
            AppText(stringResource(R.string.ui_sign_in_to_continue), Modifier.padding(16.dp), size = 14, line = 20, color = DesignTokens.Secondary)
            AppTextButton(onClick = onSignIn, modifier = Modifier.padding(horizontal = 8.dp)) {
                AppText(stringResource(R.string.ui_sign_in), weight = FontWeight.SemiBold)
            }
            return@Column
        }
        key(identity) {
            val tabs = YouTubePreferencesSection.entries
            val pager = rememberPagerState { tabs.size }
            val scope = rememberCoroutineScope()
            val motion = LocalMotionScale.current
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            val indicatorColor = AppStyle.Action
            Box(Modifier.fillMaxWidth().height(48.dp)) {
            Row(Modifier.fillMaxWidth().height(48.dp)) {
                tabs.forEachIndexed { index, item ->
                    val selected = pager.currentPage == index
                    val fraction = (1f - abs(pager.currentPage + pager.currentPageOffsetFraction - index)).coerceIn(0f, 1f)
                    val interactions = rememberAppInteractions()
                    Column(Modifier.weight(1f).height(48.dp).testTag("youtube-preferences-tab-${item.name}")
                        .semantics { this.selected = selected }
                        .appStateLayer(interactions, 0.dp)
                        .clickable(interactionSource = interactions, indication = null, role = Role.Tab) {
                            scope.launch {
                                if (motion <= 0f) pager.scrollToPage(index)
                                else pager.animateScrollToPage(index, animationSpec = tween(motionDuration(AppMotion.WINDOW_MS, motion), easing = AppMotion.Spatial))
                            }
                        }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                            AppText(stringResource(if (item == YouTubePreferencesSection.Privacy) R.string.settings_group_privacy else R.string.settings_notifications),
                                size = 14, line = 20, weight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = lerpColor(DesignTokens.Secondary, DesignTokens.Ink, fraction))
                        }
                        Box(Modifier.fillMaxWidth().height(2.dp))
                    }
                }
            }
            Canvas(Modifier.matchParentSize()) {
                val position = pager.currentPage + pager.currentPageOffsetFraction
                val width = size.width / tabs.size
                val height = 2.dp.toPx()
                drawRect(indicatorColor, Offset(width * if (rtl) tabs.lastIndex - position else position, size.height - height),
                    Size(width, height))
            }
            }
            Box(Modifier.fillMaxWidth().height(.5.dp).background(DesignTokens.Border.copy(alpha = .35f)))
            HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f).testTag("youtube-preferences-pages"), beyondViewportPageCount = 1) { index ->
                YouTubePreferenceSectionBody(repository, tabs[index], identity = identity, active = pager.settledPage == index,
                    modifier = if (index == pager.currentPage) Modifier else Modifier.clearAndSetSemantics {})
            }
        }
    }
}

@Composable
private fun YouTubePreferenceSectionBody(repository: YouTubePreferencesRepository, section: YouTubePreferencesSection,
    identity: MediaSessionIdentity, active: Boolean, modifier: Modifier = Modifier) {
    var page by remember(identity, section) { mutableStateOf<YouTubePreferencesPage?>(null) }
    var loading by remember(identity, section) { mutableStateOf(false) }
    var pendingKeys by remember(identity, section) { mutableStateOf(emptySet<String>()) }
    var writeRevision by remember(identity, section) { mutableIntStateOf(0) }
    var failed by remember(identity, section) { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var loadedRefresh by remember { mutableIntStateOf(-1) }
    var selection by remember(identity, section) { mutableStateOf<YouTubePreference.Selection?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val openLink: (String) -> Unit = remember(context) {
        { url ->
            if (!context.openContentLink(url)) {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                }
            }
        }
    }

    LaunchedEffect(identity, section, refresh, active) {
        if (!identity.signedIn || !active || loadedRefresh == refresh) return@LaunchedEffect
        loading = true
        val requestedRevision = writeRevision
        try {
            val loaded = repository.load(section)
            if (requestedRevision == writeRevision) page = loaded
            loadedRefresh = refresh
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true; loadedRefresh = refresh }
        finally { loading = false }
    }

    fun mutate(key: String, operation: suspend () -> YouTubePreferencesPage) {
        if (key in pendingKeys) return
        val owner = identity
        val activeSection = section
        pendingKeys = pendingKeys + key
        writeRevision++
        failed = false
        fun applyConfirmed(confirmed: YouTubePreferencesPage) {
            if (MediaSession.changes.value != owner || confirmed.section != activeSection) return
            val updated = confirmed.groups.flatMap { it.preferences }.firstOrNull { it.key == key }
                ?: error("Confirmed preference is missing")
            page = page?.let { current -> current.copy(groups = current.groups.map { group ->
                group.copy(preferences = group.preferences.map { if (it.key == key) updated else it })
            }) } ?: confirmed
        }
        scope.launch {
            try {
                applyConfirmed(operation())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (MediaSession.changes.value == owner) {
                    failed = true
                    // A timed-out mutation may have reached the server. Read its state; never replay it.
                    try {
                        applyConfirmed(repository.load(activeSection))
                    }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Keep the visible controls and their confirmed values. */ }
                }
            } finally {
                if (MediaSession.changes.value == owner) pendingKeys = pendingKeys - key
            }
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("youtube-preferences-content-${section.name}")) {
        if (loading || page == null && !failed) CircularProgressIndicator(Modifier.padding(16.dp).testTag("youtube-preferences-loading"), color = AppStyle.Action)
        if (failed) {
            AppText(stringResource(R.string.ui_couldn_t_refresh_try_again), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), size = 14, line = 20, color = DesignTokens.Secondary)
            AppTextButton(onClick = { failed = false; refresh++ }, enabled = !loading,
                modifier = Modifier.padding(horizontal = 8.dp).testTag("youtube-preferences-retry")) {
                AppText(stringResource(R.string.retry), weight = FontWeight.SemiBold)
            }
        }
        page?.groups?.forEachIndexed { groupIdx, group ->
            if (group.title.isNotBlank()) {
                SettingsGroup(group.title, showDivider = groupIdx > 0)
            } else if (groupIdx > 0) {
                Box(
                    Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(DesignTokens.Border.copy(alpha = 0.35f)),
                )
            }
            group.preferences.forEach { preference ->
                when (preference) {
                    is YouTubePreference.Toggle -> {
                        val interactions = rememberAppInteractions()
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .appStateLayer(interactions, 0.dp)
                                .toggleable(
                                    value = preference.enabled,
                                    interactionSource = interactions,
                                    indication = null,
                                    enabled = preference.key !in pendingKeys,
                                    role = Role.Switch,
                                ) { mutate(preference.key) { repository.setToggle(preference.key, it) } }
                                .testTag("youtube-preference-${preference.key}")
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PreferenceToggleLabels(
                                preference.title,
                                preference.summary,
                                preference.summaryRuns,
                                Modifier.weight(1f),
                                openLink,
                            )
                            Spacer(Modifier.width(16.dp))
                            if (preference.key in pendingKeys) CircularProgressIndicator(
                                Modifier.size(16.dp).testTag("youtube-preference-pending-${preference.key}"),
                                color = AppStyle.Action, strokeWidth = 2.dp)
                            AppSwitch(preference.enabled, onCheckedChange = null, enabled = preference.key !in pendingKeys)
                        }
                    }
                    is YouTubePreference.Selection -> SettingsRow(
                        preference.title,
                        value = preference.choices.firstOrNull { it.selected }?.label,
                        tag = "youtube-preference-${preference.key}",
                        trailing = if (preference.key in pendingKeys) ({ CircularProgressIndicator(
                            Modifier.size(16.dp).testTag("youtube-preference-pending-${preference.key}"),
                            color = AppStyle.Action, strokeWidth = 2.dp) }) else null,
                        onClick = if (preference.key in pendingKeys) null else ({ selection = preference }),
                    )
                }
            }
        }
    }
    selection?.let { setting ->
        RadioDialog(setting.title, setting.choices.map { it.label to it.selected }, "youtube-preferences-choices",
            onSelect = { index ->
                selection = null
                val choice = setting.choices[index]
                if (!choice.selected) mutate(setting.key) { repository.select(setting.key, choice.key) }
            }, onDismiss = { selection = null })
    }
}

@Composable
private fun PreferenceToggleLabels(
    title: String,
    summary: String,
    summaryRuns: List<YouTubePreferenceRun>,
    modifier: Modifier = Modifier,
    onOpenLink: (String) -> Unit,
) {
    if (summaryRuns.none { it.url != null }) {
        SettingsLabels(title, summary, modifier)
        return
    }
    val open by rememberUpdatedState(onOpenLink)
    val linkStyle = TextLinkStyles(SpanStyle(color = DesignTokens.Link, fontWeight = FontWeight.Medium))
    val annotated = remember(summaryRuns, linkStyle) {
        buildAnnotatedString {
            summaryRuns.forEach { run ->
                if (run.url == null) append(run.text)
                else withLink(
                    LinkAnnotation.Clickable("preference-link", linkStyle, LinkInteractionListener { open(run.url) }),
                ) { append(run.text) }
            }
        }
    }
    Column(modifier) {
        AppText(title, size = 15, line = 22, weight = FontWeight.Normal, color = DesignTokens.Ink)
        BasicText(
            text = annotated,
            modifier = Modifier.padding(top = 2.dp),
            style = DesignTokens.text(12, 18).copy(color = DesignTokens.Secondary),
        )
    }
}
