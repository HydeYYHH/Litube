package com.hhst.youtubelite.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.hhst.youtubelite.data.media.MediaSession

private data class AccountAvatar(val url: String?)
private val LocalAccountAvatar = staticCompositionLocalOf<AccountAvatar?> { null }

@Composable
fun VerifiedAccountAvatar(enabled: Boolean, content: @Composable () -> Unit) {
    if (!enabled) {
        content()
        return
    }
    val account by MediaSession.account.collectAsState()
    val restoration by MediaSession.restoration.collectAsState()
    val avatar = account?.photo?.takeIf(String::isNotBlank)
        ?: restoration.let { MediaSession.cachedAvatar() }
    CompositionLocalProvider(LocalAccountAvatar provides AccountAvatar(avatar), content = content)
}

@Composable
fun navigationAvatar(fallback: String?): String? {
    val verified = LocalAccountAvatar.current
    return if (verified != null) verified.url else fallback
}
