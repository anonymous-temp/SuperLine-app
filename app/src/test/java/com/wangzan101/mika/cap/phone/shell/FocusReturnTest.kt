package com.wangzan101.mika.cap.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * superline: the top focus goes back to the main screen once SuperLine's display has been quiet, a key gets the focus
 * for its own display first, and a failed focus call is counted without stopping the action.
 */
class FocusReturnTest {
    private class FakeSystem : FocusReturn.Port {
        var focused: Int? = 0
        var refuse = false
        val calls = mutableListOf<Int>()
        override fun focusedDisplay(): Int? = focused
        override fun focusTop(displayId: Int): Boolean {
            calls += displayId
            if (!refuse) focused = displayId
            return true
        }
    }

    private class Clock {
        var now = 0L
        val queue = mutableListOf<Pair<Long, () -> Unit>>()
        fun post(delay: Long, run: () -> Unit) { queue += (now + delay) to run }
        fun advance(ms: Long) {
            val until = now + ms
            while (true) {
                val next = queue.filter { it.first <= until }.minByOrNull { it.first } ?: break
                queue.remove(next)
                now = next.first
                next.second()
            }
            now = until
        }
    }

    private val system = FakeSystem()
    private val clock = Clock()
    private val watching = mutableListOf<Boolean>()
    private val focus = FocusReturn(system, clock::post, { clock.now }, { watching += it })

    @Test fun touchOnSharedDisplayIsHandedBackAfterQuiet() {
        focus.track(7, trusted = false, ownFocus = false)
        system.focused = 7 // the injected tap moved the virtual display to the top
        focus.touched(7)
        clock.advance(FocusReturn.RETURN_AFTER_MS - 1)
        assertEquals(7, system.focused)
        clock.advance(1)
        assertEquals(0, system.focused)
        val s = focus.stats()
        assertEquals(1, s.taken)
        assertEquals(1, s.returned)
        assertEquals(0, s.returnFailed)
    }

    @Test fun newInputPostponesTheReturn() {
        focus.track(7, trusted = false, ownFocus = false)
        system.focused = 7
        focus.touched(7)
        clock.advance(1_500)
        focus.touched(7)
        clock.advance(1_500)
        assertEquals(7, system.focused)
        clock.advance(500)
        assertEquals(0, system.focused)
    }

    @Test fun nothingHappensWhenTheMainScreenStillHasTheFocus() {
        focus.track(7, trusted = true, ownFocus = true)
        focus.touched(7)
        clock.advance(FocusReturn.RETURN_AFTER_MS)
        assertTrue(system.calls.isEmpty())
        assertEquals(0, focus.stats().taken)
    }

    @Test fun keyOnSharedDisplayBorrowsTheFocusThenGivesItBack() {
        focus.track(7, trusted = false, ownFocus = false)
        var focusedDuringKey: Int? = null
        val sent = focus.forKey(7) { focusedDuringKey = system.focused; true }
        assertTrue(sent)
        assertEquals(7, focusedDuringKey)
        assertEquals(1, focus.stats().lent)
        clock.advance(FocusReturn.RETURN_AFTER_MS)
        assertEquals(0, system.focused)
    }

    @Test fun keyOnDisplayWithOwnFocusDoesNotTouchTheMainScreen() {
        focus.track(7, trusted = true, ownFocus = true)
        focus.forKey(7) { true }
        assertEquals(0, system.focused)
        assertTrue(system.calls.isEmpty())
    }

    @Test fun keyOnUnknownDisplayJustRuns() {
        assertEquals(42, focus.forKey(3) { 42 })
        assertTrue(system.calls.isEmpty())
        assertEquals(0, focus.stats().inputs)
    }

    @Test fun refusedReturnIsCountedAndTheActionGoesOn() {
        focus.track(7, trusted = false, ownFocus = false)
        system.focused = 7
        system.refuse = true
        focus.touched(7)
        clock.advance(FocusReturn.RETURN_AFTER_MS)
        val s = focus.stats()
        assertEquals(1, s.taken)
        assertEquals(0, s.returned)
        assertEquals(1, s.returnFailed)
    }

    @Test fun unreadableFocusDoesNothing() {
        focus.track(7, trusted = false, ownFocus = false)
        system.focused = null
        focus.touched(7)
        clock.advance(FocusReturn.RETURN_AFTER_MS)
        assertTrue(system.calls.isEmpty())
    }

    @Test fun releasedDisplayStopsWatchingAndKeepsItsKindForStats() {
        focus.track(7, trusted = false, ownFocus = false)
        focus.untrack(7)
        assertEquals(listOf(true, false), watching)
        val s = focus.stats()
        assertEquals(false, s.trusted)
        assertEquals(false, s.ownFocus)
        system.focused = 7
        focus.hint()
        clock.advance(FocusReturn.RETURN_AFTER_MS)
        assertTrue(system.calls.isEmpty())
    }

    @Test fun statsBeforeAnyDisplayAreUnknown() {
        val s = focus.stats()
        assertNull(s.trusted)
        assertNull(s.ownFocus)
    }

    @Test fun untrustedSwitchOnlyInDebugBuilds() {
        assertTrue(ShellService.forceUntrustedDisplay(debug = true) { "1" })
        assertFalse(ShellService.forceUntrustedDisplay(debug = false) { "1" })
        assertFalse(ShellService.forceUntrustedDisplay(debug = true) { "" })
        assertFalse(ShellService.forceUntrustedDisplay(debug = true) { null })
    }

    @Test fun ownFocusOnlyForTrustedDisplaysOnAndroid14() {
        assertTrue(ShellService.hasOwnFocus(ShellService.displayFlags(34, trusted = true)))
        assertFalse(ShellService.hasOwnFocus(ShellService.displayFlags(34, trusted = false)))
        assertFalse(ShellService.hasOwnFocus(ShellService.displayFlags(33, trusted = true)))
    }
}
