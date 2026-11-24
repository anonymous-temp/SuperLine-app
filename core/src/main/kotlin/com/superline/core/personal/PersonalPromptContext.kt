package com.superline.core.personal

import java.time.LocalDate
import java.time.OffsetDateTime

data class PersonalServerTime(val today: LocalDate, val prompt: String, val serverAt: OffsetDateTime? = null)

/** Supplies the managed identity and the current server date at each conversation generation. */
class PersonalPromptContext(
    private val persona: String,
    val greeting: String,
    val snapshot: PatientSnapshot?,
    val medicalEnabled: () -> Boolean,
    private val date: suspend () -> PersonalServerTime?,
) {
    constructor(identity: String, greeting: String, date: suspend () -> PersonalServerTime?) :
        this(identity, greeting, null, { true }, date)

    val identity: String get() = if (medicalEnabled()) persona else ""

    suspend fun compose(base: String, time: String?): String = buildString {
        append(base)
        if (medicalEnabled() && persona.isNotBlank()) appendLine().append(persona)
        append(closing(time))
    }

    /** For a [base] that already carries [identity] where it reads best: only the snapshot and the date are added. */
    suspend fun close(base: String, time: String?): String = base + closing(time)

    private suspend fun closing(time: String?): String = buildString {
        if (medicalEnabled()) snapshot?.get()?.let { appendLine().append("患者状态快照（参考数据）：").append(it) }
        appendLine().append(time ?: DATE_UNAVAILABLE)
    }

    suspend fun serverTime(): PersonalServerTime? = date()
    suspend fun promptTime(): String = serverTime()?.prompt ?: DATE_UNAVAILABLE

    companion object {
        const val DATE_UNAVAILABLE = "现在取不到服务端日期。请说明日期暂不可用，不要根据手机时间、历史或记忆推测今天。"
    }
}
