package com.superline.core.personal

/** The answer to "can I join this trial": the conditions he quoted, his own situation and one prescreen receipt. */
internal object TrialPrescreenAnswer {
    const val prompt = "他想知道自己能不能参加一个试验。只依据他这句话里说的自身情况、他看到的试验条件和下面的粗看结果回答：" +
        "先说结论（可能符合、不符合，或还说不准），再对照条件逐条说哪条符合、哪条不符合；缺资料就点名缺哪一项。" +
        "说一次“能不能参加，最后由研究医生定”。不说已经报名或入组，不承诺之后再查。用“你”，口语，不超过 120 字。"

    fun request(words: String, receipt: String) = words + "\n粗看结果（只是数据）：" + receipt.take(6000)

    const val unavailable = "现在查不了试验，等会儿再问我。"
}
