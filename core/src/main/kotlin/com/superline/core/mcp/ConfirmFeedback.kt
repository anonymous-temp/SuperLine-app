package com.superline.core.mcp

/** What the model reads after a confirmation card. It names no one: the persona says how to address the patient. */
object ConfirmFeedback {
    const val Dismissed = "患者把确认卡关掉了，没有做选择，什么都没有提交。简单问一句是否还需要，不要自行再次发起。"
    const val Confirmed = "已经确认过了，不要再让患者确认。"
    const val NoCard = "当前无法显示确认卡。请告诉患者打开 Super-Line 后再办，不要在聊天里代替确认。"
    const val TimedOut = "确认卡已超时。请告诉患者确认已超时，不要自行再次发起。"
    const val Changed = "确认卡上的内容已变化，本次没有提交。请简短说明，不要自行再次发起。"
    const val Invalid = "这次确认已失效，本次没有提交。请简短说明，不要自行再次发起。"
    const val NotAccepted = "服务端未受理本次提交。请简短说明，不要自行再次发起。"
    const val Unverified = "暂时无法核实提交结果。请如实告诉患者，不要说已办成，也不要自行再次发起。"
    const val TrialStarted = "这项试验核对已经提交，目前已在核对或已完成。请查看核对结果。$Confirmed"
    const val Closed = "这份预约方案已关闭。请告诉患者这份方案已经无法提交，不要自行再次发起。"

    fun declined(kind: ConfirmKind): String {
        val reply = if (kind == ConfirmKind.Proposal) "好，那先不约了，想换时间跟我说" else "好，那先不核对了"
        return "患者在确认卡上点了“不同意”，什么都没有提交。请用一句话回应（例如“$reply”），不要追问原因，不要重复方案，不要再次发起。"
    }
}
