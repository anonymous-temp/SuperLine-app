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
        assertTrue("applicationId = \"com.superline.app\"" in gradle)
        assertTrue("namespace = \"com.wangzan101.mika\"" in gradle)
        assertTrue("applicationIdSuffix = \".dev\"" in gradle)
        assertTrue("android:name=\".a11y.MikaAccessibilityService\"" in manifest)
        assertEquals(4, Regex("""android:authorities="\$\{applicationId\}\.""").findAll(manifest).count())
        assertTrue("com.superline.app.SCHEDULE" in manifest)
        assertTrue("com.superline.app.SCHEDULE" in root.resolve(
            "app/src/main/java/com/wangzan101/mika/task/ExternalSchedule.kt"
        ).readText())
    }

    @Test fun notificationsRecognizeTheRunningPackageOnly() {
        assertTrue(NoticeFilter.isSelf("com.superline.app.dev", "com.superline.app.dev"))
        assertFalse(NoticeFilter.isSelf("com.superline.app", "com.superline.app.dev"))
        assertFalse(NoticeFilter.isSelf("com.wangzan101.mika", "com.superline.app"))
    }
}
