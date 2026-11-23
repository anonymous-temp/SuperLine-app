package com.superline.app.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** FX6C: on-device text recognition never gets the chance to abort the app twice. */
class OcrGateTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun gate(dir: File, pid: Int = 200, version: Long = 45, translated: Boolean = false,
        alive: (Int) -> Boolean = { false }, died: (Int) -> Boolean? = { true }) =
        OcrGate(dir, version, translated, pid, alive, died).start()

    @Test fun anArmInstallOnAnX86DeviceNeverRecognizes() {
        assertTrue(OcrGuard.translatedAbi("x86_64", "/data/app/~~a/com.superline.app.dev-b/lib/arm64"))
        assertTrue(OcrGuard.translatedAbi("x86", "/data/app/com.superline.app.dev-1/lib/arm/"))
        assertFalse(OcrGuard.translatedAbi("x86_64", "/data/app/com.superline.app.dev-1/lib/x86_64"))
        assertFalse(OcrGuard.translatedAbi("arm64-v8a", "/data/app/com.superline.app.dev-1/lib/arm64"))
        assertFalse(OcrGuard.translatedAbi(null, null))
        val dir = tmp.newFolder()
        val translated = gate(dir, translated = true)
        assertFalse(translated.allowed)
        assertFalse(translated.begin())
        assertFalse(File(dir, "recognizing").exists())
    }

    @Test fun theMarkerLastsUntilTheLastRecognitionEnds() {
        val dir = tmp.newFolder()
        val g = gate(dir)
        assertTrue(g.allowed)
        assertTrue(g.begin())
        assertTrue(g.begin())
        assertEquals("200", File(dir, "recognizing").readText())
        g.end()
        assertTrue(File(dir, "recognizing").exists())
        g.end()
        assertFalse(File(dir, "recognizing").exists())
    }

    @Test fun aNativeCrashWhileRecognizingTurnsItOffForThisVersion() {
        val dir = tmp.newFolder()
        gate(dir, pid = 100).begin()   // the process dies here: no end()
        val next = gate(dir, pid = 200, died = { it == 100 })
        assertFalse(next.allowed)
        assertEquals("crashed", next.reason)
        assertFalse(File(dir, "recognizing").exists())
        assertFalse(gate(dir, pid = 300).allowed)
        // A new app version tries again.
        assertTrue(gate(dir, pid = 400, version = 46).allowed)
    }

    @Test fun anUnknownCauseBeforeAndroid11CountsAsACrash() {
        val dir = tmp.newFolder()
        gate(dir, pid = 100).begin()
        assertFalse(gate(dir, pid = 200, died = { null }).allowed)
    }

    @Test fun aProcessKilledForMemoryOrStillAliveDoesNotTurnItOff() {
        val dir = tmp.newFolder()
        gate(dir, pid = 100).begin()
        // Another process of the app starting while the first one is still recognizing leaves its marker alone.
        assertTrue(gate(dir, pid = 200, alive = { it == 100 }).allowed)
        assertEquals("100", File(dir, "recognizing").readText())
        // The low-memory killer is not a native crash.
        val afterKill = gate(dir, pid = 300, died = { false })
        assertTrue(afterKill.allowed)
        assertFalse(File(dir, "recognizing").exists())
    }
}
