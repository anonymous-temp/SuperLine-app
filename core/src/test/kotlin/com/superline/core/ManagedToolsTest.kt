package com.superline.core

import com.wangzan101.mika.core.assembly.DEVICE_SHELL_TOOLS
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.tool.FakeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a host that refuses device shell commands offers: neither the tool nor anything that points at it. */
class ManagedToolsTest {
    @Test fun systemCommandIsNeitherOfferedNorDescribed() {
        for (offered in listOf(true, false)) {
            val tools = toolDispatcher(FakeScreen(), systemCommands = offered)
            val specs = tools.offeredNow(all = true)
            assertEquals(offered, specs.any { it.name == "phone_system_command" })
            val sections = tools.promptSections(specs, all = true).joinToString("\n")
            assertTrue("phone_gesture" in sections)
            assertEquals(offered, "phone_system_command" in sections)
            assertFalse("<!-- needs" in sections)
        }
    }

    @Test fun skillsThatDependOnAShellToolAreLeftOut() {
        val bundled = GuideCatalog.loadBundled()
        val managed = bundled.withoutSkillsUsing(DEVICE_SHELL_TOOLS)
        assertEquals(listOf("app-functions"), (bundled.items - managed.items.toSet()).map { it.name })
        assertTrue(managed.items.any { it.kind == "app" })
        assertTrue(managed.view("skill:app-functions") !is com.wangzan101.mika.core.learn.knowledge.GuideView.Found)
    }
}
