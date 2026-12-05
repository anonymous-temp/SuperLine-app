package com.superline.app

import org.junit.Assert.assertTrue
import org.junit.Test

class BrandTracesTest {
    @Test fun managedEntryPointsHideUpstreamPromotionsAndUpdates() {
        val source = projectRoot().resolve("app/src/main/java/com/wangzan101/mika")
        val empty = source.resolve("chat/ui/EmptyIdeas.kt").readText()
        val about = source.resolve("about/ui/AboutScreen.kt").readText()
        val activity = source.resolve("ui/MainActivity.kt").readText()

        // Mika's promotion cards stay off in every build; updates keep their upstream switch.
        assertTrue(empty.contains("ChatCopy.promos.takeIf { com.superline.app.Product.UPSTREAM_PROMOS"))
        assertTrue(!Product.UPSTREAM_PROMOS)
        assertTrue(about.contains("if (Product.UPSTREAM_UPDATES)"))
        assertTrue(activity.contains("if (Product.UPSTREAM_UPDATES)"))
    }
}
