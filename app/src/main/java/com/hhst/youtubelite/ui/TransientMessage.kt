package com.hhst.youtubelite.ui

import android.R
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Button
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.hhst.youtubelite.ui.design.readMotionScale

private const val MESSAGE_TAG = "transient-message"

fun Context.showMessage(text: CharSequence) {
    findMessageActivity()?.showMessage(text)
}

fun Context.showMessage(@StringRes resId: Int) {
    findMessageActivity()?.showMessage(getString(resId))
}

fun View.showMessage(text: CharSequence) {
    val host = rootView as? ViewGroup
    if (host != null && isAttachedToWindow) {
        post { showTransientOverlay(context, host, text) }
    } else {
        context.showMessage(text)
    }
}

fun Activity.showMessage(text: CharSequence) {
    runOnUiThread {
        if (isFinishing || isDestroyed) return@runOnUiThread
        val root = window.decorView as? ViewGroup ?: return@runOnUiThread
        showTransientOverlay(this, root, text)
    }
}

internal fun Activity.showActionMessage(text: CharSequence, action: CharSequence, onAction: () -> Unit) {
    runOnUiThread {
        if (isFinishing || isDestroyed) return@runOnUiThread
        val root = window.decorView as? ViewGroup ?: return@runOnUiThread
        showTransientOverlay(this, root, text, action, onAction)
    }
}

internal fun Activity.dismissMessage() {
    val root = window.decorView as? ViewGroup ?: return
    root.findViewWithTag<View>(MESSAGE_TAG)?.let { (it.parent as? ViewGroup)?.removeView(it) }
}

private fun Context.findMessageActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

private fun showTransientOverlay(context: Context, root: ViewGroup, text: CharSequence,
    action: CharSequence? = null, onAction: (() -> Unit)? = null) {
    if (text.isBlank()) return
    root.findViewWithTag<View>(MESSAGE_TAG)?.let { (it.parent as? ViewGroup)?.removeView(it) }
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (value * density).toInt()
    val label = TextView(context).apply {
        this.text = text
        textSize = 14f
        setTextColor(Color.WHITE)
        maxLines = 3
        maxWidth = minOf(dp(560), context.resources.displayMetrics.widthPixels - dp(32))
        setPadding(dp(18), dp(11), dp(18), dp(11))
    }
    val hasAction = !action.isNullOrBlank() && onAction != null
    val message: View = if (hasAction) LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(Button(context, null, R.attr.borderlessButtonStyle).apply {
            this.text = action
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.WHITE)
            minHeight = dp(48)
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener {
                root.findViewWithTag<View>(MESSAGE_TAG)?.let { (it.parent as? ViewGroup)?.removeView(it) }
                onAction?.invoke()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    } else label
    message.apply {
        tag = MESSAGE_TAG
        elevation = dp(6).toFloat()
        background = GradientDrawable().apply {
            setColor(Color.rgb(33, 33, 33))
            cornerRadius = dp(20).toFloat()
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val insets = ViewCompat.getRootWindowInsets(root)
        ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
    root.addView(message, FrameLayout.LayoutParams(
        if (hasAction) minOf(dp(560), context.resources.displayMetrics.widthPixels - dp(32)) else ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
    ).apply { bottomMargin = (insets?.bottom ?: 0) + dp(76) })
    val motion = readMotionScale(context.contentResolver)
    if (motion > 0f) {
        message.alpha = 0f
        message.translationY = dp(8).toFloat()
        message.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration((160f * motion).toLong().coerceAtLeast(1L))
            .start()
    }
    val accessibility = context.getSystemService(AccessibilityManager::class.java)
    val timeout = if (Build.VERSION.SDK_INT >= 29) {
        accessibility?.getRecommendedTimeoutMillis(3_000, AccessibilityManager.FLAG_CONTENT_TEXT or
            if (hasAction) AccessibilityManager.FLAG_CONTENT_CONTROLS else 0) ?: 3_000
    } else 3_000
    val remove = Runnable {
        if (motion > 0f && message.isAttachedToWindow) {
            message.animate()
                .alpha(0f)
                .translationY(dp(4).toFloat())
                .setDuration((120f * motion).toLong().coerceAtLeast(1L))
                .withEndAction { (message.parent as? ViewGroup)?.removeView(message) }
                .start()
        } else {
            (message.parent as? ViewGroup)?.removeView(message)
        }
    }
    message.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) {
            view.removeCallbacks(remove)
            view.animate().cancel()
        }
    })
    message.postDelayed(remove, timeout.toLong())
}
