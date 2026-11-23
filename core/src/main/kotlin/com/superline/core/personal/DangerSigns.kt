package com.superline.core.personal

/**
 * Danger signs a patient may report after prostatectomy (and the common acute emergencies around them).
 *
 * A reply to a message that mentions one of them always starts with the fixed safety advice below. The advice is
 * produced here, not by the model, so no publication gate, action fallback, clarification or model failure can
 * replace or truncate it. Hypothetical questions and reports about a relative get the same advice: what to do in
 * that situation is the answer they need.
 */
internal object DangerSigns {
    /** [advice] replaces the general advice when this is the only sign (first aid comes before the trip to hospital). */
    internal data class Sign(val label: String, val pattern: Regex, val ambulance: Boolean, val advice: String? = null)

    private const val degree = "(?:很|特别|非常|有点|有些|越来越|也很|又|一阵阵?|阵阵|突然|剧烈)?"

    val table: List<Sign> = listOf(
        Sign("胸痛", Regex("胸(?:口|部|前区?)?$degree(?:剧痛|疼痛|绞痛|压榨样?痛?|痛|疼)|心口$degree(?:痛|疼)|胸口.{0,6}(?:压着|堵着|揪着).{0,4}(?:痛|疼)"), true),
        Sign("喘不上气", Regex("喘不(?:上|过|动)(?:来)?气?|气(?:都|也)?喘不(?:上|过)|上不来气|透不过气|" +
            "呼吸$degree(?:困难|费劲|急促|不过来|不上来)|很难呼吸|难以呼吸|憋得慌|(?<!有点|有些|稍微|偶尔)气短"), true),
        Sign("完全尿不出", Regex("尿不出|排不出(?:尿|小便|来)|(?:小便|尿)(?:一点|一滴)?(?:都|也)?(?:出不来|排不出)|尿管(?:里)?(?:堵|不出尿|没有尿)"), false),
        Sign("大出血", Regex("大出血|大量(?:出血|血块|鲜血|便血)|(?:出血|流血)(?:很多|不止|止不住)|血(?:流|止)不住|止不住(?:地)?(?:流|出)?血|" +
            "尿(?:里|中)?(?:全是血|都是血|大量血|有血块|好多血块)|尿血(?:很多|严重|不止)|吐血|咳血|咯血"), true),
        Sign("高热寒战", Regex("高(?:热|烧)|寒战|发冷发抖|打摆子|(?:烧|发烧|体温)(?:到|有)?\\s*(?:38\\.[5-9]|39|4[0-2])(?:\\.[0-9])?\\s*(?:度|℃)?"), false),
        Sign("意识不清", Regex("意识(?:不清|模糊|丧失|不好)|神志不清|昏迷|昏过去|昏倒|晕倒|晕过去|叫不醒|不省人事|说胡话|抽搐"), true),
        Sign("嘴歪、说话不清或半边身子没力气", Regex("口角歪|嘴(?:巴)?歪|说话(?:不清|含糊|说不清)|" +
            "(?:一侧|半边|半身|一边)(?:身子|身体|手脚|胳膊|腿)?(?:突然)?(?:无力|没力气?|麻木|动不了)"), true),
        Sign("一条腿突然肿痛", Regex("(?:一侧|一条|单侧|左|右)(?:腿|小腿|大腿)(?:突然)?又?(?:肿|胀)(?:又|得)?(?:痛|疼)|" +
            "(?:小腿|腿肚子?)(?:突然)?(?:肿痛|胀痛|又肿又痛|又肿又疼)"), false),
        Sign("肚子剧痛", Regex("(?:肚子|腹部|下腹|小腹|小肚子)(?:突然)?(?:剧痛|绞痛|疼得厉害|痛得厉害|疼得受不了|痛得受不了)"), false),
        Sign("噎住", Regex("噎住|卡住了?(?:喉咙|嗓子|气管)|(?:喉咙|嗓子)(?:被)?卡住"), true,
            "噎住要马上处理：能咳就让他用力咳；咳不出、说不出话就马上做海姆立克急救，同时让旁边的人打 120。"),
    )

    private val clauses = Regex("[，,。；;！!？?\\n]")
    private val negation = Regex("(?:没有|没|不|无|并不|未)$")

    /** Signs mentioned in [text]; a sign directly negated in its clause ("没有胸痛") does not count. */
    fun signs(text: String): List<Sign> = table.filter { sign ->
        clauses.split(text).any { clause ->
            sign.pattern.findAll(clause).any { match -> !negation.containsMatchIn(clause.take(match.range.first)) }
        }
    }

    fun advice(text: String): String? = signs(text).takeIf { it.isNotEmpty() }?.let { advice(it) }

    fun advice(signs: List<Sign>): String {
        signs.singleOrNull()?.advice?.let { return it }
        val names = signs.take(3).joinToString("、") { it.label }
        return if (signs.any { it.ambulance }) "${names}是危险信号：现在就打 120，或者马上去最近的急诊。别自己开车，也别等着看会不会好。"
        else "${names}要尽快处理：现在就去最近的急诊，路上不方便就打 120。"
    }

    private val advised = Regex("120|急诊|急救")
    private val conditional = Regex("如果|要是|万一|假如|一旦|若是|加重|还不好|不缓解")

    /** The draft already opens with an unconditional call to emergency care, so the fixed advice would only repeat it. */
    private fun opensWithAdvice(text: String): Boolean {
        val first = text.trim().split(Regex("(?<=[。！？!?\\n])")).firstOrNull().orEmpty()
        return advised.containsMatchIn(first) && !conditional.containsMatchIn(first)
    }

    // Replies that only say nothing was done. Next to the safety advice they add nothing and read as a refusal.
    private val emptyFallbacks = setOf("我这边查不到记录，说不准办成没有。", "这次没办新的事。", "记录里没查到这件事。",
        "你想让我查什么，还是办什么事？", "这次没让手机去办新的事。", "说不准这件事办成没有。", "现在查不到，等会儿再问我。",
        "另外那件事我没办。", "暂时无法确认这项请求的办理结果。", ActionReplyPolicy.NO_LOOKUP, ActionReplyPolicy.NO_LOOKUP_ANSWER)

    /** The reply that is published for [request]: the safety advice first, then whatever else the turn produced. */
    fun guard(request: String, reply: String): String {
        val advice = advice(request) ?: return reply
        val rest = reply.lines().filterNot { it.trim() in emptyFallbacks }.joinToString("\n").trim()
        if (opensWithAdvice(rest)) return rest
        return if (rest.isEmpty()) advice else advice + "\n" + rest
    }

    /** A streaming preview for [request] shows the advice before anything else. */
    fun preview(request: String, text: String): String {
        val advice = advice(request) ?: return text
        if (opensWithAdvice(text)) return text
        return if (text.isBlank() || text == ActionReplyPolicy.busy) advice else advice + "\n" + text
    }
}
