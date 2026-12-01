package com.hhst.youtubelite.core

import androidx.annotation.StringRes
import com.hhst.youtubelite.diagnostics.ActionFailureReport

/**
 * Host-rendered action outcome: [SignIn] opens native sign-in; [Message]/[Failure] are toasts
 * (Failure carries a copyable report).
 */
sealed interface AppNotice {
    data object SignIn : AppNotice
    data class LocalizedMessage(@get:StringRes val resource: Int, val arguments: List<Any> = emptyList()) : AppNotice
    data class Message(val text: String) : AppNotice
    data class Failure(val text: String, val report: ActionFailureReport) : AppNotice
}
