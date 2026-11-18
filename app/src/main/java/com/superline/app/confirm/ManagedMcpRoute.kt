package com.superline.app.confirm

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun isManagedMcpRoute(configured: String, managed: String?): Boolean {
    val candidate = configured.toHttpUrlOrNull() ?: return false
    val origin = managed?.toHttpUrlOrNull() ?: return false
    return candidate.scheme == origin.scheme && candidate.host.trimEnd('.') == origin.host.trimEnd('.') &&
        candidate.port == origin.port && candidate.pathSegments.joinToString("/").trimEnd('/') == "mcp"
}
