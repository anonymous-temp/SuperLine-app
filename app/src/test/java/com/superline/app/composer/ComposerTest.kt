package com.superline.app.composer

import com.superline.app.voice.VoiceDraft
import com.superline.app.bootstrap.*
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
        val wire = """{"quick_actions":[{"id":"photo","label":"拍照","action":"camera"},
            {"id":"fill","label":"记录","action":"fill","text":"填入"},
            {"id":"send","label":"开始","action":"send","text":"直发"},
            {"id":"invalid","label":"无效","action":"unknown"}]}"""
        val layer = decodeMedicalLayer(Json.parseToJsonElement(wire).jsonObject)
        val dispatched = mutableListOf<String>()
        layer.quickActions.forEach {
            it.dispatch({ dispatched += "camera" }, { dispatched += "fill:$it" }, { dispatched += "send:$it" })
        }
        assertEquals(listOf("camera", "fill:填入", "send:直发"), dispatched)
    }

    @Test fun missingOrMalformedActionsUseContractDefaultsAndDisabledLayerShowsNone() {
        val defaults = ManagedConfig.quickActions(null, true)
        assertEquals(listOf("lab_photo", "checkin", "booking", "news", "trials"), defaults.map { it.id })
        assertEquals(defaults, decodeMedicalLayer(Json.parseToJsonElement("""{"quick_actions":[{}]}""").jsonObject).quickActions)
        assertTrue(decodeMedicalLayer(Json.parseToJsonElement("""{"quick_actions":[]}""").jsonObject).quickActions.isEmpty())
        assertTrue(ManagedConfig.quickActions(null, false).isEmpty())
    }

    @Test fun composerUsesTypedMedicalSwitchAndStillReadsLegacyRecords() {
        val legacy = """{"scope":"scope","complete":true,"config":{
            "patient":{"id":"P000043","alias":"周叔"},"assistant":{"personaPrompt":"问候"},
            "model":{"baseUrl":"https://example.test/v1","main":"deepseek-flash","options":[]},
            "mcp":{"url":"https://example.test/mcp","allowLocalHttp":false,"trustReadonly":true},
            "pages":{"trajectory":"","memory":"","foryou":""},
            "clock":{"today":"2026-11-20","serverTime":"2026-11-20T10:00:00+08:00"},
            "medical_layer":{"enabled":false}},
            "medical_layer":{"enabled":true,"quick_actions":[]},
            "documents":{"upload_url":"https://example.test/app/v1/uploads"}}"""
        val record = decodeBootstrapRecord(legacy)
        val layer = checkNotNull(record.config.medicalLayer)
        assertFalse(layer.enabled)
        assertEquals("/app/v1/snapshot", layer.snapshotUrl)
        assertTrue(layer.quickActions.isEmpty())
        assertEquals("https://example.test/app/v1/uploads", record.config.documents?.uploadUrl)
        val migrated = Json.parseToJsonElement(encodeBootstrapRecord(record)).jsonObject
        assertFalse(migrated.containsKey("medical_layer"))
        assertFalse(migrated.containsKey("documents"))
        assertEquals(record, decodeBootstrapRecord(migrated.toString()))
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
