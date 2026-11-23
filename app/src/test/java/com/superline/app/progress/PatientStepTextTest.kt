package com.superline.app.progress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PatientStepTextTest {
    @Test fun stepResultsUseThreePlainWords() {
        assertEquals("没成", PatientStepText.result("出错:参数不对", failed = true, effective = false))
        assertEquals("好了", PatientStepText.result("生效", failed = false, effective = true))
        assertEquals("完成", PatientStepText.result("完成", failed = false, effective = false))
        assertNull(PatientStepText.result(null, failed = false, effective = false))
    }

    @Test fun packageNamesStayOutOfTheDefaultStepLine() {
        assertNull(PatientStepText.target("com.android.deskclock"))
        assertNull(PatientStepText.target(" com.tencent.mm "))
        assertNull(PatientStepText.target("  "))
        assertEquals("时钟", PatientStepText.target("时钟"))
        assertEquals("设置 10 分钟", PatientStepText.target("设置 10 分钟"))
    }

    @Test fun workingAndQueuedWordsAreShort() {
        assertEquals("正在办", PatientProgressText.WORKING)
    }
}
