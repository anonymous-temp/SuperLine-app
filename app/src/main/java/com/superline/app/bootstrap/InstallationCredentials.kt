package com.superline.app.bootstrap

/**
 * Where this installation keeps its account credential. A Mika backup is a plaintext ZIP that can be imported on another
 * phone, so none of this goes into one, and an import neither writes it nor removes this phone's own copy: a backup must
 * not carry the account to another phone or take it from this one.
 */
internal object InstallationCredentials {
    /** Shared-preferences files: the bearer ([InstallationBearer]), the bootstrap record and scope, the account state. */
    val PREFS_FILES: Set<String> = setOf("superline-device.xml", "superline-installation.xml", "superline-account.xml")

    /** The managed model provider, whose stored key is the bearer. */
    const val PROVIDER_ID: String = ManagedSettings.PROVIDER_ID

    /** The managed MCP server, whose stored token is the bearer. */
    const val MCP_ID: String = ManagedSettings.MCP_ID
}
