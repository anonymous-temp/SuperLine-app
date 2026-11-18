package com.superline.app.confirm

import com.superline.core.mcp.confirmationToken
import com.wangzan101.mika.record.RunStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class R2ProbeTaskPrivacyTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun persistedTaskSummaryRedactsSyntheticCredential() {
        val store = RunStore(tmp.root, { null }, 1, { 1L }, { null })
        val marker = "cfm_" + "X".repeat(32)
        val handle = store.open("测试备注 $marker")
        handle.close()
        val summary = store.summary(handle.runId)
        assertNotNull(summary)
        assertFalse("Confirmation-shaped text in the stored task summary",
            confirmationToken.containsMatchIn(checkNotNull(summary).goal))
    }
}
