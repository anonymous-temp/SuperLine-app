package com.superline.core.personal

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * "Forget this" and "change that to ..." about what the assistant remembers. These are typed commands: the
 * words must be a direct instruction from the patient (not a question, a wish, a quotation or something
 * someone else said), and the work is done by the memory service, never by a model's promise.
 */
internal object MemoryCommands {
    const val FORGET = "forget_memory"
    const val UPDATE = "update_memory"
    val tools = setOf(FORGET, UPDATE)

    private val lead = Regex("^(?:好的?|行|嗯|那就?|以后|今后|往后|请你?|麻烦你?|帮我|给我|替我|再帮我|你)[，,、\\s]*")
    private val sentenceEnd = Regex("[。！!；;\\n]")

    // Questions, hypotheticals, quotations, reported speech and "don't forget" (which asks to keep, not drop).
    private val notACommand = Regex(
        "[？?]|[吗呢么](?:[，,。！!\\s]|$)|如果|假如|假设|要是|比如|例如|举个?例|能不能|可不可以|是不是|怎么|如何|会不会|能否|行不行|" +
            "你还记得|你记得|还记得|想知道|想了解|" +
            "(?:他|她|医生|朋友|有人|别人|家人|护士)(?:刚才|之前|曾)?说|听说|据说|[“”「」『』\"]|" +
            "不要忘|别忘|千万别忘|不能忘|不许忘|别把.{0,12}忘|不会忘|没忘|忘不了|忘不掉"
    )
    private const val verbs = "忘掉|忘记|删掉|删除|去掉|清掉|清除|抹掉|移除"
    private val vague = setOf("这个", "这条", "这项", "那个", "那条", "那项", "这一项", "那一项", "这一条", "刚才那条", "刚才那个", "它", "这件事", "那件事")
    private val tail = Regex("(?:这一?[条项个]|那一?[条项个]|这件事|那件事|的?那条记忆|的?这条记忆|的?记忆|的?记录|的?内容|的?信息)$")
    private val notMemoryObject = Regex("提醒|闹钟|预约|挂号|任务|打卡|化验|检验|用药|聊天|对话|消息|照片|图片|文件|应用|账号|订单|量表|问卷|病程|诊断")

    private val forgetVerbFirst = Regex("^(?:从(?:我的)?记忆(?:里|中)(?:把)?)?(?:$verbs)(?:掉)?(?:关于)?(.+)$")
    private val forgetBa = Regex("^(?:把|将)(?:关于)?(.+?)(?:都|也)?(?:从(?:我的)?记忆(?:里|中))?(?:给我)?(?:$verbs|删了|忘了)(?:掉|吧)?$")
    private val forgetFromMemory = Regex("^从(?:我的)?记忆(?:里|中)(?:把)?(.+?)(?:$verbs)(?:掉|吧)?$")
    private val stopKeeping = Regex("^(?:不要|别|不用|无需|不必)再?(?:保留|留着|留下|存着|保存|存|记着|记得|提起|提到|提(?!醒)|透露|说起|说出|告诉别人)(.+)$")
    private val topicStop = Regex("^(.+?)(?:这一?[条项个]|那一?[条项个]|这件事)?(?:不要|别|不用|无需|不必)再(?:提起|提到|提(?!醒)|透露|说起|说出|保留|留着|记着)(?:了|吧)?$")

    private val changeWords = "改成|改为|换成|更新为|更新成|改作|变成"
    private val updateFrom = Regex("^(?:把|将)(.+?)从(.+?)(?:$changeWords)(.+)$")
    private val updateBa = Regex("^(?:把|将)(.+?)(?:$changeWords)(.+)$")
    private val updateVerbFirst = Regex("^(?:更新|修改|更正|改一下|改)(?:一下)?(?:记忆里的?|记忆|你记的)?[，,：:\\s]*(?:我的)?(.+?)[，,：:\\s]*(?:$changeWords)(.+)$")
    private val wrongMemory = Regex("^(?:你)?(?:记错了|记得不对|记的不对)[，,。]?\\s*(?:我的)?(.+?)(?:应该是|其实是|现在是|是|改成|改为)(.+)$")
    private val profileNouns = Regex("偏好|喜好|习惯|称呼|叫法|地址|住址|名字|昵称|口味|爱好|生日|电话|家人|宠物|职业|工作单位|忌口|喜欢|陪同人|家乡")
    private val notProfile = Regex("预约|挂号|闹钟|提醒|任务|打卡|化验|检验|用药|剂量|量表|问卷|病程|音量|亮度|壁纸|铃声|字体|主题|日期|时间表")

    /** The typed command in [words], or null. [id] is the message the command belongs to. */
    fun intent(id: String, raw: String, words: String = Recognition.fold(raw)): ActionIntent? {
        val first = firstSentence(words)
        if (notACommand.containsMatchIn(first)) return null
        val command = strip(first)
        return forget(id, command, words) ?: update(id, command, words)
    }

    fun isCommand(raw: String, words: String = Recognition.fold(raw)) = intent("check", words) != null

    private fun firstSentence(words: String): String {
        val whole = words.trim()
        // "把X从A改成B。" can carry a comma but never needs a second sentence.
        return whole.split(sentenceEnd).map(String::trim).firstOrNull { it.isNotEmpty() } ?: whole
    }

    private fun strip(text: String): String {
        var out = text.trim().trimEnd('。', '！', '!', ' ')
        while (true) {
            val next = lead.replaceFirst(out, "")
            if (next == out) return out
            out = next
        }
    }

    private fun cleanTopic(raw: String): String {
        var t = raw.trim().trim('，', ',', ' ', '：', ':').trimEnd('了', '吧', '啦')
        t = t.removePrefix("我的").removePrefix("关于").removePrefix("有关").removePrefix("我的").trim()
        t = tail.replace(t, "").trim()
        return t.trim('，', ',', ' ')
    }

    private fun forget(id: String, command: String, original: String): ActionIntent? {
        val raw = forgetVerbFirst.matchEntire(command)?.groupValues?.get(1)
            ?: forgetBa.matchEntire(command)?.groupValues?.get(1)
            ?: forgetFromMemory.matchEntire(command)?.groupValues?.get(1)
            ?: stopKeeping.matchEntire(command)?.groupValues?.get(1)
            ?: topicStop.matchEntire(command)?.groupValues?.get(1)
            ?: return null
        if (Regex("所有|全部|一切|整个").containsMatchIn(raw)) {
            return ActionIntent(id, 0, FORGET, clarification = "整个清空要在「我的记忆」里操作；只忘一条的话，说说是哪件事。", words = original)
        }
        val target = cleanTopic(raw)
        val mentionsMemory = "记忆" in original
        if (notMemoryObject.containsMatchIn(target) && !mentionsMemory) return null
        // "不要再提醒我" and "删除这个任务" belong to other tools.
        if (target.isBlank() || target in vague || target.length < 2) {
            return ActionIntent(id, 0, FORGET, clarification = "要忘掉哪一条？说说是哪件事。", words = original)
        }
        if (target.length > 80) return ActionIntent(id, 0, FORGET, clarification = "一次说一件要忘的事就行。", words = original)
        return ActionIntent(id, 0, FORGET, buildJsonObject { put("text", target) }, words = original)
    }

    private fun update(id: String, command: String, original: String): ActionIntent? {
        var topic: String
        var old: String? = null
        val new: String
        val from = updateFrom.matchEntire(command)
        val ba = updateBa.matchEntire(command)
        val verb = updateVerbFirst.matchEntire(command)
        val wrong = wrongMemory.matchEntire(command)
        when {
            from != null -> { topic = from.groupValues[1]; old = from.groupValues[2]; new = from.groupValues[3] }
            ba != null -> { topic = ba.groupValues[1]; new = ba.groupValues[2] }
            verb != null -> { topic = verb.groupValues[1]; new = verb.groupValues[2] }
            wrong != null -> { topic = wrong.groupValues[1]; new = wrong.groupValues[2] }
            else -> return null
        }
        topic = cleanTopic(topic)
        val mentionsMemory = "记忆" in original || wrong != null
        if (notProfile.containsMatchIn(topic) || notMemoryObject.containsMatchIn(topic) && !mentionsMemory) return null
        if (!profileNouns.containsMatchIn(topic) && !mentionsMemory) return null
        val value = new.trim().trim('。', '！', '!', '，', ',', ' ').removePrefix("成").removePrefix("为").removePrefix("是").trim()
        val oldValue = old?.trim()?.trim('，', ',', ' ')?.takeIf { it.isNotEmpty() }
        if (topic.length < 2 || topic in vague) {
            return ActionIntent(id, 0, UPDATE, clarification = "要改哪一条？改成什么？", words = original)
        }
        if (value.isEmpty()) return ActionIntent(id, 0, UPDATE, clarification = "要改成什么？", words = original)
        if (value.length > 100 || topic.length > 80) return ActionIntent(id, 0, UPDATE, clarification = "一次改一件事就行。", words = original)
        return ActionIntent(id, 0, UPDATE, buildJsonObject {
            put("text", topic)
            oldValue?.let { put("old_value", it) }
            put("new_value", value)
            put("new_text", topic + "是" + value)
            put("source_text", original.trim().take(200))
        }, words = original)
    }
}
