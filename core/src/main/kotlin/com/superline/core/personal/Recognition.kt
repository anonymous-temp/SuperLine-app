package com.superline.core.personal

/**
 * Recognition-only text folding. Traditional characters and full-width digits and letters are mapped to the
 * forms the intent rules were written for. The folded text decides what is being asked; the patient's own words are
 * never replaced in the conversation, the history or the model prompt.
 */
internal object Recognition {
    // One-to-one character pairs: traditional (first row) to simplified (second row). Medical and scheduling words first.
    private const val TRADITIONAL = "設後個間點醫約預記憶藥檢號體術療線請幫給還沒們這開關認務時聽說話語讓吧嗎麼過進對應當標準報驗證確複雜萬與專業兩來從會發題針鐘鍾點買賣傳數據筆畫資訊錄擇單據質營養飲鹽顯網頁項環歲歷處備選歡總結態狀況輕邊錯錢開間閒隨從難書詳讀調幾無條當積極獨誰負擔鏈順頭顧顯離風飛無長門問閉陰陽際險隱雲動協勞務勵區卻參叢圖團園圍場塊壓壞墊夠夢婦學寫導將專尋層屬島帶幫幹廣廳張強彙彈彌從徵恆惡惱愛慣慮憂應懷戰戶採揮損換據擬擴擾攝攜敗敵斷於昇時晝暫曆書會術朮板極構樂樣標槍樓橫檔檢權歡歸殘氣漢濃澀濟灣為營爭現環產畢異療癒盜監盡眾睏礦礎穩窩競節範築簡類糾紅級純紙素細終組結絕統絲經綜緊線締編緩縣縮績織繼續纖罷羅翻職聯聲聰脈脹腦腫臟與舊艱藍薦藥處蛋蟲號術衛補裡裝複見規視覺覽觀角計訂訊討記訪設許評詞診註詢該詳誤說課調請論謝識議護變讚豐負財貢貴貸費資賓賠賬質購贈趕跡踐車軟轉輕輸辦辭農迴這連週運遊達違遠適選遲邊郵鄰醜釋針鈣鉀鋅鋼錄鍵鎮鏡長開閱隊階際陣陰陽隨雖雙雜離難電霧項順須頻題顏類顧顯風飛飲餘館餓馬驗體髮鬥魚鮮鳥鹽麥黃點齊齒齡機親臨裏務內"
    private const val SIMPLIFIED  = "设后个间点医约预记忆药检号体术疗线请帮给还没们这开关认务时听说话语让吧吗么过进对应当标准报验证确复杂万与专业两来从会发题针钟钟点买卖传数据笔画资讯录择单据质营养饮盐显网页项环岁历处备选欢总结态状况轻边错钱开间闲随从难书详读调几无条当积极独谁负担链顺头顾显离风飞无长门问闭阴阳际险隐云动协劳务励区却参丛图团园围场块压坏垫够梦妇学写导将专寻层属岛带帮干广厅张强汇弹弥从征恒恶恼爱惯虑忧应怀战户采挥损换据拟扩扰摄携败敌断于升时昼暂历书会术术板极构乐样标枪楼横档检权欢归残气汉浓涩济湾为营争现环产毕异疗愈盗监尽众困矿础稳窝竞节范筑简类纠红级纯纸素细终组结绝统丝经综紧线缔编缓县缩绩织继续纤罢罗翻职联声聪脉胀脑肿脏与旧艰蓝荐药处蛋虫号术卫补里装复见规视觉览观角计订讯讨记访设许评词诊注询该详误说课调请论谢识议护变赞丰负财贡贵贷费资宾赔账质购赠赶迹践车软转轻输办辞农回这连周运游达违远适选迟边邮邻丑释针钙钾锌钢录键镇镜长开阅队阶际阵阴阳随虽双杂离难电雾项顺须频题颜类顾显风飞饮余馆饿马验体发斗鱼鲜鸟盐麦黄点齐齿龄机亲临里务内"

    private val table: Map<Char, Char> = buildMap {
        for (i in 0 until minOf(TRADITIONAL.length, SIMPLIFIED.length)) putIfAbsent(TRADITIONAL[i], SIMPLIFIED[i])
    }

    fun fold(text: String): String {
        if (text.all { it.code < 0x80 }) return text
        // Only digits, letters and the ideographic space are widened to ASCII. Punctuation keeps its form: every rule
        // already accepts both widths, and the patient's own commas must survive into a stored sentence.
        return buildString(text.length) {
            for (c in text) append(when (c.code) {
                in 0xFF10..0xFF19 -> '0' + (c.code - 0xFF10)
                in 0xFF21..0xFF3A -> 'A' + (c.code - 0xFF21)
                in 0xFF41..0xFF5A -> 'a' + (c.code - 0xFF41)
                0x3000 -> ' '
                else -> table[c] ?: c
            })
        }
    }
}
