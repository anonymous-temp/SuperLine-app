package com.superline.app.bootstrap

import java.time.OffsetDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ServerClockRepository(private val fetch: suspend () -> ServerDate) {
    private val gate = Mutex()
    @Volatile private var latest = Snapshot(null)

    suspend fun promptTime(): String? {
        val observed = latest
        return gate.withLock {
            if (latest === observed) {
                val date = try {
                    fetch()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                val line = date?.let {
                    val local = OffsetDateTime.parse(it.serverTime).atZoneSameInstant(SHANGHAI)
                    "本轮服务端日期（今天）：${it.today}，当前服务端时间：${local.toOffsetDateTime()}（上海时间）。"
                }
                latest = Snapshot(line)
            }
            latest.line
        }
    }

    private class Snapshot(val line: String?)

    private companion object {
        val SHANGHAI: ZoneId = ZoneId.of("Asia/Shanghai")
    }
}
