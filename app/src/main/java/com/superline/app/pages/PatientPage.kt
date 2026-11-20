package com.superline.app.pages

import com.superline.app.bootstrap.ManagedPage
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class PatientPage(val key: String, val title: String) {
    Trajectory("trajectory", "我的轨迹"),
    Memory("memory", "我的记忆"),
    ForYou("foryou", "给你看看");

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
        return PatientPage.entries.firstOrNull { it.path == url.encodedPath }
    }

    fun isPage(url: HttpUrl): Boolean = linkedPage(url) == page

    fun isResource(url: HttpUrl): Boolean = sameOrigin(url) &&
        (url.encodedPath == page.path || url.encodedPath.startsWith("/m/api/") ||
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
