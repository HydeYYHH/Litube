package com.hhst.youtubelite.account

import android.content.Context
import android.content.Intent
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.hhst.youtubelite.data.media.MediaSession

object SignInFlow {
    const val SIGN_IN_URL = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F"

    fun open(context: Context) {
        context.startActivity(
            Intent(context, SignInActivity::class.java),
        )
    }

    /** Called by the UI host so a later browser visit cannot silently reattach a signed-out account. */
    fun signOut() {
        MediaSession.signOut()
        CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
        WebStorage.getInstance().deleteAllData()
    }
}
