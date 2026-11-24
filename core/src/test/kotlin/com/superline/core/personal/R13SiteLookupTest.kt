package com.superline.core.personal

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R13 (patient chat walk 11-24): "上临江医院网站看看…还有号吗？" went to a records read instead of the browser. */
class R13SiteLookupTest {
    private val today = LocalDate.of(2026, 11, 24)

    @Test fun lookingAtANamedSiteIsABrowserTaskEvenWhenItAsks() {
        for (words in listOf(
            "上临江医院网站看看，泌尿外科周四上午还有号吗？网址 https://example.org/hospital/",
            "上临江医院网站看看泌尿外科周四上午还有没有号",
            "去医院官网看看泌尿外科的门诊时间",
        )) {
            assertTrue(words, PatientActions.browserTask(words))
            assertFalse(words, PatientActions.blocked(words))
            val intent = PatientActions.parse("u", words, today).single()
            assertEquals(words, "delegate_task", intent.tool)
            assertTrue(words, PatientActions.directTask(words))
        }
    }

    @Test fun aPastVisitOrAQuestionAboutItIsNotARequestToLook() {
        for (words in listOf("上次在医院网站看到的那个试验我能参加吗？", "上午去医院网站看过了吗？", "你在医院网站看到什么了？")) {
            assertFalse(words, PatientActions.browserTask(words))
        }
    }
}
