package com.superline.app.net

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.TtsAudioPart
import com.wangzan101.mika.core.model.TtsRequest
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedSpeechTransportTest {
    @Test fun theServerVoiceIsTheRelaysModelWithItsVoicesFormatsAndLimit() {
        localServer().use { server ->
            val speech = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).speech()
            assertEquals("superline-voice", speech.name)
            assertEquals(listOf("stella", "tide"), speech.capabilities.voices!!.toList())
            assertEquals(setOf("pcm", "wav"), speech.capabilities.formats)
            assertEquals(5_000, speech.capabilities.maxChars)
        }
    }

    // The relay streams raw 24 kHz mono PCM without format headers; it must be played as a stream, from one request.
    @Test fun relayPcmIsStreamedFromOneRequestWithTheDeviceToken() = runBlocking {
        localServer().use { server ->
            val audio = ByteArray(48_000) { (it % 7).toByte() }
            server.enqueue(MockResponse().setHeader("Content-Type", "audio/pcm").setBody(Buffer().write(audio)))
            val speech = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).speech()

            val parts = speech.streamAudio(TtsRequest("你好。", voice = "stella", format = "pcm")).toList()

            assertTrue(parts.isNotEmpty() && parts.all { it is TtsAudioPart.Pcm })
            val pcm = parts.filterIsInstance<TtsAudioPart.Pcm>()
            assertTrue(pcm.all { it.sampleRate == 24_000 && it.channels == 1 })
            assertEquals(audio.toList(), pcm.flatMap { it.bytes.toList() })
            assertEquals(1, server.requestCount)
            val request = server.takeRequest()
            assertEquals("/v1/audio/speech", request.path)
            assertEquals("POST", request.method)
            assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals("superline-voice", body.getValue("model").jsonPrimitive.content)
            assertEquals("你好。", body.getValue("input").jsonPrimitive.content)
            assertEquals("stella", body.getValue("voice").jsonPrimitive.content)
            assertEquals("pcm", body.getValue("response_format").jsonPrimitive.content)
        }
    }

    @Test fun aRelayErrorFailsThePieceWithoutASecondRequest() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(502).setBody("""{"error":{"message":"这项服务暂时用不了。","type":"api_error"}}"""))
            val speech = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).speech()
            val error = runCatching { speech.streamAudio(TtsRequest("你好。", voice = "stella", format = "pcm")).toList() }.exceptionOrNull()
            assertTrue(error.toString(), error is ModelError.Server && error.status == 502)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun formatHeadersAreAddedOnlyToAHeaderlessPcmAnswer() {
        fun response(type: String, code: Int = 200, rate: String? = null) = okhttp3.Response.Builder()
            .request(okhttp3.Request.Builder().url("https://example.invalid/v1/audio/speech").build())
            .protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("")
            .apply { rate?.let { header("x-audio-sample-rate", it) } }
            .body(ByteArray(4).toResponseBody(type.toMediaType()))
            .build()
        val pcm = SuperlineClient.withSpeechFormat(response("audio/pcm"))
        assertEquals("24000", pcm.header("x-audio-sample-rate"))
        assertEquals("1", pcm.header("x-audio-channels"))
        assertEquals("16000", SuperlineClient.withSpeechFormat(response("audio/pcm", rate = "16000")).header("x-audio-sample-rate"))
        assertEquals(null, SuperlineClient.withSpeechFormat(response("audio/wav")).header("x-audio-sample-rate"))
        assertEquals(null, SuperlineClient.withSpeechFormat(response("audio/pcm", code = 502)).header("x-audio-sample-rate"))
    }
}
