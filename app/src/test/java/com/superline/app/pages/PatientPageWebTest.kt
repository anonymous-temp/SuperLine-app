package com.superline.app.pages

import com.superline.app.projectRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PatientPageWebTest {
    private val activity get() = projectRoot().resolve("app/src/main/java/com/superline/app/pages/PatientPageActivity.kt").readText()

    @Test fun webViewIsLaidOutAtFullSizeSoViewportUnitsAreNotZero() {
        assertEquals(-1, PatientPageWebLayout.WIDTH)
        assertEquals(-1, PatientPageWebLayout.HEIGHT)
        // wrap_content (-2) is what makes vh/dvh compute to 0 in Chromium.
        assertTrue(activity.contains("view.layoutParams = ViewGroup.LayoutParams(PatientPageWebLayout.WIDTH, PatientPageWebLayout.HEIGHT)"))
    }

    @Test fun aFirstFailedLoadIsRetriedOnceThenShown() {
        val retry = PageLoadRetry()
        assertTrue(retry.take())
        assertFalse(retry.take())
        assertFalse(PageLoadRetry(0).take())
    }

    @Test fun nightFlagFollowsTheAppChoiceAndKeepsOtherUiBits() {
        val night = 0x20
        val mask = 0x30
        val other = 0x4 or 0x1
        assertEquals(other or night, nightUiMode(other or 0x10, dark = true))
        assertEquals(other or 0x10, nightUiMode(other or night, dark = false))
        assertEquals(other or night, nightUiMode(other or night, dark = true))
        assertEquals(0, nightUiMode(0, dark = false) and mask.inv())
    }

    @Test fun webViewFollowsDarkModeByRebuildingWithThatFlag() {
        assertTrue(activity.contains("key(dark)"))
        assertTrue(activity.contains("nightUiMode("))
        assertTrue(activity.contains("setAlgorithmicDarkeningAllowed"))
    }

    @Test fun sessionCookieIsSetBeforeTheFirstRequest() {
        assertEquals("sl_page=abc; Path=/m; Max-Age=3600; HttpOnly; SameSite=Lax; Secure", pageCookie("abc", secure = true))
        assertEquals("sl_page=abc; Path=/m; Max-Age=3600; HttpOnly; SameSite=Lax", pageCookie("abc", secure = false))
        assertTrue(activity.contains("pageCookie(ticket"))
        assertTrue(activity.indexOf("pageCookie(ticket") < activity.indexOf("view.loadUrl("))
    }
}
