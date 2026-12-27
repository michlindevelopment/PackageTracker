package com.michlind.packagetracker.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which pages count as signing in: those get the phone layout, the rest the desktop one. */
class AliSessionUrlTest {

    @Test
    fun `the login page on the main host is a login page`() {
        val url = "https://www.aliexpress.com/p/ug-login-page/login.html?fromMsite=true"
        assertTrue(AliSession.isLoginUrl(url))
        assertTrue(AliSession.isAuthFlowUrl(url))
    }

    @Test
    fun `the old login hosts still count`() {
        assertTrue(AliSession.isLoginUrl("https://login.aliexpress.com/?returnUrl=x"))
        assertTrue(AliSession.isAuthFlowUrl("https://passport.aliexpress.com/mini_login.htm"))
    }

    @Test
    fun `sign-in providers are part of the flow but not the login page`() {
        val google = "https://accounts.google.com/o/oauth2/auth"
        assertTrue(AliSession.isAuthFlowUrl(google))
        assertFalse(AliSession.isLoginUrl(google))
    }

    @Test
    fun `orders and tracking pages keep the desktop layout`() {
        listOf(
            "https://www.aliexpress.com/p/order/index.html",
            "https://www.aliexpress.com/p/order/detail.html?orderId=1",
            "https://www.aliexpress.com/p/tracking/index.html?tradeOrderId=1",
            "https://www.aliexpress.com/"
        ).forEach {
            assertFalse(it, AliSession.isAuthFlowUrl(it))
            assertFalse(it, AliSession.isLoginUrl(it))
        }
    }
}
