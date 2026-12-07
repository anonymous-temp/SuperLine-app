package com.superline.app.bootstrap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalResetTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun reset(data: File, external: File) =
        LocalReset(data, { listOf(external) }, deleteTree = { it.deleteRecursively() })

    @Test fun nothingIsTouchedWithoutALogOut() {
        val data = tmp.newFolder("data")
        File(data, "shared_prefs").mkdirs()
        assertFalse(reset(data, tmp.newFolder("sd")).run())
        assertTrue(File(data, "shared_prefs").isDirectory)
    }

    @Test fun theNextStartAfterALogOutRemovesEverythingButTheSystemsLibraries() {
        val data = tmp.newFolder("data")
        val external = tmp.newFolder("sd")
        for (name in listOf("shared_prefs", "files", "databases", "app_webview", "lib")) File(data, "$name/x").mkdirs()
        File(external, "runs").mkdirs()
        reset(data, external).request()

        val next = reset(data, external)
        assertTrue(next.run())
        assertEquals(listOf("lib", LocalReset.TRASH), data.list()!!.sorted())
        assertEquals(emptyList<String>(), external.list()!!.toList())
        next.purge()
        assertEquals(listOf("lib"), data.list()!!.toList())
        // Done: a later start keeps what the new account writes.
        File(data, "files").mkdirs()
        assertFalse(reset(data, external).run())
        assertTrue(File(data, "files").isDirectory)
    }
}
