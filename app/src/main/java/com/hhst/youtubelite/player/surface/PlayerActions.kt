package com.hhst.youtubelite.player.surface

import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.QueueOwner
import com.hhst.youtubelite.player.engine.LoopMode

/** Playback intents handled by [player.PlayerViewModel]; window/activity side effects live on [PlayerWindowActions]. */
interface PlayerPlaybackActions {
    fun onPlayPause()
    fun onSeek(positionMs: Long)
    fun onToggleControls()
    fun onHideControls()
    fun onToggleMute() {}
    fun onToggleAutoplay() {}
    fun onFullscreenToggle()
    /** A swipe exit keeps the current direction; the button retains its own policy. */
    fun onFullscreenSwipeExit() = onFullscreenToggle()
    /** Downward exit restores the presentation from before fullscreen entry. */
    fun onFullscreenSwipeRestore() = onFullscreenToggle()
    fun onSpeedHoldStart()
    fun onSpeedHoldEnd()
    fun onHint(text: String?)
    fun onSpeed(speed: Float)
    fun onQuality(label: String?)
    fun onSubtitle(trackKey: String?)
    fun onLoopMode(mode: LoopMode)
    fun onLoopChapter(index: Int?) {}
    fun onNext()
    fun onPrevious()
    fun onDoubleTapSeek(offsetMs: Long)
    fun onScrubPreview(offsetMs: Long)
    fun onScrubCommit(offsetMs: Long)
    /** Time-bar drag preview: non-null target shows a bubble, null ends the drag. */
    fun onTimeBarPreview(targetMs: Long?)
    fun onTimeBarCommit()
    fun onLockToggle()
    fun onAudioTrack(trackKey: String?)
    /** May trigger a bounded audio-catalog supplement. */
    fun onAudioMenuOpened() {}
    fun onSubtitleStyle(style: SubtitleStyle)
    fun onQueueEntry(entryId: String) = onQueueItem(entryId)
    fun onQueueItem(url: String)
    fun onResize(mode: ResizeMode)
    fun onQueueEnabled(enabled: Boolean)
    fun onQueueClear()
    fun onQueueClearRecommendations() {}
    fun onQueueRemove(videoId: String)
    /** [owner] captured at drag start; a commit from a switched identity is dropped, never applied to the newly active queue. */
    fun onQueueMove(fromIndex: Int, toIndex: Int, owner: QueueOwner? = null)
    fun onQueueAdd(item: QueueItem)
    fun onQueueAddNext(item: QueueItem)
    fun onRetry()
    fun onErrorDetails() {}
    fun onCastStop()
    fun onCastDevice(id: String)
    fun onCastFailureDismiss() {}
    fun onShareCastLink(onReady: () -> Unit = {})
    fun onCloseCastLink()
    fun onMiniClose()
    fun onMiniRestore()
    fun onSponsorSkipCancel()
    fun onSponsorSkipNow()
    fun onSponsorChipSkip()
    /** Gates cast device discovery scanning, too battery-hungry to leave running outside the dialog. No-op by default so implementors that do not own cast discovery stay unaffected. */
    fun onCastDiscovery(enabled: Boolean) {}
    fun onGestureEnd()
    fun onSleepTimerMinutes(minutes: Int) {}
    fun onSleepTimerExtend(extraMinutes: Int = 5) {}
    fun onSleepTimerEndOfTrack() {}
    fun onSleepTimerCancel() {}
}

interface PlayerWindowActions {
    fun onBack()
    fun onBrightness(delta: Float)
    fun onVolume(delta: Float)
    fun onPip()
    fun onShare()
    fun onShareAt(positionMs: Long) { onShare() }
    /** Fires the system share sheet with the cast link (proxy already ensured by [PlayerPlaybackActions.onShareCastLink]). */
    fun shareCastLink()
    fun onGestureEnd() {}
}

interface PlayerSurfaceCallbacks : PlayerPlaybackActions, PlayerWindowActions {
    override fun onGestureEnd()
}

class PlayerCallbackBridge(
    private val playback: PlayerPlaybackActions,
    private val window: PlayerWindowActions,
) : PlayerSurfaceCallbacks,
    PlayerPlaybackActions by playback,
    PlayerWindowActions by window {
    override fun onGestureEnd() {
        playback.onGestureEnd()
        window.onGestureEnd()
    }

    override fun onShareCastLink(onReady: () -> Unit) {
        playback.onShareCastLink {
            window.shareCastLink()
            onReady()
        }
    }
}
