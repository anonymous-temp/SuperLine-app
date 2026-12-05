package com.superline.core.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

/** Cloud errands (docs/design/cloud-local-phones.md): the handover, a step as the person follows it, and the executor's inbox. */
class CloudErrandTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test fun aHandoverKeepsItsWordsAndDropsUnsafeLinksAndBadShapes() {
        val handover = checkNotNull(CloudHandover.parse(json("""{"summary":"评分最高的是老王烤串","extra":1,
            "found":[{"title":"老王烤串","detail":"4.9 分\n人均 60","link":"imeituan://www.meituan.com/shop?id=1"},
                     {"title":"小李串店","link":"javascript:alert(1)"},"阿强烧烤",{"detail":"无名"},7],
            "continue":{"app":"美团外卖","link":"intent://x#Intent;end","path":"美团外卖 › 搜索「老王烤串」"}}""")))
        assertEquals("评分最高的是老王烤串", handover.summary)
        assertEquals(listOf(
            CloudHandover.Found("老王烤串", "4.9 分 人均 60", "imeituan://www.meituan.com/shop?id=1"),
            CloudHandover.Found("小李串店"), CloudHandover.Found("阿强烧烤")), handover.found)
        assertEquals(CloudHandover.Continue(app = "美团外卖", path = "美团外卖 › 搜索「老王烤串」"), handover.proceed)
        assertEquals("评分最高的是老王烤串\n· 老王烤串：4.9 分 人均 60\n· 小李串店\n· 阿强烧烤", handover.displayText())
        // The wire shape goes back unchanged through parse.
        assertEquals(handover, CloudHandover.parse(handover.toJson()))
        assertNull(CloudHandover.parse(json("""{"summary":"","found":[],"continue":{}}""")))
        assertNull(CloudHandover.parse(Json.parseToJsonElement("[]")))
        assertEquals(10, CloudHandover.parse(json("""{"found":[${(1..12).joinToString(",") { "\"店$it\"" }}]}"""))?.found?.size)
    }

    @Test fun theFinalReplyIsSplitIntoItsWordsAndTheTrailingHandover() {
        val reply = """
            找到三家评分高的烤串店，老王烤串评分最高。
            ```json
            {"summary":"老王烤串评分最高","found":[{"title":"老王烤串","link":"https://h5.waimai.meituan.com/shop/1"}],"continue":{"app":"美团外卖"}}
            ```
        """.trimIndent()
        val (text, handover) = CloudHandover.split(reply)
        assertEquals("找到三家评分高的烤串店，老王烤串评分最高。", text)
        assertEquals("https://h5.waimai.meituan.com/shop/1", handover?.found?.single()?.link)
        assertEquals("美团外卖", handover?.proceed?.app)
        // Braces in the words before the object, and a reply with no object at all.
        val (words, braced) = CloudHandover.split("规则{不是 JSON}写在这里。\n{\"summary\":\"好了\"}")
        assertEquals("规则{不是 JSON}写在这里。", words)
        assertEquals("好了", braced?.summary)
        assertEquals("没找到合适的店。" to null, CloudHandover.split("没找到合适的店。"))
        assertEquals("先这样 {\"summary\":\"x\"} 后面还有话" to null, CloudHandover.split("先这样 {\"summary\":\"x\"} 后面还有话"))
    }

    @Test fun aStepIsFollowedFromTheServersReadings() {
        val queued = CloudErrandView.decode(json("""{"errand":{"id":"err_0123456789abcdef","status":"queued","title":"找烤串店",
            "events":[],"queue_position":2,"frame_seq":0,"created_at":"2026-12-02T10:00:00+08:00"}}"""))
        assertEquals("queued", queued.taskStatus())
        assertEquals("云手机正忙，前面还有 2 件，轮到就开始", queued.progressLine())
        val running = queued.merge(CloudErrandView.decode(json("""{"errand":{"id":"err_0123456789abcdef","status":"running",
            "title":"找烤串店","events":[{"seq":1,"at":"x","title":"打开浏览器"},{"seq":2,"at":"x","title":"搜索烤串"}],"frame_seq":3}}""")))
        val more = running.merge(CloudErrandView.decode(json("""{"errand":{"id":"err_0123456789abcdef","status":"running",
            "title":"找烤串店","events":[{"seq":2,"at":"x","title":"搜索烤串"},{"seq":3,"at":"x","title":"比较评分"}]}}""")))
        assertEquals(listOf("打开浏览器", "搜索烤串", "比较评分"), more.events.map { it.title })
        assertEquals(3, more.lastSeq)
        assertEquals("running", more.taskStatus())
        assertEquals("在云手机上：比较评分", more.progressLine())
        assertFalse(more.terminal)
        val done = CloudErrandView.decode(json("""{"errand":{"id":"err_0123456789abcdef","status":"completed","title":"找烤串店",
            "events":[],"result":"找到了三家。","handover":{"summary":"老王烤串评分最高","found":["老王烤串"],"continue":{}}}}"""))
        assertTrue(done.terminal)
        assertEquals("老王烤串评分最高\n· 老王烤串", done.resultText())
        assertEquals("找到了三家。", done.copy(handover = null).resultText())
        fun failed(reason: String?, result: String? = null) = done.copy(status = "failed", reason = reason, result = result, handover = null)
        assertEquals("云手机上这一步超过了时间，没办完。", failed("time_limit").resultText())
        assertEquals("云手机没接上，这一步没办成。", failed("executor_lost").resultText())
        assertEquals("页面打不开", failed("executor_failed", "页面打不开").resultText())
        assertEquals("cancelled", done.copy(status = "cancelled").taskStatus())
        assertEquals("云手机上那一步停了。", done.copy(status = "cancelled").resultText())
        assertThrows(IllegalArgumentException::class.java) {
            CloudErrandView.decode(json("""{"errand":{"id":"card_0123456789ab","status":"running"}}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudErrandView.decode(json("""{"errand":{"id":"err_0123456789abcdef","status":"done"}}"""))
        }
    }

    @Test fun anExecutorReadsItsStepAndOnlyErrandRowsOfItsInbox() {
        val step = CloudStep.decode(json("""{"step":{"id":"err_0123456789abcdef","goal":"在网页上比较三家烤串店","title":"比烤串店",
            "brief":"我在云手机上办","limit_s":600,"remaining_s":590,"frame":{"interval_ms":1000,"max_edge":480,"quality":50}}}"""))
        assertEquals(CloudStep("err_0123456789abcdef", "在网页上比较三家烤串店", "比烤串店", "我在云手机上办", 600, 590,
            CloudStep.FrameSpec(1000, 480, 50)), step)
        val brief = step.executorBrief()
        assertTrue(brief.startsWith(step.brief))
        assertTrue("不安装或卸载 App" in brief)
        assertTrue("不点「不允许」" in brief)
        assertTrue("用一两句大白话" in brief)
        assertThrows(IllegalArgumentException::class.java) {
            CloudStep.decode(json("""{"step":{"id":"err_0123456789abcdef","goal":"","limit_s":600,"remaining_s":1}}"""))
        }
        val rows = ExecutorInbox.decode(json("""{"messages":[
            {"id":3,"kind":"errand_step","card":"err_0123456789abcdef","speak":"x","priority":"normal"},
            {"id":1,"kind":"news","card":"card_0123456789ab"},
            {"id":2,"kind":"errand_step","card":"card_0123456789ab"},
            {"id":"4","kind":"errand_step","card":"err_0123456789abcdef"},
            {"id":5,"kind":"something_new"}]}"""))
        assertEquals(listOf(ExecutorInboxRow(1, null), ExecutorInboxRow(2, null), ExecutorInboxRow(3, "err_0123456789abcdef"),
            ExecutorInboxRow(5, null)), rows)
    }
}
