package com.superline.app.progress

import com.wangzan101.mika.chat.ui.StepRow
import com.wangzan101.mika.chat.ui.stepKeys
import com.wangzan101.mika.chat.ui.StepState
import org.junit.Assert.assertEquals
import org.junit.Test

class StepKeysTest {
    private fun row(step: Int, title: String) = StepRow(step, title, "", StepState.Ok)

    @Test fun aRowKeepsItsKeyWhenRowsAreAddedAroundIt() {
        val before = listOf(row(2, "点击"), row(3, "看屏幕"))
        val after = listOf(row(1, "打开 App"), row(2, "点击"), row(2, "输入文字"), row(3, "看屏幕"))
        assertEquals(listOf("2:0", "3:0"), stepKeys(before))
        assertEquals(listOf("1:0", "2:0", "2:1", "3:0"), stepKeys(after))
    }
}
