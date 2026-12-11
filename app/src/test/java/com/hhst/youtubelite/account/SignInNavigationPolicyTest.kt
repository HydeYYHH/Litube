package com.hhst.youtubelite.account

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInNavigationPolicyTest {
    @Test fun keepsGoogleAndWorkspaceRedirectsInsideTheWebView() {
        for (url in listOf(
            "https://accounts.google.com/ServiceLogin",
            "https://accounts.google.co.uk/v3/signin/identifier",
            "https://gds.google.com/web/passkey",
            "https://consent.google.com/m",
            "https://consent.youtube.com/m?continue=https%3A%2F%2Fwww.youtube.com%2F",
            "https://login.microsoftonline.com/tenant/saml2",
            "https://www.youtube.com/",
            "https://music.youtube.com/",
        )) assertTrue(url, SignInNavigationPolicy.isAllowedMainFrame(url))
    }

    @Test fun onlyHttpsMainFramesWithoutCredentialsOrCustomPortsAreAdmitted() {
        for (url in listOf(
            "http://accounts.google.com/ServiceLogin",
            "https://user:password@accounts.google.com/ServiceLogin",
            "https://accounts.google.com:444/ServiceLogin",
            "intent://www.youtube.com/#Intent;scheme=https;end",
            "file:///sdcard/login.html",
            "javascript:alert(1)",
            "https:///missing-host",
            "not a url",
        )) assertFalse(url, SignInNavigationPolicy.isAllowedMainFrame(url))
    }

    @Test fun recognisesOnlyYoutubeHostsAsSignedInPages() {
        for (url in listOf(
            "https://www.youtube.com/",
            "https://m.youtube.com/",
            "https://music.youtube.com/",
            "https://consent.youtube.com/m",
            "https://youtube.com/",
        )) assertTrue(url, SignInNavigationPolicy.isYouTubePage(url))
        for (url in listOf(
            "http://www.youtube.com/",
            "https://www.youtube.com.evil.example/",
            "https://notyoutube.com/",
            "https://accounts.google.com/",
            "https://youtube.com@evil.example/",
        )) assertFalse(url, SignInNavigationPolicy.isYouTubePage(url))
    }
}
