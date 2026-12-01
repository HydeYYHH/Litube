package com.hhst.youtubelite.navigation

import android.graphics.Color
import android.os.Bundle
import android.view.View
import androidx.annotation.RequiresApi
import com.hhst.youtubelite.ui.NativeActivity

/** Native windows make the system's cross-activity preview observable without a media fixture. */
abstract class SystemBackTestActivity : NativeActivity() {
    protected abstract val pageColor: Int
    var closeOverride: Pair<Int, Int>? = null
        private set
    var closeClears = 0
        private set
    var resumes = 0
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(View(this).apply { setBackgroundColor(pageColor) })
    }

    override fun onResume() {
        super.onResume()
        resumes++
    }

    @RequiresApi(34)
    override fun overrideActivityTransition(overrideType: Int, enterAnim: Int, exitAnim: Int) {
        if (overrideType == OVERRIDE_TRANSITION_CLOSE) closeOverride = enterAnim to exitAnim
        super.overrideActivityTransition(overrideType, enterAnim, exitAnim)
    }

    @RequiresApi(34)
    override fun clearOverrideActivityTransition(overrideType: Int) {
        if (overrideType == OVERRIDE_TRANSITION_CLOSE) {
            closeOverride = null
            closeClears++
        }
        super.clearOverrideActivityTransition(overrideType)
    }
}

class SystemBackSourceActivity : SystemBackTestActivity() {
    override val pageColor = Color.GREEN
}

class SystemBackDetailActivity : SystemBackTestActivity() {
    override val pageColor = Color.MAGENTA
}
