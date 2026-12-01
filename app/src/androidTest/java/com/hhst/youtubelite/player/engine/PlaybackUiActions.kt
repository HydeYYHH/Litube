package com.hhst.youtubelite.player.engine

import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull

/** Uses the visible UI's accessibility actions without advancing its animation clock. Call on main. */
internal object PlaybackUiActions {
    fun clickText(label: String) = action { node -> containsText(node, label) }
    fun clickDescription(label: String) = action { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }
    fun hasDescriptionAction(label: String) = find { node ->
        node.config.getOrNull(SemanticsActions.OnClick)?.action != null &&
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    } != null
    fun hasTextAction(label: String) = find { node ->
        node.config.getOrNull(SemanticsActions.OnClick)?.action != null && containsText(node, label)
    } != null

    private fun containsText(node: SemanticsNode, label: String): Boolean =
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            node.children.any { containsText(it, label) }

    private fun action(matches: (SemanticsNode) -> Boolean): Boolean = find { node ->
        node.config.getOrNull(SemanticsActions.OnClick)?.action != null && matches(node)
    }?.config?.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true

    private fun find(matches: (SemanticsNode) -> Boolean): SemanticsNode? {
        fun node(root: SemanticsNode): SemanticsNode? = root.children.firstNotNullOfOrNull(::node)
            ?: root.takeIf(matches)
        fun view(root: View): SemanticsNode? {
            val owner = runCatching { root.javaClass.getMethod("getSemanticsOwner").invoke(root) as SemanticsOwner }.getOrNull()
            owner?.let { node(it.rootSemanticsNode) }?.let { return it }
            if (root is ViewGroup) for (i in 0 until root.childCount) view(root.getChildAt(i))?.let { return it }
            return null
        }
        return WindowInspector.getGlobalWindowViews().asReversed().filter { it.isShown && it.hasWindowFocus() }
            .firstNotNullOfOrNull(::view)
    }
}
