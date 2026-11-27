package com.superline.app.bootstrap

import com.wangzan101.mika.core.learn.knowledge.FrontMatter
import com.wangzan101.mika.core.learn.knowledge.GuideInfo
import com.wangzan101.mika.core.learn.skills.PLUGIN_KIND
import com.wangzan101.mika.core.learn.skills.PluginSkills

/** Install bootstrap skills as read-only Mika guides alongside local plugins. */
internal class ManagedSkills(
    private val enabled: () -> Boolean,
    private val configured: () -> List<ManagedSkill>,
    private val plugins: PluginSkills,
) : PluginSkills {
    private data class Entry(val info: GuideInfo, val body: String)

    override fun entries(): List<GuideInfo> {
        val local = plugins.entries()
        val reserved = local.mapTo(hashSetOf()) { it.name }
        return local + entriesFromBootstrap().map { it.info }.filterNot { it.name in reserved }
    }

    override fun read(info: GuideInfo, file: String): String? = plugins.read(info, file)
        ?: if (file == SKILL_FILE) entriesFromBootstrap().firstOrNull { it.info == info }?.body else null

    private fun entriesFromBootstrap(): List<Entry> {
        if (!enabled()) return emptyList()
        return configured().distinctBy { it.name }.mapNotNull { skill ->
            if (!name.matches(skill.name)) return@mapNotNull null
            val (meta, body) = FrontMatter.parse(skill.content)
            if (body.isBlank()) return@mapNotNull null
            fun text(key: String) = (meta[key] as? String)?.takeIf(String::isNotBlank)
            fun terms(key: String) = (meta[key] as? List<*>)?.filterIsInstance<String>() ?: listOfNotNull(text(key))
            Entry(GuideInfo(
                kind = PLUGIN_KIND, name = "superline-medical/${skill.name}",
                display = text("display") ?: skill.name,
                description = skill.description,
                aliases = terms("aliases") + skill.name,
                terms = terms("terms"), files = listOf(SKILL_FILE),
                apps = terms("apps"), sites = terms("sites"),
            ), body)
        }
    }

    private companion object {
        val name = Regex("[a-z0-9][a-z0-9-]{0,63}")
        const val SKILL_FILE = "SKILL.md"
    }
}
