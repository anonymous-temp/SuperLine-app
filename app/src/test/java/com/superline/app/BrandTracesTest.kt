package com.superline.app

import org.junit.Assert.assertTrue
import org.junit.Test

class BrandTracesTest {
    @Test fun managedEntryPointsHideUpstreamPromotionsAndUpdates() {
        val source = projectRoot().resolve("app/src/main/java/com/wangzan101/mika")
        val empty = source.resolve("chat/ui/ChatEmptyState.kt").readText()
        val about = source.resolve("about/ui/AboutScreen.kt").readText()
        val activity = source.resolve("ui/MainActivity.kt").readText()

        // The stock copy and supported actions remain present for the upstream variant.
        assertTrue(empty.contains("featured?.takeIf { !managed"))
        assertTrue(about.contains("if (Product.UPSTREAM_UPDATES)"))
        assertTrue(activity.contains("if (Product.UPSTREAM_UPDATES)"))
    }
}
