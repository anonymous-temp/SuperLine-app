package com.superline.core.personal

import com.wangzan101.mika.core.cap.mcp.*
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.personal.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PersonalReadToolsTest {
    private val catalogue = Json.parseToJsonElement(
        checkNotNull(javaClass.getResource("/superline/tools.json")).readText()
    ).jsonObject.getValue("tools").jsonArray.map { mcpToolDescriptor(it.jsonObject) }

    @Test fun catalogueOffersOnlyThe22ReadsAndKeepsOriginalSchemas() {
        val turn = snapshot(catalogue)
        val writes = setOf("checkin", "scale_submit", "ledger_add", "ledger_correct", "booking_propose", "reminder_set", "news_feedback")
        assertEquals(writes, turn.writes)
        assertEquals(22, turn.specs.count { it.name !in turn.writes })
        assertEquals(5, PersonalAgent.TOOLS.size)
        for (spec in turn.specs) {
            val original = catalogue.single { it.name == spec.name }
            val schema = Json.parseToJsonElement(spec.parametersJsonSchema).jsonObject
            if (spec.name in writes) {
                val owned = if (spec.name in setOf("checkin", "ledger_add"))
                    setOf("request_id", "source_text") else setOf("request_id")
                val required = schema["required"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
                assertTrue(required.none { it in owned })
                assertEquals(original.inputSchema.getValue("properties").jsonObject - owned, schema.getValue("properties"))
            } else assertEquals(original.inputSchema, schema)
        }
        // A raw protected tool still advertising its confirmation token is never offered.
        assertTrue(turn.specs.none { it.name == "booking_submit" || it.name == "trial_match_start" })
        val stringHint = mcpToolDescriptor(Json.parseToJsonElement(
            """{"name":"today","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":"true"}}"""
        ).jsonObject)
        val confirm = catalogue.single { it.name == "today" }.let {
            it.copy(annotations = it.annotations.copy(superlineConfirm = true))
        }
        for (bad in listOf(stringHint, confirm, confirm.copy(name = "booking_submit"),
            confirm.copy(annotations = McpAnnotations(true, openWorldHint = true)))) {
            assertTrue(snapshot(listOf(bad)).specs.isEmpty())
        }
        val today = catalogue.single { it.name == "today" }
        assertTrue(snapshot(listOf(today, today)).specs.isEmpty())
        assertTrue(PersonalToolRegistry.snapshot("other", catalogue, emptySet(), null, true) { _, _, _ ->
            error("Unexpected dispatch")
        }.specs.isEmpty())
    }

    /** A tool the server adds later reaches the conversation by its annotations, without an app release. */
    @Test fun aNewServerToolIsOfferedByItsAnnotations() {
        val record = mcpToolDescriptor(Json.parseToJsonElement(
            """{"name":"condition_record","inputSchema":{"type":"object","properties":{"spec_id":{"type":"string"},"request_id":{"type":"string"}},"required":["spec_id","request_id"]},"annotations":{"readOnlyHint":false}}"""
        ).jsonObject)
        val lookup = mcpToolDescriptor(Json.parseToJsonElement(
            """{"name":"new_lookup","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}}"""
        ).jsonObject)
        val turn = snapshot(listOf(record, lookup, record.copy(name = "mem_remember"), lookup.copy(name = "doc_recognize")))
        assertEquals(setOf("condition_record", "new_lookup"), turn.specs.map { it.name }.toSet())
        assertEquals(setOf("condition_record"), turn.writes)
        val schema = Json.parseToJsonElement(turn.specs.single { it.name == "condition_record" }.parametersJsonSchema).jsonObject
        assertFalse("request_id" in schema.getValue("properties").jsonObject)
        assertTrue(schema["required"]?.jsonArray.orEmpty().none { it.jsonPrimitive.content == "request_id" })
    }

    @Test fun blocksUnknownNamesAndIdentityArgumentsAndPreservesArrays() = runBlocking {
        val requests = mutableListOf<JsonObject>()
        val turn = snapshot(catalogue) { _, _, args ->
            requests += args
            McpResult(result(19))
        }
        assertTrue(turn.call(Part.ToolCall("c", "booking_submit", "{}")).isError)
        assertTrue(turn.call(Part.ToolCall("c", "status_read", """{"patient_id":"P000001"}""")).isError)
        assertFalse(turn.call(Part.ToolCall("c", "sched_constraints", """{"services":["lab","inject"]}""")).isError)
        assertEquals(JsonArray(listOf(JsonPrimitive("lab"), JsonPrimitive("inject"))), requests.single()["services"])
    }

    @Test fun bookingSubmissionRequiresASuccessfulProposalWithAValidReference() = runBlocking {
        var response = McpResult("""{"ok":true,"data":{"proposal_id":"prop_0123456789ab"}}""", isError = true)
        val turn = snapshot(catalogue) { _, _, _ -> response }
        val call = Part.ToolCall("propose", "booking_propose", """{"items":[{"service":"lab","date":"2026-11-19","time":"08:00"}]}""")
        val patient = PatientWriteTurn("message-1", "约抽血")
        assertNull(turn.bookingSubmission(call, turn.call(call, patient)))
        response = McpResult("""{"ok":true,"data":{"proposal_id":"invalid"}}""")
        assertNull(turn.bookingSubmission(call, turn.call(call, patient)))
        response = McpResult("""{"ok":true,"data":{"proposal_id":"prop_0123456789ab"}}""")
        assertEquals("booking_submit", turn.bookingSubmission(call, turn.call(call, patient))?.name)
    }

    @Test fun validatesFreshnessAndHandsTheWholeResultToTheModel() = runBlocking {
        val raw = Json.parseToJsonElement(result(19)).jsonObject
        val undated = JsonObject(raw - "as_of" + ("data" to buildJsonObject { put("value", 19) }))
        val large = JsonObject(raw + ("card" to JsonPrimitive("card_a1b2c3d4e5f6")) + ("data" to buildJsonObject {
            put("truncated", false)
            put("long", "X".repeat(5000))
            put("next_injection", "2026-11-19")
        }))
        var response = undated
        val snapshot = snapshot(catalogue) { _, _, _ -> McpResult(response.toString()) }
        val call = Part.ToolCall("fresh", "status_read", "{}")
        assertTrue(snapshot.call(call).isError)
        response = large
        val whole = snapshot.call(call)
        assertFalse(whole.isError)
        val envelope = Json.parseToJsonElement(whole.text).jsonObject
        assertEquals(raw["as_of"], envelope["as_of"])
        assertEquals(large["card"], envelope["card"])
        // R18: nothing is cut; a long result reaches the model whole.
        assertEquals(large["data"], envelope["data"])
        assertEquals(JsonPrimitive(false), envelope.getValue("data").jsonObject["truncated"])
    }

    @Test fun twoInjectionQuestionsFetchFreshValuesWithoutStartingTasks() = runBlocking {
        val asked = mutableListOf<Int>()
        val registry = PersonalToolRegistry {
            val day = 19 + asked.size
            snapshot(catalogue) { _, name, _ ->
                assertEquals("status_read", name)
                asked += day
                McpResult(result(day))
            }
        }
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 32_768, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                assertTrue(tools.any { it.name == "status_read" })
                val last = messages.last().parts.single()
                val parts = if (last is Part.ToolResult) {
                    assertFalse(last.isError)
                    val envelope = Json.parseToJsonElement(last.content).jsonObject
                    val date = envelope.getValue("data").jsonObject.getValue("next_injection").jsonPrimitive.content
                    assertTrue(envelope.getValue("as_of").jsonPrimitive.content.startsWith(date))
                    listOf(Part.Text("下一针是$date。"))
                } else listOf(Part.ToolCall("lookup", "status_read", "{}"))
                return ModelReply(parts, StopReason.EndTurn, null)
            }
        }
        val store = object : PersonalStore {
            override val state = MutableStateFlow(PersonalState())
            override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
        }
        val actions = object : PersonalActions {
            override fun start(conversationId: String, goal: String) = error("Unexpected task")
            override fun revise(conversationId: String, instruction: String) = error("Unexpected task")
            override fun cancel(conversationId: String) = error("Unexpected task")
            override fun remember(text: String, quote: String) = error("Unexpected write")
            override fun memory() = ""
        }
        val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob())
        val agent = PersonalAgent(store, scope, { model }, actions, toolRegistry = registry)
        try {
            repeat(2) { i ->
                agent.send("我下一针哪天")
                withTimeout(2000) {
                    store.state.first { it.messages.count { m -> m.role == "user" && m.handled } == i + 1 }
                }
                assertEquals("下一针是2026-11-${19 + i}。", store.state.value.messages.last().text)
            }
            assertEquals(listOf(19, 20), asked)
            assertTrue(store.state.value.tasks.isEmpty())
        } finally {
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test fun recordWritesGetAnAppRequestIdAndSubmissionsGoThroughTheGate() = runBlocking {
        val sent = mutableListOf<Pair<String, JsonObject>>()
        var reply = """{"ok":true,"server_time":"2026-11-18T19:00:00+08:00","today":"2026-11-18","as_of":"2026-11-18T19:00:00+08:00","data":{"observed_at":"2026-11-18","due_scales":["ICIQ"]},"say":"已记下11月18日的情况。"}"""
        // As the guarded endpoint lists it: no confirmation token and no request ID for the model.
        val submit = mcpToolDescriptor(Json.parseToJsonElement(
            """{"name":"booking_submit","inputSchema":{"type":"object","properties":{"proposal_id":{"type":"string"}},"required":["proposal_id"]},"annotations":{"readOnlyHint":false,"destructiveHint":true,"x-superline-confirm":true}}"""
        ).jsonObject)
        val turn = snapshot(catalogue.filterNot { it.name == "booking_submit" } + submit) { _, name, args -> sent += name to args; McpResult(reply, isError = !reply.startsWith("{")) }
        assertTrue("booking_submit" in turn.writes)

        val patient = PatientWriteTurn("message-1", "今天用了两片垫子，夜里起了两次")
        val checkin = turn.call(Part.ToolCall("c", "checkin", """{"pads":2,"nocturia":2,"source_text":"模型自己写的出处"}"""), patient)
        assertFalse(checkin.isError)
        assertEquals(JsonPrimitive("2026-11-18"), Json.parseToJsonElement(checkin.text).jsonObject.getValue("data").jsonObject["observed_at"])
        val (name, args) = sent.single()
        assertEquals("checkin", name)
        assertTrue(args.getValue("request_id").jsonPrimitive.content.matches(Regex("pw-[0-9a-f-]{36}")))
        assertEquals(JsonPrimitive(2), args["pads"])
        // The source is the patient's own words of this turn, never what the model wrote in its place.
        assertEquals(JsonPrimitive("今天用了两片垫子，夜里起了两次"), args["source_text"])

        // The model can neither choose a request ID nor reach a raw protected schema.
        assertTrue(turn.call(Part.ToolCall("c", "checkin", """{"pads":1,"request_id":"pw-chosen-by-model"}"""), patient).isError)
        assertEquals(1, sent.size)
        turn.call(Part.ToolCall("c", "ledger_correct", """{"fact_id":"f1","value":1,"reason":"他说记错了"}"""), patient)
        assertEquals(JsonPrimitive("他说记错了"), sent.last().second["reason"])
        val firstCorrection = sent.last().second["request_id"]
        turn.call(Part.ToolCall("d", "ledger_correct", """{"reason":"他说记错了","value":1,"fact_id":"f1"}"""), patient)
        assertEquals(firstCorrection, sent.last().second["request_id"])
        turn.call(Part.ToolCall("e", "ledger_correct", """{"fact_id":"f1","value":1,"reason":"单据已更正"}"""), patient)
        assertNotEquals(firstCorrection, sent.last().second["request_id"])
        turn.call(Part.ToolCall("f", "ledger_correct", """{"fact_id":"f1","value":1,"reason":"他说记错了"}"""), patient.copy(messageId = "message-2"))
        assertNotEquals(firstCorrection, sent.last().second["request_id"])

        // A dismissed card comes back from the gate as plain text.
        reply = com.superline.core.mcp.ConfirmFeedback.Dismissed
        val dismissed = turn.call(Part.ToolCall("s", "booking_submit", """{"proposal_id":"prop_0123456789ab"}"""))
        assertTrue(dismissed.isError)
        val feedback = Json.parseToJsonElement(dismissed.text).jsonObject.getValue("error").jsonObject
        assertEquals(JsonPrimitive(reply), feedback["message"])
        assertFalse("request_id" in sent.last().second)
        assertEquals("booking_submit", sent.last().first)
    }

    private fun result(day: Int) ="""{"ok":true,"server_time":"2026-11-${day}T09:00:00+08:00","today":"2026-11-${day}","as_of":"2026-11-${day}T09:00:00+08:00","data":{"next_injection":"2026-11-${day}"}}"""

    private fun snapshot(
        definitions: List<McpToolDescriptor>,
        call: suspend (String, String, JsonObject) -> McpResult = { _, _, _ -> error("Unexpected dispatch") },
    ) = PersonalToolRegistry.snapshot("superline", definitions, PersonalAgent.TOOLS.map { it.name }.toSet(), null, true, call)

    @Test fun aRecordWriteGoesToTheServerWhateverThePatientsWordingNoAppGate() = runBlocking {
        val sent = mutableListOf<Pair<String, JsonObject>>()
        val reply = """{"ok":true,"server_time":"2026-11-18T19:00:00+08:00","today":"2026-11-18","as_of":"2026-11-18T19:00:00+08:00","data":{"observed_at":"2026-11-17"}}"""
        val turn = snapshot(catalogue) { _, name, args -> sent += name to args; McpResult(reply) }
        // Words with no number, a relative date and a hedge: the app used to refuse these with clarification_required.
        // Whether and what to record is the model's call; the server validates its own arguments.
        val patient = PatientWriteTurn("message-9", "昨天好像比前天少用了一片，大概两片吧")
        val result = turn.call(Part.ToolCall("c", "checkin", """{"pads":2,"observed_at":"2026-11-17"}"""), patient)
        assertFalse(result.text, result.isError)
        val (name, args) = sent.single()
        assertEquals("checkin", name)
        assertEquals(JsonPrimitive("2026-11-17"), args["observed_at"])
        assertEquals(JsonPrimitive(patient.words), args["source_text"])
    }

    @Test fun aLongPatientMessageIsCutToTheSchemasSourceLengthNotRefused() = runBlocking {
        val sent = mutableListOf<JsonObject>()
        val reply = """{"ok":true,"server_time":"2026-11-18T19:00:00+08:00","today":"2026-11-18","as_of":"2026-11-18T19:00:00+08:00","data":{}}"""
        val turn = snapshot(catalogue) { _, _, args -> sent += args; McpResult(reply) }
        val words = "今天用了两片垫子。" + "后面说了很多别的事。".repeat(40)
        assertFalse(turn.call(Part.ToolCall("c", "checkin", """{"pads":2}"""), PatientWriteTurn("m", words)).isError)
        val source = sent.single().getValue("source_text").jsonPrimitive.content
        assertEquals(200, source.codePointCount(0, source.length))
        assertTrue(words.startsWith(source))
    }
}
