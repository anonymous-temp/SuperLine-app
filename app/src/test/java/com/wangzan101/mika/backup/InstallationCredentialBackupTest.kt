package com.wangzan101.mika.backup

import com.superline.app.bootstrap.InstallationCredentials
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.KeyCipher
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.KeyGenerator

/**
 * superline: a Mika backup is a plaintext ZIP that another phone can import. The installation's account credential (the
 * bearer and the records kept with it, and the same bearer stored as the managed provider's key and MCP token) is never
 * written into one, never taken from one, and an import never removes this phone's own copy.
 */
class InstallationCredentialBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val oldKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val newKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val oldCipher: KeyCipher = AesGcmKeyCipher { oldKey }
    private val newCipher: KeyCipher = AesGcmKeyCipher { newKey }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun File.write(rel: String, text: String) = File(this, rel).also { it.parentFile.mkdirs(); it.writeText(text) }
    private fun File.write(rel: String, bytes: ByteArray) = File(this, rel).also { it.parentFile.mkdirs(); it.writeBytes(bytes) }
    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
    private fun prefs(vararg entries: Pair<String, String>) =
        entries.joinToString("", "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map>", "</map>") {
            "<string name=\"${it.first}\">${it.second}</string>"
        }

    /** A managed phone: its bearer in the credential prefs, as the managed provider's key and as the managed MCP token. */
    private fun managedPhone(files: File, prefsDir: File, bearer: String, cipher: KeyCipher) {
        prefsDir.write("superline-device.xml", prefs("bearer" to bearer))
        prefsDir.write("superline-installation.xml", prefs("scope_seed" to "seed", "record" to "{}"))
        prefsDir.write("superline-account.xml", prefs("other" to "kept"))
        prefsDir.write("feature_flags.xml", prefs("voice_settings" to "{}"))
        files.write("settings/providers.json", """{"services":[],"providers":[]}""")
        files.write("settings/provider-keys.json", """{"${InstallationCredentials.PROVIDER_ID}":"${b64(cipher.encrypt(bearer.toByteArray()))}",""" +
            """"p1":"${b64(cipher.encrypt("own-provider-key".toByteArray()))}"}""")
        files.write("settings/mcp-server-secrets.bin", cipher.encrypt(
            """{"${InstallationCredentials.MCP_ID}":"$bearer","field:${InstallationCredentials.MCP_ID}:k":"$bearer","other":"own-mcp-token"}""".toByteArray()))
    }

    private fun export(files: File, prefsDir: File): ByteArray =
        ByteArrayOutputStream().also { BackupEngine(files, prefsDir, { oldCipher }).export(it) }.toByteArray()

    @Test fun exportLeavesTheInstallationCredentialOnThePhone() {
        val files = tmp.newFolder("files")
        val prefsDir = tmp.newFolder("prefs")
        managedPhone(files, prefsDir, "sl2.this-phone-bearer", oldCipher)

        val zip = readZip(export(files, prefsDir))

        for (name in InstallationCredentials.PREFS_FILES) assertFalse(name, "shared_prefs/$name" in zip)
        assertTrue("shared_prefs/feature_flags.xml" in zip)
        assertTrue(zip.values.none { String(it, Charsets.UTF_8).contains("sl2.this-phone-bearer") })
        assertEquals(setOf("p1"), json.parseToJsonElement(String(zip.getValue("files/settings/provider-keys.json"))).jsonObject.keys)
        assertEquals(setOf("other"), json.parseToJsonElement(String(zip.getValue("files/settings/mcp-server-secrets.bin"))).jsonObject.keys)
        val manifest = json.decodeFromString(BackupManifest.serializer(), String(zip.getValue("manifest.json")))
        assertTrue(manifest.entries.none { it.path.removePrefix("shared_prefs/") in InstallationCredentials.PREFS_FILES })
        assertTrue(manifest.skippedProviderKeys.isEmpty())
    }

    @Test fun importNeitherTakesNorRemovesTheInstallationCredential() {
        val oldFiles = tmp.newFolder("old-files")
        val oldPrefs = tmp.newFolder("old-prefs")
        managedPhone(oldFiles, oldPrefs, "sl2.old-phone-bearer", oldCipher)
        // A backup written before the credential was kept out: it carries the old phone's bearer in all three places.
        val zip = readZip(export(oldFiles, oldPrefs)).toMutableMap()
        zip["shared_prefs/superline-device.xml"] = prefs("bearer" to "sl2.old-phone-bearer").toByteArray()
        zip["files/settings/provider-keys.json"] =
            """{"${InstallationCredentials.PROVIDER_ID}":"sl2.old-phone-bearer","p1":"own-provider-key"}""".toByteArray()
        zip["files/settings/mcp-server-secrets.bin"] =
            """{"${InstallationCredentials.MCP_ID}":"sl2.old-phone-bearer","other":"own-mcp-token"}""".toByteArray()
        val manifest = json.decodeFromString(BackupManifest.serializer(), String(zip.getValue("manifest.json")))
        zip["manifest.json"] = json.encodeToString(manifest.copy(entries = manifest.entries +
            BackupEntryInfo("shared_prefs/superline-device.xml", encrypted = false))).toByteArray()

        val newFiles = tmp.newFolder("new-files")
        val newPrefs = tmp.newFolder("new-prefs")
        newPrefs.write("superline-device.xml", prefs("bearer" to "sl2.new-phone-bearer"))
        newPrefs.write("superline-account.xml", prefs("active" to "true"))
        newPrefs.write("stale.xml", "<map/>")
        BackupEngine(newFiles, newPrefs, { newCipher }).import(ByteArrayInputStream(writeZip(zip)), replace = true)

        // This phone's own credential is untouched; ordinary settings are replaced as before.
        assertTrue(File(newPrefs, "superline-device.xml").readText().contains("sl2.new-phone-bearer"))
        assertFalse(File(newPrefs, "superline-device.xml").readText().contains("sl2.old-phone-bearer"))
        assertTrue(File(newPrefs, "superline-account.xml").isFile)
        assertFalse(File(newPrefs, "stale.xml").exists())
        assertTrue(File(newPrefs, "feature_flags.xml").isFile)
        // The old phone's bearer is not taken in as a provider key or an MCP token.
        val keys = json.parseToJsonElement(File(newFiles, "settings/provider-keys.json").readText()).jsonObject
        assertEquals(setOf("p1"), keys.keys)
        val secrets = String(newCipher.decrypt(File(newFiles, "settings/mcp-server-secrets.bin").readBytes()), Charsets.UTF_8)
        assertEquals(setOf("other"), json.parseToJsonElement(secrets).jsonObject.keys)
        assertFalse(secrets.contains("sl2.old-phone-bearer"))
    }

    private fun readZip(zip: ByteArray): Map<String, ByteArray> {
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                entries[entry.name] = input.readBytes()
                input.closeEntry()
            }
        }
        return entries
    }

    private fun writeZip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
