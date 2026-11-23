package com.superline.app.memory

import com.superline.core.personal.PersonalOutboxTurn

/**
 * One-off requests (alarms, reminders, bookings, phone chores) are errands, not facts about the patient.
 * They are not sent to the server's automatic memory extraction; durable wording ("以后", "每次") still goes.
 */
internal object OneOffRequests {
    private val errand = Regex(
        "闹钟|计时器|提醒我|叫我起|定个?时|帮我(?:约|预约|挂号|订|定|设|打开|发|拨)|预约|约(?:一下|个)|打开.{0,12}(?:微信|天气|时钟|相机|设置)",
    )
    private val durable = Regex("以后|每次|总是|一直|习惯|都约|都订|都定|记住|别忘|不要再|不喜欢|喜欢")

    fun isOneOff(text: String): Boolean = errand.containsMatchIn(text) && !durable.containsMatchIn(text)

    fun skipsExtraction(turn: PersonalOutboxTurn): Boolean {
        val said = turn.parts.filter { it.role == "user" }.map { it.text }.filter { it.isNotBlank() }
        return said.isNotEmpty() && said.all(::isOneOff)
    }
}
