package com.wangzan101.mika.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 前台派活时附的补充说明随开始任务的请求交给服务;不附就不带这一项。 */
class TaskServiceBriefTest {
    @Test fun startCarriesBrief() {
        val extras = TaskService.startExtras("订明早的票", conversationId = "c1", messageId = null, brief = "x").toMap()
        assertEquals("x", extras[TaskService.EXTRA_BRIEF])
        assertEquals("订明早的票", extras[TaskService.EXTRA_GOAL])
        assertEquals("c1", extras[TaskService.EXTRA_CONVERSATION])
        assertFalse(TaskService.EXTRA_MESSAGE_ID in extras)
        val plain = TaskService.startExtras("订票", conversationId = null, messageId = null, brief = null).toMap()
        assertFalse(TaskService.EXTRA_BRIEF in plain)
        assertFalse(TaskService.EXTRA_CONVERSATION in plain)
        assertFalse(TaskService.EXTRA_DELEGATED in plain)
        assertFalse(TaskService.EXTRA_ATTENDANCE in plain)
    }

    // superline: A step on the shared cloud phone says nobody is at the phone; a task on the person's own phone does not.
    @Test fun aCloudStepStartsUnattended() {
        val step = TaskService.startExtras("查京东上这款血糖仪的价格", "c1", null, brief = "x", delegated = true, unattended = true).toMap()
        assertEquals("Unattended", step[TaskService.EXTRA_ATTENDANCE])
        val own = TaskService.startExtras("查京东上这款血糖仪的价格", "c1", null, brief = "x", delegated = true).toMap()
        assertFalse(TaskService.EXTRA_ATTENDANCE in own)
    }

    // superline: The managed chat's own phone tasks are marked; everything else starts as before.
    @Test fun aTaskTheManagedChatDelegatedIsMarked() {
        val extras = TaskService.startExtras("在美团外卖买烤串", "c1", null, brief = "只在手机上办", delegated = true).toMap()
        assertEquals("1", extras[TaskService.EXTRA_DELEGATED])
        assertEquals("在美团外卖买烤串", extras[TaskService.EXTRA_GOAL])
        assertEquals("只在手机上办", extras[TaskService.EXTRA_BRIEF])
    }
}
