package com.superline.app.bootstrap

import com.superline.core.personal.PersonalServerTime
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ServerClockRepository(private val fetch: suspend () -> ServerDate) {
    private val gate = Mutex()
    @Volatile private var latest = Snapshot(null)

    suspend fun promptTime(): String? = serverTime()?.prompt

    suspend fun serverTime(): PersonalServerTime? {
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
                    val local = OffsetDateTime.parse(it.serverTime).atZoneSameInstant(SHANGHAI).toOffsetDateTime()
                    PersonalServerTime(LocalDate.parse(it.today),
                        "本轮服务端日期（今天）：${it.today}，当前服务端时间：$local（上海时间）。", local)
                }
                latest = Snapshot(line)
            }
            latest.time
        }
    }

    private class Snapshot(val time: PersonalServerTime?)

    private companion object {
        val SHANGHAI: ZoneId = ZoneId.of("Asia/Shanghai")
    }
}
