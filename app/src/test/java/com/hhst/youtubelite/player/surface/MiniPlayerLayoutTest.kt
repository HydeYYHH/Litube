package com.hhst.youtubelite.player.surface

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerLayoutTest {

    @Test fun collapse_requiresHorizontalOverscrollBeyondEitherWall() {
        assertEquals(MiniPlayerLayout.CollapsedSide.RIGHT,
            MiniPlayerLayout.collapseSide(220f, 190f, 360, 62f, 5f, 32f))
        assertEquals(MiniPlayerLayout.CollapsedSide.LEFT,
            MiniPlayerLayout.collapseSide(-40f, 190f, 360, -52f, 5f, 32f))
        assertEquals(null, MiniPlayerLayout.collapseSide(158f, 190f, 360, 0f, 80f, 32f))
        assertEquals(null, MiniPlayerLayout.collapseSide(190f, 190f, 360, 32f, 0f, 32f))
        assertEquals(null, MiniPlayerLayout.collapseSide(-40f, 190f, 360, -52f, 100f, 32f))
        assertEquals(null, MiniPlayerLayout.collapseSide(0f, 190f, 0, 60f, 0f, 32f))
    }

    @Test fun collapsedPlacement_leavesOnlyPeekVisibleAndScalesWithWindowSize() {
        for (width in listOf(190f, 320f, 420f)) {
            val left = MiniPlayerLayout.collapsedTranslationX(MiniPlayerLayout.CollapsedSide.LEFT,
                158f, width, 800, 24f) + 158f
            val right = MiniPlayerLayout.collapsedTranslationX(MiniPlayerLayout.CollapsedSide.RIGHT,
                158f, width, 800, 24f) + 158f
            assertEquals(24f, left + width, 0f)
            assertEquals(24f, 800 - right, 0f)
        }
    }

    @Test
    fun computeSpec_compactScreenUsesMinWidthAndBottomDock() {
        val spec = MiniPlayerLayout.computeSpec(
            screenWidthDp = 360,
            bottomInsetDp = 0,
            widthOverrideDp = MiniPlayerLayout.NO_WIDTH_OVERRIDE_DP,
        )
        assertEquals(190, spec.widthDp)
        assertEquals(spec.widthDp * 9 / 16, spec.heightDp)
        assertEquals(12, spec.rightMarginDp)
        assertEquals(spec.rightMarginDp, spec.bottomMarginDp)
    }

    @Test
    fun computeSpec_fitsSquareArtAndPortraitVideoBetweenChrome() {
        val square = MiniPlayerLayout.computeSpec(360, 0, 190, aspectRatio = 1f, availableHeightDp = 300)
        assertEquals(190, square.widthDp)
        assertEquals(190, square.heightDp)
        val portrait = MiniPlayerLayout.computeSpec(360, 0, 190, aspectRatio = 9f / 16f, availableHeightDp = 160)
        assertEquals(90, portrait.widthDp)
        assertEquals(160, portrait.heightDp)
    }

    @Test
    fun snapX_picksNearestInsetEdgeAndCorrectsOldFlushPlacement() {
        // A right-docked 190dp window in a 360dp parent starts at 158dp.
        assertEquals(-146f, MiniPlayerLayout.snapX(-158f, 158, 190, 360, 12f), 0f)
        assertEquals(0f, MiniPlayerLayout.snapX(12f, 158, 190, 360, 12f), 0f)
        assertEquals(-146f, MiniPlayerLayout.snapX(-100f, 158, 190, 360, 12f), 0f)
        assertEquals(0f, MiniPlayerLayout.snapX(-40f, 158, 190, 360, 12f), 0f)
    }

    @Test
    fun computeSpec_marginGrowsWithWindowWidthAndKeepsBottomInset() {
        for ((width, margin) in listOf(320 to 12, 420 to 14, 600 to 20, 840 to 24, 1280 to 24)) {
            val spec = MiniPlayerLayout.computeSpec(width, 80, MiniPlayerLayout.NO_WIDTH_OVERRIDE_DP)
            assertEquals(margin, spec.rightMarginDp)
            assertEquals(80 + margin, spec.bottomMarginDp)
        }
    }

    @Test
    fun computeSpec_resizeLeavesRoomForBothMarginsOnNarrowScreens() {
        for ((screenWidth, requestedWidth) in listOf(320 to 420, 200 to MiniPlayerLayout.NO_WIDTH_OVERRIDE_DP)) {
            val spec = MiniPlayerLayout.computeSpec(screenWidth, 0, requestedWidth)
            assertEquals(screenWidth - 2 * spec.rightMarginDp, spec.widthDp)
        }
    }

    @Test
    fun clampTranslation_keepsMarginsOnBothAxes() {
        assertEquals(-146f, MiniPlayerLayout.clampTranslation(-1000f, 158, 190, 360, 12f), 0f)
        assertEquals(0f, MiniPlayerLayout.clampTranslation(1000f, 158, 190, 360, 12f), 0f)
        // 24dp system top inset plus 12dp of breathing room.
        assertEquals(-564f, MiniPlayerLayout.clampTranslation(-1000f, 600, 106, 800, 36f, 12f), 0f)
        assertEquals(82f, MiniPlayerLayout.clampTranslation(1000f, 600, 106, 800, 36f, 12f), 0f)
        assertEquals(-20f, MiniPlayerLayout.clampTranslation(-20f, 600, 106, 800, 36f, 12f), 0f)
    }

    @Test
    fun snapX_tightWindowReducesMarginsSymmetrically() {
        assertEquals(5f, MiniPlayerLayout.snapX(-100f, 0, 190, 200, 12f), 0f)
        assertEquals(5f, MiniPlayerLayout.snapX(100f, 0, 190, 200, 12f), 0f)
        assertEquals(0f, MiniPlayerLayout.snapX(100f, 0, 190, 180, 12f), 0f)
    }

    @Test fun verticalDockUsesOnlyTheTopOrBottomChromeBoundary() {
        // The rest origin need not be at either corner after a resize or migration.
        val results = (-1000..1000 step 25).map { translation ->
            MiniPlayerLayout.snapAxis(translation.toFloat(), 600, 106, 800, 68f, 92f)
        }.toSet()
        assertEquals(setOf(-532f, 2f), results)
        assertEquals(68f, 600f + results.min(), 0f)
        assertEquals(92f, 800f - (600f + results.max() + 106f), 0f)
    }

    @Test fun eachCornerSurvivesKeyboardAndNavigationSizeChanges() {
        for (corner in MiniPlayerLayout.Corner.entries) {
            for ((height, bottom) in listOf(800 to 92f, 800 to 12f, 420 to 12f, 800 to 92f)) {
                val x = MiniPlayerLayout.dockTranslation(corner.left, 0, 190, 360, 12f, 12f)
                val y = MiniPlayerLayout.dockTranslation(corner.top, 0, 106, height, 68f, bottom)
                assertEquals(if (corner.left) 12f else 158f, x, 0f)
                assertEquals(if (corner.top) 68f else height - bottom - 106f, y, 0f)
            }
        }
        // Extreme insets remain ordered and never place the player outside a tiny window.
        val top = MiniPlayerLayout.dockTranslation(true, 0, 106, 150, 80f, 90f)
        val bottom = MiniPlayerLayout.dockTranslation(false, 0, 106, 150, 80f, 90f)
        assertEquals(top, bottom, .00001f)
        assertTrue(top >= 0f && top + 106f <= 150f)
    }

    @Test
    fun computeGapByRatio_scalesWithWidth() {
        val atRef = MiniPlayerLayout.computeGapByRatio(190, 190)
        assertEquals(18, atRef)
        val wider = MiniPlayerLayout.computeGapByRatio(320, 190)
        assertTrue(wider > atRef)
        assertEquals(0, MiniPlayerLayout.computeGapByRatio(40, 190))
    }

    @Test
    fun controlGap_atMinWidth() {
        assertEquals(18, MiniPlayerLayout.controlGap(190, 360))
    }

    @Test
    fun popupWidthPx_wrapsThenCapsAtEightyPercent() {
        assertEquals(40, MiniPlayerLayout.popupWidthPx(40, 1000))
        assertEquals(800, MiniPlayerLayout.popupWidthPx(900, 1000))
        assertEquals(0, MiniPlayerLayout.popupWidthPx(0, 1000))
    }

    @Test fun closeTarget_requiresWindowCenterInsideBothAxes() {
        assertTrue(MiniPlayerLayout.hitsCloseTarget(200f, 750f, 152f, 714f, 248f, 786f))
        assertFalse(MiniPlayerLayout.hitsCloseTarget(150f, 750f, 152f, 714f, 248f, 786f))
        assertFalse(MiniPlayerLayout.hitsCloseTarget(200f, 800f, 152f, 714f, 248f, 786f))
        assertFalse(MiniPlayerLayout.hitsCloseTarget(200f, 500f, 152f, 714f, 248f, 786f))
    }
    @Test fun closeTarget_rejectsInvalidOrUnmeasuredTarget() {
        assertFalse(MiniPlayerLayout.hitsCloseTarget(0f, 0f, 0f, 0f, 0f, 0f))
    }

    @Test fun pullDownBounds_onlyTargetsBottomLeftOrBottomRight() {
        val origin = Rect(0f, 48f, 360f, 250f)
        val bottomLeft = MiniPlayerLayout.dockBoundsPx(
            parentWidthPx = 360f, parentHeightPx = 800f, windowOffsetX = 0f, windowOffsetY = 0f,
            density = 1f, spec = MiniPlayerLayout.Spec(180, 101, 12, 12), topInsetDp = 40,
            corner = MiniPlayerLayout.Corner.BOTTOM_LEFT,
        )
        val bottomRight = MiniPlayerLayout.dockBoundsPx(
            parentWidthPx = 360f, parentHeightPx = 800f, windowOffsetX = 0f, windowOffsetY = 0f,
            density = 1f, spec = MiniPlayerLayout.Spec(180, 101, 12, 12), topInsetDp = 40,
            corner = MiniPlayerLayout.Corner.BOTTOM_RIGHT,
        )
        // Even if the previously saved corner was TOP_LEFT, pull-down targets BOTTOM_LEFT when vertical
        val (leftBounds, leftCorner) = MiniPlayerLayout.pullDownBounds(
            origin, bottomLeft, bottomRight, MiniPlayerLayout.Corner.TOP_LEFT,
            progress = 1f, horizontalDx = 0f, parentWidthPx = 360f,
        )
        assertEquals(MiniPlayerLayout.Corner.BOTTOM_LEFT, leftCorner)
        assertEquals(bottomLeft, leftBounds)

        // Swiping rightward pulls toward BOTTOM_RIGHT and commits BOTTOM_RIGHT
        val (rightBounds, rightCorner) = MiniPlayerLayout.pullDownBounds(
            origin, bottomLeft, bottomRight, MiniPlayerLayout.Corner.TOP_LEFT,
            progress = 1f, horizontalDx = 240f, parentWidthPx = 360f,
        )
        assertEquals(MiniPlayerLayout.Corner.BOTTOM_RIGHT, rightCorner)
        assertEquals(bottomRight, rightBounds)

        // Pulling left from TOP_RIGHT switches smoothly to BOTTOM_LEFT
        val (swappedBounds, swappedCorner) = MiniPlayerLayout.pullDownBounds(
            origin, bottomLeft, bottomRight, MiniPlayerLayout.Corner.TOP_RIGHT,
            progress = 1f, horizontalDx = -240f, parentWidthPx = 360f,
        )
        assertEquals(MiniPlayerLayout.Corner.BOTTOM_LEFT, swappedCorner)
        assertEquals(bottomLeft, swappedBounds)
    }

    @Test fun pullDownTracksTheFingerAcrossDifferentDockDistances() {
        val origin = Rect(0f, 48f, 360f, 250f)
        for (top in listOf(360f, 680f, 1200f)) {
            val dock = Rect(160f, top, 350f, top + 110f)
            val distance = 90f
            val progress = MiniPlayerLayout.pullDownProgress(origin, dock, distance)
            val (bounds, _) = MiniPlayerLayout.pullDownBounds(origin, dock, dock,
                MiniPlayerLayout.Corner.BOTTOM_RIGHT, progress, 0f, 360f)
            assertEquals(distance, bounds.center.y - origin.center.y, .001f)
        }
    }
}
