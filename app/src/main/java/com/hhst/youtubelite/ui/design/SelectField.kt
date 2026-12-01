package com.hhst.youtubelite.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun <T> SelectField(
    tag: String,
    selected: T,
    options: List<T>,
    labelOf: @Composable (T) -> String,
    minWidth: Float,
    chipHeight: Dp,
    enabled: Boolean = true,
    active: Boolean = false,
    title: String? = null,
    checked: ((T) -> Boolean)? = null,
    optionEnabled: (T) -> Boolean = { true },
    onSelect: (T) -> Unit,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = DesignTokens.text(14, 20)
    val labels = options.map { labelOf(it) }
    val selectedLabel = labelOf(selected)
    val width = remember(selectedLabel, style, density, minWidth) {
        val labelWidth = measurer.measure(selectedLabel, style).size.width / density.density
        maxOf(minWidth, labelWidth + 44f)
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val select by rememberUpdatedState(onSelect)
    val selectionEnabled by rememberUpdatedState(enabled)
    LaunchedEffect(enabled) { if (!enabled) expanded = false }
    val bgColor = if (active) DesignTokens.Ink else DesignTokens.Surface
    val contentColor = if (active) DesignTokens.Background else DesignTokens.Ink
    val borderColor = if (active) DesignTokens.Ink else DesignTokens.Border.copy(alpha = 0.25f)
    Box {
        Row(
            Modifier.width(width.dp).height(chipHeight).testTag(tag)
                .clip(RoundedCornerShape(8.dp))
                .background(bgColor)
                .border(1.dp, borderColor, RoundedCornerShape(8.dp))
                .clickable(enabled = enabled, role = Role.Button) { expanded = true }
                .semantics { contentDescription = selectedLabel }
                .padding(start = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppText(
                selectedLabel,
                Modifier.weight(1f).testTag("$tag-label"),
                size = 14,
                line = 20,
                weight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
            )
            AppIcon(AppIcon.ChevronDown, Modifier.size(20.dp).testTag("$tag-icon"), color = contentColor)
        }
        DropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false },
            modifier = Modifier.testTag("$tag-sheet").widthIn(min = 180.dp, max = 280.dp),
            shape = RoundedCornerShape(12.dp),
            containerColor = DesignTokens.Panel,
        ) {
            if (!title.isNullOrBlank()) {
                AppText(
                    title,
                    Modifier.padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 6.dp),
                    size = 13,
                    line = 18,
                    weight = FontWeight.SemiBold,
                    color = DesignTokens.Secondary,
                )
            }
            options.forEachIndexed { index, option ->
                val isSelected = checked?.invoke(option) ?: (option == selected ||
                    selectedLabel.isNotBlank() && labels[index] == selectedLabel)
                DropdownMenuItem(
                    modifier = (if (isSelected) Modifier.background(DesignTokens.Ink.copy(alpha = 0.06f)) else Modifier)
                        .then(if (checked == null) Modifier else Modifier.semantics {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(isSelected)
                    }),
                    enabled = optionEnabled(option),
                    text = {
                        AppText(
                            labels[index],
                            size = 14,
                            line = 20,
                            weight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) DesignTokens.Ink else DesignTokens.Secondary,
                        )
                    },
                    onClick = {
                        if (checked == null) expanded = false
                        if (selectionEnabled) select(option)
                    },
                    trailingIcon = if (isSelected) {
                        { AppIcon(AppIcon.Check, Modifier.size(18.dp), color = DesignTokens.Ink) }
                    } else null,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }
    }
}
