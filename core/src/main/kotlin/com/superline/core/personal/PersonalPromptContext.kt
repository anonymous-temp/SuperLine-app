package com.superline.core.personal

import java.time.LocalDate
import java.time.OffsetDateTime

data class PersonalServerTime(val today: LocalDate, val prompt: String, val serverAt: OffsetDateTime? = null)

/** Supplies the managed identity and the current server date at each conversation generation. */
class PersonalPromptContext(
    val identity: String,
    val greeting: String,
    private val date: suspend () -> PersonalServerTime?,
) {
    suspend fun serverTime(): PersonalServerTime? = date()
    suspend fun promptTime(): String = serverTime()?.prompt ?: DATE_UNAVAILABLE

    companion object {
        const val DATE_UNAVAILABLE = "现在取不到服务端日期。请说明日期暂不可用，不要根据手机时间、历史或记忆推测今天。"
    }
}
