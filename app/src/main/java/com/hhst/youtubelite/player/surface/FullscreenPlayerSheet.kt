package com.hhst.youtubelite.player.surface

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.ui.components.AppSheetHandle
import com.hhst.youtubelite.ui.design.rememberDismissMotion
import com.hhst.youtubelite.ui.theme.AppStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A modal sheet in the player window, so opening it never changes system-bar ownership. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullscreenPlayerSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scaffold = rememberBottomSheetScaffoldState(bottomSheetState = sheet)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    var dismissed by remember { mutableStateOf(false) }
    fun finish() {
        if (!dismissed) {
            dismissed = true
            dismiss()
        }
    }
    // Material owns entry and handle dragging. Back owns only a translation of
    // that same sheet, so the first progress event never waits for sheet.hide().
    val motion = rememberDismissMotion(180, 120, onDismiss = ::finish, initiallyVisible = true)
    var height by remember { mutableIntStateOf(0) }
    var backTravel by remember { mutableFloatStateOf(0f) }
    var seekingBack by remember { mutableStateOf(false) }
    var recoveringEntry by remember { mutableStateOf(false) }
    var entry by remember { mutableStateOf<Job?>(null) }
    var recovery by remember { mutableStateOf<Job?>(null) }
    fun visibleHeight(): Float = if (sheet.hasExpandedState)
        (height - sheet.requireOffset()).coerceIn(0f, height.toFloat()) else 0f
    val close = {
        if (!motion.closing) {
            entry?.cancel()
            recovery?.cancel()
            backTravel = visibleHeight()
            motion.close()
        }
    }
    LaunchedEffect(sheet) {
        // A drag can cancel the opening animation; keep observing dismissal independently.
        entry = launch { sheet.show() }
        snapshotFlow { sheet.targetValue }.first { it != SheetValue.Hidden }
        // Includes drag-handle and accessibility dismiss actions, even during opening.
        snapshotFlow { Triple(sheet.currentValue, sheet.targetValue,
            seekingBack || recoveringEntry || motion.closing) }
            .first { (current, target, backOwnsSheet) ->
                !backOwnsSheet && current == SheetValue.Hidden && target == SheetValue.Hidden
            }
        finish()
    }
    PredictiveBackHandler { events ->
        try {
            if (!motion.closing) {
                seekingBack = true
                recovery?.cancelAndJoin()
                entry?.cancelAndJoin()
                backTravel = visibleHeight()
                motion.prepareBack()
            }
            events.collect { motion.updateBack(it.progress) }
            motion.completeBack {}
        } catch (cancelled: CancellationException) {
            if (!motion.closing) {
                // Native entry can still be between Hidden and Expanded; keep its dismissal observer gated until both owners have restored.
                recoveringEntry = true
                motion.cancelBack()
                recovery = scope.launch {
                    snapshotFlow { motion.value }.first { it == 1f || motion.closing }
                    if (!motion.closing) sheet.show()
                    recoveringEntry = false
                }
            }
            throw cancelled
        } finally {
            seekingBack = false
        }
    }
    val maxHeight = PlayerUi.sheetMaxHeightDp(LocalConfiguration.current.screenHeightDp).dp
    Box(Modifier.fillMaxSize().onSizeChanged { height = it.height }) {
        Box(
            Modifier.fillMaxSize()
                .testTag("player-sheet-scrim")
                .graphicsLayer { alpha = motion.value }
                .background(BottomSheetDefaults.ScrimColor)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = stringResource(R.string.close),
                    onClick = close,
                ),
        )
        // Material 3 applies its scaffold modifier to the body slot alone; wrap the complete scaffold so the sheet and its handle move together.
        Box(Modifier.fillMaxSize().graphicsLayer {
            translationY = (1f - motion.value) * backTravel
        }) {
            BottomSheetScaffold(
                modifier = Modifier.fillMaxSize(),
                scaffoldState = scaffold,
                sheetPeekHeight = 0.dp,
                sheetContainerColor = AppStyle.Panel,
                sheetShape = AppStyle.SheetShape,
                sheetContentColor = MaterialTheme.colorScheme.onSurface,
                sheetTonalElevation = 0.dp,
                sheetSwipeEnabled = !motion.closing && !seekingBack && !recoveringEntry,
                containerColor = Color.Transparent,
                sheetDragHandle = {
                    AppSheetHandle(Modifier.testTag("player-sheet-handle"))
                },
                sheetContent = {
                    Column(Modifier.fillMaxWidth().heightIn(max = maxHeight), content = content)
                },
            ) {
                // Scaffold's transparent Surface still owns pointer hit testing; retain its outside-tap path without duplicating the fixed scrim's accessibility close action.
                Box(Modifier.fillMaxSize().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = close,
                ).clearAndSetSemantics {})
            }
        }
    }
}
