package com.superline.app.net

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class IdleConnectionTest {
    @Test fun apiCallsDoNotReuseASocketTheServerClosedWhileIdle() = runBlocking {
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val body = """{"today":"2026-11-18","server_time":"2026-11-18T19:00:00+08:00"}"""
            // The real server closes idle keep-alive sockets after 5 s without a Connection: close header.
            repeat(3) { server.enqueue(MockResponse().setBody(body).setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)) }
            val client = SuperlineClient(server.url("/").toString(), { "fake-device" })
            repeat(3) {
                assertEquals("2026-11-18", client.today().today)
                Thread.sleep(150)
            }
            assertEquals(3, server.requestCount)
        }
    }
}
