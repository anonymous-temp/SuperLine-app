package com.superline.core.personal

/** Supplies the managed identity and the current server date at each conversation generation. */
class PersonalPromptContext(
    val identity: String,
    val greeting: String,
    private val date: suspend () -> String?,
) {
    suspend fun promptTime(): String = date() ?: DATE_UNAVAILABLE

    companion object {
        const val DATE_UNAVAILABLE = "现在取不到服务端日期。请说明日期暂不可用，不要根据手机时间、历史或记忆推测今天。"
    }
}
