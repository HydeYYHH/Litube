package com.hhst.youtubelite.settings.presentation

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hhst.youtubelite.R
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.content.normalizeKeywordLines
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.theme.AppStyle

@Composable
fun KeywordFilterScreen(onEnabled: (Boolean) -> Unit, onSave: (String) -> Unit) {
    val state by KeywordFilters.state.collectAsStateWithLifecycle()
    val haptic = rememberHapticAction()
    var text by remember(state.rules.keywords) { mutableStateOf(state.rules.keywords.joinToString("\n")) }
    val keywords = remember(text) { normalizeKeywordLines(text) }
    val changed = keywords != state.rules.keywords
    Column(Modifier.fillMaxWidth().testTag("keyword-filter-settings")) {
        SettingsToggle(
            stringResource(R.string.keyword_filter_title),
            stringResource(R.string.keyword_filter_summary),
            PreferenceKeys.KEYWORD_FILTER_ENABLED,
            mapOf(PreferenceKeys.KEYWORD_FILTER_ENABLED to state.rules.enabled),
            onToggle = { _, enabled -> onEnabled(enabled) },
        )
        SettingsGroup(stringResource(R.string.keyword_filter_lines), showDivider = true)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 108.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(DesignTokens.Surface)
                    .padding(14.dp),
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    minLines = 4,
                    maxLines = 10,
                    textStyle = DesignTokens.text(14, 20, color = DesignTokens.Ink),
                    cursorBrush = SolidColor(AppStyle.Action),
                    modifier = Modifier.fillMaxWidth().testTag("keyword-filter-terms"),
                    decorationBox = { inner ->
                        Box {
                            if (text.isEmpty()) {
                                AppText(stringResource(R.string.keyword_filter_lines), size = 14, line = 20, color = DesignTokens.Secondary)
                            }
                            inner()
                        }
                    },
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (changed) AppStyle.Action else DesignTokens.Surface)
                        .clickable(enabled = changed, role = Role.Button) {
                            haptic()
                            val normalized = keywords.joinToString("\n")
                            onSave(normalized)
                            text = normalized
                        }
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                        .testTag("keyword-filter-save"),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        stringResource(R.string.comments_composer_save),
                        size = 14,
                        line = 20,
                        weight = FontWeight.SemiBold,
                        color = if (changed) AppStyle.OnAction else DesignTokens.Secondary,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
