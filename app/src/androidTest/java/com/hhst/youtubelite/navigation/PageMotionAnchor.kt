package com.hhst.youtubelite.navigation

import android.R
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.view.Gravity
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import java.io.File

/** A page-fixed marker makes whole-window slides and duplicated backdrops measurable. */
internal class PageMotionAnchor private constructor(private val activity: Activity, val screenWidth: Int) {
    private val observations = JSONArray()
    private val moved = mutableListOf<Int>()
    private var visibleFrames = 0

    fun inspect(index: Int, timeUs: Long, frame: Bitmap) {
        var left = frame.width
        var right = -1
        var count = 0
        for (y in 0 until frame.height / 4) for (x in 0 until frame.width) {
            val color = frame.getPixel(x, y)
            if (Color.red(color) > 180 && Color.blue(color) > 180 && Color.green(color) < 90) {
                left = minOf(left, x); right = maxOf(right, x); count++
            }
        }
        if (count < 16) return // The player can cover its browse backdrop before revealing it.
        visibleFrames++
        val scale = frame.width.toFloat() / screenWidth
        val valid = left >= 24 * scale - 3 && right <= 42 * scale + 3
        observations.put(JSONObject().put("frame", index).put("timeUs", timeUs)
            .put("left", left).put("right", right).put("pixels", count).put("stationary", valid))
        if (!valid) moved += index
    }

    fun assertStationary(label: String) {
        File(activity.filesDir, "$label-page-motion.json").writeText(JSONObject()
            .put("visibleFrames", visibleFrames).put("movedFrames", JSONArray(moved))
            .put("observations", observations).toString())
        assertTrue("The recording must observe the underlying page", visibleFrames >= 2)
        assertTrue("The page and docked mini must not replay a whole-window transition: $moved", moved.isEmpty())
    }

    companion object {
        fun install(activity: Activity): PageMotionAnchor {
            val host = activity.findViewById<FrameLayout>(R.id.content)
            host.addView(View(activity).apply { setBackgroundColor(Color.MAGENTA) },
                FrameLayout.LayoutParams(18, 220).apply {
                    gravity = Gravity.TOP or Gravity.LEFT
                    leftMargin = 24
                    topMargin = 200
                })
            return PageMotionAnchor(activity, activity.window.decorView.width.takeIf { it > 0 }
                ?: activity.resources.displayMetrics.widthPixels)
        }
    }
}
