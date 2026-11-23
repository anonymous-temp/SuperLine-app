package com.superline.app.copy

import com.superline.app.projectRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Scans patient-visible copy in the Super-Line layer for banned words, the polite "您", internal words and the old assistant name. */
class PatientCopyScanTest {
    private val banned = Regex("[\u5c9b\u5cf6]|\u5c0f\u6ee1|\u6f14\u793a|\\b(?:island|mingri)\\b", RegexOption.IGNORE_CASE)
    private val internal = Regex("回执|复验|云端|Token|同步|模拟医院")
    private val literal = Regex("\"([^\"\\n]*[\u4e00-\u9fff][^\"\\n]*)\"")
    private val layerDirs = listOf("bootstrap", "confirm", "cards", "composer", "inbox", "personal", "memory", "progress", "pages", "reminders")

    private fun layerSources(): List<File> {
        val root = projectRoot().resolve("app/src/main/java/com/superline/app")
        return layerDirs.flatMap { root.resolve(it).walkTopDown().filter { f -> f.isFile && f.extension == "kt" }.toList() }
    }

    // Matching patterns (Regex(...) literals) recognise runtime wording; they are never shown, so they are not scanned.
    private fun literals(file: File): List<String> = file.readLines().filterNot { it.trim().startsWith("//") || it.trim().startsWith("*") }
        .filterNot { "replace(\"您" in it || Regex("Regex\\(\"").containsMatchIn(it) }
        .flatMap { line -> literal.findAll(line).map { it.groupValues[1] }.toList() }

    private fun zhFile(name: String) = projectRoot().resolve("app/src/main/res/values-zh/$name").readText()

    @Test fun patientLayerLiteralsHaveNoBannedWordsHonorificOrInternalTerms() {
        val bad = layerSources().flatMap { file ->
            literals(file).filter { banned.containsMatchIn(it) || "您" in it || internal.containsMatchIn(it) }.map { "${file.name}: $it" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }


    private val coreFiles = listOf(
        "com/superline/core/personal/ActionReplyPolicy.kt", "com/superline/core/personal/PersonalActionTurn.kt",
        "com/superline/core/personal/ActionClassifier.kt", "com/superline/core/personal/ActionIntent.kt",
        "com/superline/core/personal/PersonalToolBatch.kt", "com/superline/core/personal/DailyCheckin.kt",
        "com/superline/core/personal/LabReceiptText.kt", "com/superline/core/personal/ManagedTaskTitle.kt",
        "com/superline/core/mcp/GuardedMcpEndpoint.kt", "com/superline/core/mcp/ConfirmationPrivacy.kt")
    private val coreInternal = Regex("回执|复验|云端|Token|同步|模拟|凭证|排队|已排队|活动里|已交给手机任务")
    private val shown = Regex("finish\\(|entry\\(\"assistant\"|PersonalSystemException\\(|-> \"|return \"|failure\\(|\\?: \"|ifEmpty \\{")

    /** Literals that are shown to the patient: matching tables (Regex/listOf/setOf blocks) and "x" in y checks are skipped. */
    private fun shownLiterals(file: File, onlyShown: Boolean): List<String> {
        var depth = 0
        val out = mutableListOf<String>()
        for (line in file.readLines()) {
            val t = line.trim()
            if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) continue
            val table = depth > 0 || Regex("Regex\\(|listOf\\(|setOf\\(|mapOf\\(").containsMatchIn(line)
            if (table) depth = (depth + line.count { it == '(' } - line.count { it == ')' }).coerceAtLeast(0)
            if (table || Regex("\"\\s+in\\s|\\bin\\s+\"|replace\\(|removePrefix|removeSuffix|startsWith|endsWith").containsMatchIn(line)) continue
            if (onlyShown && !shown.containsMatchIn(line)) continue
            out += literal.findAll(line).map { it.groupValues[1] }
        }
        return out
    }

    @Test fun coreActionAndReceiptCopyIsPlainNiAndFreeOfInternalWords() {
        val root = projectRoot().resolve("core/src/main/kotlin")
        val bad = coreFiles.map { root.resolve(it) }.filter { it.exists() }.flatMap { file ->
            shownLiterals(file, onlyShown = false).filter { banned.containsMatchIn(it) || "您" in it || coreInternal.containsMatchIn(it) }
                .map { "${file.name}: $it" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun personalAgentFixedSentencesAreNiAndPlain() {
        val file = projectRoot().resolve("core/src/main/kotlin/com/wangzan101/mika/core/personal/PersonalAgent.kt")
        val bad = shownLiterals(file, onlyShown = true).filter { banned.containsMatchIn(it) || "您" in it || coreInternal.containsMatchIn(it) }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun chineseResourcesUseNiNotNinExceptTheCallPages() {
        val dir = projectRoot().resolve("app/src/main/res/values-zh")
        val bad = dir.listFiles().orEmpty().filter { it.name.startsWith("strings") && it.name != "strings_calls.xml" && "您" in it.readText() }.map { it.name }
        assertTrue(bad.toString(), bad.isEmpty())
    }

    @Test fun patientFacingResourceFilesCarryNoInternalTerms() {
        val files = listOf("strings_capsule.xml", "strings_personal_system.xml", "strings_personal_screen.xml", "strings_plans.xml")
        val bad = files.filter { internal.containsMatchIn(zhFile(it)) }
        assertTrue(bad.toString(), bad.isEmpty())
        val medical = projectRoot().resolve("app/src/main/res/values/strings_superline_medical.xml").readText()
        assertTrue(!internal.containsMatchIn(medical) && !banned.containsMatchIn(medical))
    }

    @Test fun theAssistantIsCalledXiaoyinWhereItSpeaksOrActs() {
        val capsule = zhFile("strings_capsule.xml")
        for (key in listOf("capsule_talk", "capsule_desc_running", "capsule_desc_other", "capsule_asks", "card_back_to_mika", "card_zoom_hint", "card_hint_answer")) {
            val value = Regex("name=\"$key\">([^<]*)<").find(capsule)?.groupValues?.get(1).orEmpty()
            assertTrue("$key: $value", value.isNotEmpty() && "Super-Line" !in value && "小茵" in value)
        }
        val chat = zhFile("strings_chat.xml")
        assertTrue("想让小茵帮你做什么？" in chat && "和小茵聊天" in chat)
        val task = zhFile("strings_task.xml")
        for (key in listOf("task_notif_title", "notif_result_title", "notif_preparing", "skill_learned", "gate_user_on_page")) {
            val value = Regex("name=\"$key\">([^<]*)<").find(task)?.groupValues?.get(1).orEmpty()
            assertTrue("$key: $value", "Super-Line" !in value && "小茵" in value)
        }
        val medical = projectRoot().resolve("app/src/main/res/values/strings_superline_medical.xml").readText()
        assertTrue("设置手机操作" in medical && "手机已连好" in medical)
    }

    @Test fun exampleTitlesMatchTheirTexts() {
        val chat = zhFile("strings_chat.xml")
        assertTrue("GitHub" !in chat && "小红书" !in chat)
    }

    private val isoDate = Regex("""\d{4}-\d{2}-\d{2}""")
    private val machineWords = Regex("没有写入|读取界面元素|界面元素|无障碍")

    @Test fun patientTextHasNoIsoDatesOrMachineWords() {
        val core = coreFiles.map { projectRoot().resolve("core/src/main/kotlin").resolve(it) } +
            projectRoot().resolve("core/src/main/kotlin/com/wangzan101/mika/core/personal/PersonalAgent.kt")
        val bad = (layerSources() + core).filter { it.exists() }.flatMap { file ->
            shownLiterals(file, onlyShown = false).filter { isoDate.containsMatchIn(it) || machineWords.containsMatchIn(it) }
                .map { "${file.name}: $it" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun patientDatesReadAsDaysAndWeekdays() {
        assertEquals("记下了，11月23日：体温正常", com.superline.core.personal.PatientDates.plain("记下了，2026-11-23：体温正常"))
        assertEquals("12月1日 周二 07:30 抽血", com.superline.core.personal.PatientDates.plain("2026-12-01 07:30 抽血"))
        assertEquals("提醒（11月23日 周一 20:52）", com.superline.core.personal.PatientDates.plain("提醒（2026-11-23T20:52:00+08:00）"))
        assertEquals("编号 12345-67-89", com.superline.core.personal.PatientDates.plain("编号 12345-67-89"))
        assertEquals("2026-13-45 不是日期", com.superline.core.personal.PatientDates.plain("2026-13-45 不是日期"))
    }

    @Test fun datesAreMadePlainWhereTheyAreShown() {
        val root = projectRoot().resolve("app/src/main/java")
        val shown = listOf("com/superline/app/confirm/ConfirmCard.kt", "com/superline/app/cards/SuperlineCardContent.kt", "com/wangzan101/mika/ui/PersonalAgentScreen.kt")
        for (file in shown) assertTrue(file, root.resolve(file).readText().contains("PatientDates.plain"))
        assertTrue(projectRoot().resolve("core/src/main/kotlin/com/superline/core/personal/ActionReplyPolicy.kt").readText().contains("PatientDates.plain"))
    }
}
