package com.hhst.youtubelite.core

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** Motion tests own their settings even when the surrounding screenshot suite disables them. */
class SystemAnimationsRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val names = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
            val previous = names.associateWith { shell("settings get global $it") }
            try {
                names.forEach { shell("settings put global $it 1") }
                base.evaluate()
            } finally {
                previous.forEach { (name, value) ->
                    val scale = value.toFloatOrNull()
                    shell(if (scale == null) "settings delete global $name" else "settings put global $name $scale")
                }
            }
        }
    }

    private fun shell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().decodeToString().trim() }
    }
}
