package com.superline.app.inbox

import com.superline.app.bootstrap.FAKE_TOKEN
import com.superline.app.bootstrap.localServer
import com.superline.app.bootstrap.loopbackUrl
import com.superline.app.net.SuperlineClient
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class InboxApiTest {
    @Test fun sendsAuthenticatedLongPollAndAcceptsEmptyAck() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"messages":[],"server_time":"2026-11-20T08:30:00+08:00"}"""))
            server.enqueue(MockResponse().setResponseCode(204))
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            assertTrue(client.inbox(17).messages.isEmpty())
            client.ackInbox(17)
            val poll = server.takeRequest()
            assertEquals("GET", poll.method)
            assertEquals("/app/v1/inbox?since=17&wait=25", poll.path)
            assertEquals("Bearer $FAKE_TOKEN", poll.getHeader("Authorization"))
            val ack = server.takeRequest()
            assertEquals("POST", ack.method)
            assertEquals("/app/v1/inbox/17/ack", ack.path)
            assertEquals("Bearer $FAKE_TOKEN", ack.getHeader("Authorization"))
        }
    }

    @Test fun cancellingPendingLongPollDoesNotWaitForServerWindow() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val poll = launch(start = CoroutineStart.UNDISPATCHED) { client.inbox(0) }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(3, TimeUnit.SECONDS) })
            withTimeout(1000) { poll.cancelAndJoin() }
            assertTrue(poll.isCancelled)
        }
    }
}
