package com.superline.app.bootstrap

import com.superline.app.net.SuperlineClient
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.learn.knowledge.GuideInfo
import com.wangzan101.mika.core.learn.knowledge.GuideView
import com.wangzan101.mika.core.learn.skills.PluginSkills
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test

class BootstrapV2Test {
    @Test fun v2FieldsSurviveInstallationAndAnOfflineRestart() = runBlocking {
        localServer().use { server ->
            val baseUrl = server.loopbackUrl("/").toString()
            val body = server.bootstrap().trimEnd().dropLast(1) + """,
              "version":2,
              "clock":{"mode":"real","today":"2026-11-20","server_time":"2026-11-20T10:00:00+08:00","tz":"Asia/Shanghai"},
              "medical_layer":{"enabled":false,"persona":"Configured persona",
                "skills":[{"name":"lab-report-reading","description":"Read lab reports","content":"Read the report."}],
                "tool_groups":{"records":["ledger_query"]},"quick_actions":[{"id":"record","label":"记一下","action":"fill","text":"记录"}],
                "pages":[{"id":"trajectory","title":"我的轨迹"}],"push":{"news_daily_max":1,"quiet_hours":["22:00","07:30"]},
                "snapshot_url":"${server.loopbackUrl("/app/v1/snapshot")}"},
              "voice":{"realtime_url":"ws://localhost/realtime","health_url":"http://localhost/health","language":"zh-CN","finish_timeout_s":17},
              "documents":{"upload_url":"${server.loopbackUrl("/app/v1/uploads")}","accept":["application/pdf"]}
            }""".trimIndent()
            server.enqueue(MockResponse().setBody(body))
            val settings = RecordingSettings()
            val client = SuperlineClient(baseUrl, { FAKE_TOKEN })
            val first = (BootstrapCoordinator(client, settings, "scope").ensureReady() as BootstrapState.Ready).config
            assertEquals(2, first.version)
            assertEquals(ServerDate("2026-11-20", "2026-11-20T10:00:00+08:00", "real", "Asia/Shanghai"), first.clock)
            val medical = checkNotNull(first.medicalLayer)
            assertFalse(medical.enabled)
            assertEquals("Configured persona", medical.persona)
            assertEquals(listOf(ManagedSkill("lab-report-reading", "Read lab reports", "Read the report.")), medical.skills)
            assertEquals(mapOf("records" to listOf("ledger_query")), medical.toolGroups)
            assertEquals(QuickAction("record", "记一下", "fill", "记录"), medical.quickActions.single())
            assertEquals(ManagedPage("trajectory", "我的轨迹"), medical.pages?.single())
            assertEquals(ManagedPush(1, listOf("22:00", "07:30")), medical.push)
            assertEquals(server.loopbackUrl("/app/v1/snapshot").toString(), medical.snapshotUrl)
            assertEquals(ManagedVoice("ws://localhost/realtime", "http://localhost/health", "zh-CN", 17), first.voice)
            assertEquals(ManagedDocuments(server.loopbackUrl("/app/v1/uploads").toString(), listOf("application/pdf")), first.documents)
            assertEquals(2, settings.load()?.version)

            server.enqueue(MockResponse().setResponseCode(503))
            val restored = (BootstrapCoordinator(client, settings, "scope").ensureReady() as BootstrapState.Ready).config
            assertEquals(first, restored)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun v1DefaultsAndBothSwitchesGateThePromptAndNativeFallback() = runBlocking {
        localServer().use { server ->
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            server.enqueue(MockResponse().setBody(server.bootstrap(greeting = "欢迎回来")))
            val config = (BootstrapCoordinator(client, RecordingSettings(), "scope").ensureReady() as BootstrapState.Ready).config
            assertEquals(1, config.version)
            assertNull(config.medicalLayer)
            assertNull(config.voice)
            assertNull(config.documents)
            assertNull(config.clock.mode)
            val saved = mutableListOf<Boolean>()
            val state = MedicalLayerState(managed = true, localEnabled = true) { saved.add(it) }
            assertFalse(state.enabled.value)
            state.provision(config)
            assertTrue(state.enabled.value)
            val v1Prompt = checkNotNull(managedPrompt(config, { state.enabled.value }, { null }))
            assertTrue(v1Prompt.identity.contains(config.assistant.personaPrompt))
            assertEquals("欢迎回来", v1Prompt.greeting)
            state.setEnabled(false)
            assertFalse(state.enabled.value)
            assertFalse(MedicalLayerState(true, saved.last()) { true }.apply { provision(config) }.enabled.value)
            assertNull(managedPrompt(config, { state.enabled.value }, { error("Clock disabled") }))
            state.provision(config.copy(medicalLayer = MedicalLayerConfig(enabled = false)))
            state.setEnabled(true)
            assertFalse(state.enabled.value)
            state.provision(config.copy(medicalLayer = MedicalLayerConfig(persona = "Configured persona")))
            assertTrue(state.enabled.value)
            val v2Prompt = checkNotNull(managedPrompt(config.copy(medicalLayer = MedicalLayerConfig(persona = "Configured persona")), { true }, { null }))
            assertTrue(v2Prompt.identity.contains("Configured persona"))
            assertFalse(v2Prompt.identity.contains(config.assistant.personaPrompt))
            assertEquals(listOf(false, true), saved)
        }
    }

    @Test fun legacyVoiceBridgeMigratesToTheTypedRecord() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setBody(server.bootstrap()))
            val config = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN }).bootstrap()
            val legacy = Json.encodeToString(BootstrapRecord.serializer(), BootstrapRecord("scope", config, complete = true))
                .dropLast(1) + ""","voice":{"realtime_url":"ws://localhost/realtime","finish_timeout_s":19}}"""
            val restored = decodeBootstrapRecord(legacy)
            assertEquals(1, restored.config.version)
            assertEquals(ManagedVoice(realtimeUrl = "ws://localhost/realtime", finishTimeoutSeconds = 19), restored.config.voice)
            assertEquals(restored, decodeBootstrapRecord(encodeBootstrapRecord(restored)))
        }
    }

    @Test fun offlineUpgradeRepairsTheLegacyMcpSettingBeforePublishingTheSwitch() = runBlocking {
        localServer().use { server ->
            server.enqueue(MockResponse().setBody(server.bootstrap()))
            val client = SuperlineClient(server.loopbackUrl("/").toString(), { FAKE_TOKEN })
            val config = client.bootstrap().copy(medicalLayer = MedicalLayerConfig(enabled = false))
            val settings = object : BootstrapSettings {
                var record = BootstrapRecord("scope", config, complete = true)
                var mcpEnabled = true
                override fun load() = record
                override fun matches(config: BootstrapConfig) = mcpEnabled == (config.medicalLayer?.enabled != false)
                override fun install(config: BootstrapConfig, previous: BootstrapConfig?) {
                    mcpEnabled = config.medicalLayer?.enabled != false
                }
                override fun save(record: BootstrapRecord) { this.record = record }
            }

            val layer = MedicalLayerState(true, true) { true }
            server.enqueue(MockResponse().setResponseCode(503))
            val ready = BootstrapCoordinator(client, settings, "scope", layer::provision).ensureReady()
            assertEquals(BootstrapState.Ready(config, offline = true), ready)
            assertFalse(settings.mcpEnabled)
            assertFalse(layer.enabled.value)
            assertTrue(settings.record.complete)
            assertEquals(2, settings.record.version)
        }
    }

    @Test fun skillsAreReadableInMikaAndDisappearWhenDisabled() {
        var enabled = true
        val local = object : PluginSkills {
            override fun entries() = emptyList<GuideInfo>()
            override fun read(info: GuideInfo, file: String): String? = null
        }
        val skills = ManagedSkills({ enabled }, {
            listOf(
                ManagedSkill("lab-report-reading", "Read labs", "---\ndisplay: 化验单\n---\nRead the report."),
                ManagedSkill("../escape", "Ignore invalid name", "Bad"),
            )
        }, local)
        val catalog = GuideCatalog.withPlugins(GuideCatalog.loadBundled(), skills)
        val info = skills.entries().single()
        assertEquals("superline-medical/lab-report-reading", info.name)
        assertEquals("化验单", info.display)
        assertTrue(catalog.view("plugin:${info.name}") is GuideView.Found)
        assertEquals("Read the report.", skills.read(info, "SKILL.md")?.trim())
        enabled = false
        assertTrue(skills.entries().isEmpty())
        assertNull(skills.read(info, "SKILL.md"))
        assertTrue(catalog.view("plugin:${info.name}") is GuideView.Failed)
        assertTrue(catalog.view("skill:documents") is GuideView.Found)
    }

    private class RecordingSettings : BootstrapSettings {
        private var record: String? = null
        override fun load() = record?.let(::decodeBootstrapRecord)
        override fun matches(config: BootstrapConfig) = load()?.config == config
        override fun install(config: BootstrapConfig, previous: BootstrapConfig?) = Unit
        override fun save(record: BootstrapRecord) { this.record = encodeBootstrapRecord(record) }
        override fun shouldRefresh(record: BootstrapRecord) = true
    }
}
