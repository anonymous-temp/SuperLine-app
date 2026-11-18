package com.superline.app.cards

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.superline.app.net.SuperlineClient
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test

class CardRepositoryTest {
    @Test fun coalescesRequestsWithinPatientAndDoesNotShareAcrossPatients() = runTest {
        val sample = checkNotNull(javaClass.getResource("/superline/cards.json")).readText()
        val body = kotlinx.serialization.json.Json.parseToJsonElement(sample).let {
            (it as kotlinx.serialization.json.JsonArray).last().toString()
        }
        localServer().use { server ->
            server.enqueue(MockResponse().setBody(body))
            server.enqueue(MockResponse().setResponseCode(404))
            val api = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val id = "card_a1b2c3d4e5f6"
            val first = CardRepository("P000043", backgroundScope, api::card)
            val second = CardRepository("P000044", backgroundScope, api::card)
            val a = async { first.get(id) }
            val b = async { first.get(id) }
            assertTrue(a.await() is CardLoad.Available)
            assertEquals(a.await(), b.await())
            assertTrue(first.get(id) is CardLoad.Available)
            assertEquals(CardLoad.Missing, second.get(id))
            assertEquals(2, server.requestCount)
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/app/v1/cards/$id", request.path)
            assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
        }
    }
}
