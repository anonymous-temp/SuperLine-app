package com.superline.app.composer

import com.superline.app.voice.VoiceDraft
import com.wangzan101.mika.voice.HoldToTalk
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.SpeechSession
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class ComposerTest {
    private class Session : SpeechSession {
        override val events = emptyFlow<SpeechEvent>()
        override val live = true
        override val finishShortCapture = true
        var releases = 0
        var cancels = 0
        override fun release() { releases++ }
        override fun cancel() { cancels++ }
    }

    private val hold = HoldToTalk(clock = { 2000 }, deferTerminalUntilRelease = true)

    @Test fun voiceAndTextModesFollowDraftAndShowSendOnlyForText() {
        assertEquals(ComposerLayout.Voice, ComposerLayout.Voice.forDraft(""))
        assertEquals(ComposerLayout.Text, ComposerLayout.Text.forDraft(""))
        assertEquals(ComposerLayout.Text, ComposerLayout.Voice.forDraft("保留的文字"))
        assertEquals(ComposerLayout.Voice, ComposerLayout.Voice.forDraft(""))
        assertFalse(composerShowsSend(""))
        assertFalse(composerShowsSend(" \n"))
        assertTrue(composerShowsSend("发送文字"))
    }

    @Test fun swipeCancelsEvenAfterAnEarlyResult() {
        val session = Session()
        hold.press(session)
        hold.onEvent(SpeechEvent.Partial("测试", "识别"))
        hold.aim(composerCancelsVoice(82f, 80f), send = true)
        hold.release()
        assertEquals(1, session.cancels)
        assertEquals(0, session.releases)
        hold.onEvent(SpeechEvent.Final("测试识别"))
        assertEquals(HoldToTalk.State.Idle, hold.state.value)

        hold.press(Session())
        hold.onEvent(SpeechEvent.Failed(SpeechFailure.Incomplete, "保留的中间文字"))
        assertTrue((hold.state.value as HoldToTalk.State.Listening).ended)
        hold.aim(composerCancelsVoice(80f, 80f), send = true)
        hold.release()
        assertEquals(HoldToTalk.State.Idle, hold.state.value)
    }

    @Test fun releaseWaitsForFinalResultAndLateDuplicateIsIgnored() {
        val session = Session()
        hold.press(session)
        hold.onEvent(SpeechEvent.Partial("准备", "发送"))
        assertTrue(hold.state.value is HoldToTalk.State.Listening)
        hold.aim(composerCancelsVoice(8f, 80f), send = true)
        hold.release()
        hold.release()
        assertEquals(1, session.releases)
        assertTrue(hold.state.value is HoldToTalk.State.Listening)
        hold.onEvent(SpeechEvent.Final("最终结果"))
        assertEquals(HoldToTalk.State.Done("最终结果", send = true), hold.state.value)
        hold.reset()
        hold.onEvent(SpeechEvent.Final("重复结果"))
        assertEquals(HoldToTalk.State.Idle, hold.state.value)

        hold.press(Session())
        hold.onEvent(SpeechEvent.Final("先到的最终结果"))
        assertTrue(hold.state.value is HoldToTalk.State.Listening)
        hold.aim(cancel = false, send = true)
        hold.release()
        assertEquals(HoldToTalk.State.Done("先到的最终结果", send = true), hold.state.value)
    }

    @Test fun interruptedRecognitionOnlyFillsTheEditorWithPartialText() {
        hold.press(Session())
        hold.aim(cancel = false, send = true)
        hold.release()
        hold.onEvent(SpeechEvent.Failed(SpeechFailure.Incomplete, "未完成"))
        val problem = hold.state.value as HoldToTalk.State.Problem
        assertEquals(SpeechFailure.Incomplete, problem.why)
        assertEquals("未完成", problem.preview)
        assertEquals(ComposerLayout.Text, ComposerLayout.Voice.forDraft(problem.preview))
    }

    @Test fun captureLimitStopsRecordingAndKeepsTheFinalResultCancellable() {
        var time = 0L
        val limited = HoldToTalk(clock = { time }, maxMs = 1000, deferTerminalUntilRelease = true)
        val session = Session()
        limited.press(session)
        time = 1000
        limited.tick()
        limited.tick()
        assertEquals(1, session.releases)
        limited.onEvent(SpeechEvent.Converting)
        limited.onEvent(SpeechEvent.Final("提前结束"))
        assertTrue((limited.state.value as HoldToTalk.State.Listening).ended)
        limited.aim(cancel = true, send = true)
        limited.release()
        assertEquals(HoldToTalk.State.Idle, limited.state.value)
    }

    @Test fun dictationInsertsAtTheRecordedCursorWithoutReplacingEitherSide() {
        val insertion = VoiceDraft("原文尾部", 2)
        hold.press(Session())
        hold.release()
        hold.onEvent(SpeechEvent.Final("新增"))
        val result = hold.state.value as HoldToTalk.State.Done
        assertFalse(result.send)
        assertEquals("原文新增尾部", insertion.withSpeech(result.text))
        assertEquals(4, insertion.cursorAfter(result.text))
    }

    @Test fun quickActionsDispatchCameraFillAndSendWithTheConfiguredText() {
        val record = """{"complete":true}"""
        val bootstrap = """{"medical_layer":{"quick_actions":[
            {"id":"photo","label":"拍照","action":"camera"},
            {"id":"draft","label":"草稿","action":"fill","text":"填入"},
            {"id":"go","label":"提交","action":"send","text":"直发"}
        ],"persona":"unused"},"documents":{"upload_url":"https://example.test/app/v1/uploads"},"model":{"api_key":"ignored"}}"""
        val saved = ComposerBootstrap.addToRecord(Json.parseToJsonElement(record).jsonObject,
            Json.parseToJsonElement(bootstrap).jsonObject)
        assertTrue(ComposerBootstrap.hasProjection(saved.toString()))
        assertFalse(saved.toString().contains("unused"))
        assertFalse(saved.toString().contains("ignored"))
        val settings = ComposerBootstrap.decode(saved.toString())
        assertEquals("https://example.test/app/v1/uploads", settings.uploadUrl)
        val dispatched = mutableListOf<String>()
        settings.quickActions.forEach {
            it.action.dispatch({ dispatched += "camera" }, { dispatched += "fill:$it" }, { dispatched += "send:$it" })
        }
        assertEquals(listOf("camera", "fill:填入", "send:直发"), dispatched)
    }

    @Test fun missingOrMalformedActionsUseContractDefaultsAndDisabledLayerShowsNone() {
        val empty = ComposerBootstrap.decode(null)
        assertTrue(empty.medicalEnabled)
        assertEquals(
            listOf(
                QuickAction("lab_photo", "拍化验单", QuickAction.Action.Camera),
                QuickAction("checkin", "今天打卡", QuickAction.Action.Fill("今天打卡：")),
                QuickAction("booking", "约检查", QuickAction.Action.Fill("帮我约")),
                QuickAction("news", "新进展", QuickAction.Action.Send("最近有什么和我有关的新进展？")),
                QuickAction("trials", "找试验", QuickAction.Action.Send("有没有适合我的临床试验？")),
            ),
            empty.quickActions,
        )
        assertEquals(empty.quickActions, ComposerBootstrap.decode("""{"complete":true,"medical_layer":{"quick_actions":[{}]}}""").quickActions)
        assertTrue(ComposerBootstrap.decode("""{"complete":true,"medical_layer":{"quick_actions":[]}}""").quickActions.isEmpty())
        val disabled = ComposerBootstrap.decode("""{"complete":true,"medical_layer":{"enabled":false}}""")
        assertFalse(disabled.medicalEnabled)
        assertTrue(disabled.quickActions.isEmpty())
    }

    @Test fun composerUsesTypedMedicalSwitchAndStillReadsLegacyRecords() {
        val record = """{"complete":true,"config":{"medical_layer":{"enabled":false}}}"""
        val bootstrap = """{"medical_layer":{"enabled":true,"quick_actions":[]}}"""
        val saved = ComposerBootstrap.addToRecord(Json.parseToJsonElement(record).jsonObject,
            Json.parseToJsonElement(bootstrap).jsonObject)
        assertEquals("""{"quick_actions":[]}""", saved["medical_layer"].toString())
        assertFalse(ComposerBootstrap.decode(saved.toString()).medicalEnabled)
        assertTrue(ComposerBootstrap.decode("""{"complete":true,"config":{"medical_layer":{}},
            "medical_layer":{"enabled":false}}""").medicalEnabled)
    }

    @Test fun readAloudTogglesAndStaleCompletionDoesNotStopTheNextReply() {
        val plays = mutableListOf<Pair<String, String>>()
        var stops = 0
        val playback = ReplyPlayback({ id, text -> plays += id to text }, { stops++ })
        playback.toggle("reply-a", "甲")
        assertEquals("reply-a", playback.activeId)
        playback.toggle("reply-a", "甲")
        assertNull(playback.activeId)
        assertEquals(1, stops)
        playback.toggle("reply-b", "乙")
        assertFalse(playback.complete(plays.first().first))
        assertEquals("reply-b", playback.activeId)
        assertTrue(playback.complete(plays.last().first))
        assertNull(playback.activeId)
        assertEquals(listOf("甲", "乙"), plays.map { it.second })
        assertEquals(listOf("中文", "😀朗", "读"), speechChunks("中文😀朗读", 3))
    }
}
