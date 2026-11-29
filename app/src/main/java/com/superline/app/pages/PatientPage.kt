package com.superline.app.pages

import com.superline.app.bootstrap.ManagedPage
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class PatientPage(val key: String, val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Trajectory("trajectory", "我的轨迹", com.wangzan101.mika.ui.theme.MikaIcons.Chart),
    Memory("memory", "我的记忆", com.wangzan101.mika.ui.theme.MikaIcons.Book),
    ForYou("foryou", "与你相关", com.wangzan101.mika.ui.theme.MikaIcons.Star);

    val path get() = "/m/$key"
}

internal class PatientPagePolicy(private val origin: HttpUrl, private val page: PatientPage) {
    fun signedLink(raw: String): HttpUrl? {
        val url = raw.toHttpUrlOrNull() ?: return null
        return url.takeIf {
            raw == raw.trim() && '@' !in raw && sameOrigin(it) && it.encodedPath == page.path &&
                it.fragment == null && it.querySize == 1 &&
                it.queryParameter("t")?.matches(Regex("[A-Za-z0-9_.~-]{1,4096}")) == true
        }
    }

    fun linkedPage(url: HttpUrl): PatientPage? {
        if (!sameOrigin(url) || url.query != null || url.fragment != null) return null
        if (url.encodedPath == "/m/ring") return PatientPage.Memory
        return PatientPage.entries.firstOrNull { it.path == url.encodedPath }
    }

    fun isPage(url: HttpUrl): Boolean = linkedPage(url) == page

    fun isResource(url: HttpUrl): Boolean = sameOrigin(url) &&
        (url.encodedPath == page.path || url.encodedPath.startsWith("/m/api/") ||
            (page == PatientPage.Memory && url.encodedPath.startsWith("/static/line/memory/")) ||
            url.encodedPath.startsWith("/static/m/") || url.encodedPath.startsWith("/static/vendor/"))

    fun isExternalSource(url: HttpUrl, ticket: String, userGesture: Boolean = true): Boolean =
        userGesture && !sameOrigin(url) && url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() &&
            "t" !in url.queryParameterNames && ticket.isNotEmpty() && ticket !in url.toString() &&
            url.pathSegments.none { ticket in it } && url.queryParameterNames.none { key ->
                url.queryParameterValues(key).any { value -> value != null && ticket in value }
            }

    private fun sameOrigin(url: HttpUrl): Boolean =
        url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port &&
            url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty()
}

internal class PageExpiryRetry {
    private var taken = false

    fun take(status: Int): Boolean {
        if (taken || status !in setOf(401, 403)) return false
        taken = true
        return true
    }
}

internal fun PatientPage.medicalTitle(enabled: Boolean, pages: List<ManagedPage>?): String? {
    if (!enabled) return null
    return if (pages == null) title
    else pages.firstOrNull { it.id == key }?.title?.takeIf(String::isNotBlank)
}

/** A page web view must be laid out at the full screen size: wrap_content makes Chromium compute vh/dvh units as 0. */
internal object PatientPageWebLayout {
    const val WIDTH = android.view.ViewGroup.LayoutParams.MATCH_PARENT
    const val HEIGHT = android.view.ViewGroup.LayoutParams.MATCH_PARENT
}

/** One silent second attempt (with a fresh link) for a first load that fails for any other reason than an expired link. */
internal class PageLoadRetry(private var left: Int = 1) {
    fun take(): Boolean = if (left > 0) { left--; true } else false
}

/** The night flag the page's own prefers-color-scheme media query should see. */
internal fun nightUiMode(current: Int, dark: Boolean): Int =
    (current and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
        if (dark) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO

/** The session cookie the page server would set from the signed link, set up front so no page request can race it. */
internal fun pageCookie(ticket: String, secure: Boolean, maxAgeSeconds: Int = 3600): String =
    "sl_page=$ticket; Path=/m; Max-Age=$maxAgeSeconds; HttpOnly; SameSite=Lax" + if (secure) "; Secure" else ""
