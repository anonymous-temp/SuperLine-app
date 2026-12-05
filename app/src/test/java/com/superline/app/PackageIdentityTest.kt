package com.superline.app

import com.wangzan101.mika.core.proactive.NoticeFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageIdentityTest {
    @Test fun providerAuthoritiesFollowApplicationIdAndScheduleActionMatches() {
        val root = projectRoot()
        val manifest = root.resolve("app/src/main/AndroidManifest.xml").readText()
        val gradle = root.resolve("app/build.gradle.kts").readText()
        assertTrue("applicationId = superlineApplicationId" in gradle)
        assertTrue("\"com.superline.mobile\" else \"com.superline.app\"" in gradle)
        assertTrue("namespace = \"com.wangzan101.mika\"" in gradle)
        assertTrue("applicationIdSuffix = \".dev\"" in gradle)
        assertTrue("android:name=\".a11y.MikaAccessibilityService\"" in manifest)
        val authorities = Regex("""android:authorities="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("webfiles", "videoplay", "attachfiles", "reportfiles", "miniappfiles", "updatefiles", "helper", "shizuku")
            .map { "\${applicationId}.$it" }.toSet(), authorities)
        assertTrue("android:name=\"\${superlineScheduleAction}\"" in manifest)
        assertEquals(com.wangzan101.mika.BuildConfig.APPLICATION_ID.removeSuffix(".dev").removeSuffix(".logs") + ".SCHEDULE",
            com.wangzan101.mika.BuildConfig.SUPERLINE_SCHEDULE_ACTION)
        assertTrue("BuildConfig.SUPERLINE_SCHEDULE_ACTION" in root.resolve(
            "app/src/main/java/com/wangzan101/mika/task/ExternalSchedule.kt"
        ).readText())
    }

    @Test fun notificationsRecognizeTheRunningPackageOnly() {
        assertTrue(NoticeFilter.isSelf("com.superline.app.dev", "com.superline.app.dev"))
        assertFalse(NoticeFilter.isSelf("com.superline.app", "com.superline.app.dev"))
        assertFalse(NoticeFilter.isSelf("com.wangzan101.mika", "com.superline.app"))
    }
}
