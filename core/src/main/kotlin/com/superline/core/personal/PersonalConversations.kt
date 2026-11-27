package com.superline.core.personal

import com.superline.core.inbox.InboxJournal
import com.wangzan101.mika.core.personal.PersonalState
import com.wangzan101.mika.core.personal.PersonalStore
import com.wangzan101.mika.core.personal.PersonalTask
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** One conversation with superline. The transcript, its tasks and its inbox rows live in the conversation's own store. */
@Serializable
data class PersonalConversationRecord(val id: String, val createdAt: Long, val title: String? = null)

@Serializable
private data class ConversationIndex(val conversations: List<PersonalConversationRecord> = emptyList())

/** A line of the conversation list: [empty] is a conversation nobody has spoken in yet. */
data class PersonalConversationRow(val id: String, val title: String, val updatedAt: Long, val empty: Boolean)

/** Where the list of conversations is kept; one atomic text. */
interface PersonalTextRecord {
    fun read(): String?
    fun write(text: String)
}

/**
 * The patient's conversations with superline: a list, each with its own [PersonalStore]. The first one is the single
 * transcript that earlier builds kept under [MAIN]; it keeps its file and becomes the first entry, so nothing moves.
 * Memory (server side) is shared by all of them. This class decides only where things go: which conversation an
 * inbox push lands in (the most recent), which one a task reports back to (the one that started it), and what the
 * inbox cursor is when it is spread over several stores. It runs no agent.
 */
class PersonalConversations private constructor(
    private val record: PersonalTextRecord,
    private val openStore: (String) -> PersonalStore,
    private val removeStore: (String) -> Unit,
    private val discover: () -> List<String>,
    private val clock: () -> Long,
    private val newId: () -> String,
    private val fixed: Boolean,
) {
    constructor(
        record: PersonalTextRecord,
        openStore: (String) -> PersonalStore,
        removeStore: (String) -> Unit,
        discover: () -> List<String> = { emptyList() },
        clock: () -> Long = System::currentTimeMillis,
        newId: () -> String = { UUID.randomUUID().toString().replace("-", "").take(10) },
    ) : this(record, openStore, removeStore, discover, clock, newId, false)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val stores = HashMap<String, PersonalStore>()
    private val _records = MutableStateFlow(load())
    val records: StateFlow<List<PersonalConversationRecord>> = _records.asStateFlow()

    val ids: List<String> get() = _records.value.map { it.id }

    @Synchronized
    fun store(id: String): PersonalStore = stores.getOrPut(id) { openStore(id) }

    /** The conversations, most recent first, as the list shows them. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val rows: Flow<List<PersonalConversationRow>> = _records.flatMapLatest { records ->
        if (records.isEmpty()) flowOf(emptyList())
        else combine(records.map { store(it.id).state }) { states -> rowsOf(records, states.toList()) }
    }

    fun rowsNow(): List<PersonalConversationRow> =
        _records.value.let { records -> rowsOf(records, records.map { store(it.id).state.value }) }

    /** The conversation with the latest message; a tie goes to the one made last. Null only when there is none. */
    fun latestId(): String? = rowsNow().firstOrNull()?.id

    /** An inbox push lands in the most recent conversation. */
    fun inboxTarget(): String? = latestId()

    /**
     * The conversation a new request starts in: [current] when nothing was said in it yet (a pencil that piles up
     * empty conversations is no use), else a new one.
     */
    fun startNew(current: String?): String {
        check(!fixed) { "single conversation" }
        if (current != null && _records.value.any { it.id == current } && store(current).state.value.isEmpty()) return current
        val id = newId()
        store(id)
        publish(_records.value + PersonalConversationRecord(id, clock()))
        return id
    }

    fun rename(id: String, title: String) {
        val clean = title.trim().take(MAX_TITLE)
        publish(_records.value.map { if (it.id == id) it.copy(title = clean.ifBlank { null }) else it })
    }

    /** Removes the conversation and its files; the list is never left empty. Returns the one to show afterwards. */
    fun delete(id: String): String {
        check(!fixed) { "single conversation" }
        if (_records.value.none { it.id == id }) return latestId() ?: startNew(null)
        val rest = _records.value.filterNot { it.id == id }
        synchronized(this) { stores.remove(id) }
        publish(rest)
        removeStore(id)
        return latestId() ?: startNew(null)
    }

    /** The conversations in which [query] was said, for the drawer's search. */
    fun matching(query: String): Set<String> =
        _records.value.filter { r -> store(r.id).state.value.messages.any { it.text.contains(query, ignoreCase = true) } }
            .mapTo(mutableSetOf()) { it.id }

    /** The conversation whose tasks include the one running as [taskConversationId]; where its result is reported. */
    fun holding(taskConversationId: String?): String? =
        if (taskConversationId == null) null
        else _records.value.firstOrNull { r -> store(r.id).state.value.tasks.any { it.conversationId == taskConversationId } }?.id

    fun task(taskConversationId: String?): PersonalTask? =
        holding(taskConversationId)?.let { id -> store(id).state.value.tasks.find { it.conversationId == taskConversationId } }

    /** Every task of every conversation. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val tasks: Flow<List<PersonalTask>> = _records.flatMapLatest { records ->
        if (records.isEmpty()) flowOf(emptyList())
        else combine(records.map { store(it.id).state }) { states -> states.flatMap { it.tasks } }
    }

    /**
     * A reminder that fires on the phone updates the row the inbox already put in some conversation; otherwise it goes
     * where its task came from, else to the most recent conversation.
     */
    fun reminderTarget(taskConversationId: String?, messageId: String? = null): PersonalStore {
        val existing = messageId?.let { id -> _records.value.firstOrNull { r -> store(r.id).state.value.messages.any { it.id == id } }?.id }
        return store(existing ?: holding(taskConversationId) ?: latestId() ?: startNew(null))
    }

    /**
     * The inbox cursor is one number for the patient but each store keeps its own journal: it is the highest of them,
     * and what is still to be acknowledged or notified is everything any of them still holds.
     */
    fun journal(): InboxJournal {
        val journals = _records.value.map { store(it.id).state.value.inbox }
        return InboxJournal(
            patient = journals.firstNotNullOfOrNull { it.patient },
            cursor = journals.maxOfOrNull { it.cursor } ?: 0,
            pendingAcks = journals.flatMap { it.pendingAcks }.distinct(),
            pendingNotifications = journals.flatMap { it.pendingNotifications }.distinct(),
        )
    }

    fun acknowledge(id: Long) = every { it.copy(inbox = it.inbox.acknowledge(id)) }

    fun notificationCompleted(id: Long) = every { it.copy(inbox = it.inbox.notificationCompleted(id)) }

    private fun every(change: (PersonalState) -> PersonalState) {
        _records.value.forEach { store(it.id).update(change) }
    }

    private fun rowsOf(records: List<PersonalConversationRecord>, states: List<PersonalState>): List<PersonalConversationRow> =
        records.zip(states).map { (record, state) ->
            PersonalConversationRow(record.id, record.title?.takeIf { it.isNotBlank() } ?: titleOf(state),
                state.messages.maxOfOrNull { it.at }?.coerceAtLeast(record.createdAt) ?: record.createdAt, state.isEmpty())
        }.asReversed().sortedByDescending { it.updatedAt }

    private fun publish(records: List<PersonalConversationRecord>) {
        record.write(json.encodeToString(ConversationIndex(records)))
        _records.value = records
    }

    /** The saved list; without one (first start, or a list that cannot be read) it is built from what is on disk. */
    private fun load(): List<PersonalConversationRecord> {
        val saved = record.read()?.let { text ->
            runCatching { json.decodeFromString<ConversationIndex>(text).conversations }.getOrNull()
        }
        if (saved != null) return saved
        if (fixed) return listOf(PersonalConversationRecord(MAIN, clock()))
        val found = (listOf(MAIN) + discover()).distinct()
        val built = found.map { id ->
            val first = store(id).state.value.messages.minOfOrNull { it.at }
            PersonalConversationRecord(id, first ?: clock())
        }
        record.write(json.encodeToString(ConversationIndex(built)))
        return built
    }

    companion object {
        /** The id of the transcript earlier builds kept in one file; it is the first conversation. */
        const val MAIN = "main"
        const val MAX_TITLE = 40
        private const val TITLE_CHARS = 20
        const val NEW_TITLE = "新对话"

        /** One conversation that is never listed, renamed or deleted: the layer-off chat. */
        fun single(store: PersonalStore): PersonalConversations =
            PersonalConversations(object : PersonalTextRecord {
                override fun read(): String? = null
                override fun write(text: String) = Unit
            }, { store }, {}, { emptyList() }, System::currentTimeMillis, { MAIN }, true)

        /** The title of a conversation nobody has named: the start of the first thing the patient said. */
        fun titleOf(state: PersonalState): String {
            val first = state.messages.firstOrNull { it.role == "user" }?.text ?: return NEW_TITLE
            val line = first.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty) ?: return NEW_TITLE
            val points = line.codePointCount(0, line.length)
            return if (points <= TITLE_CHARS) line else line.substring(0, line.offsetByCodePoints(0, TITLE_CHARS)) + "…"
        }
    }
}

/** Nobody has spoken in it and nothing was handed off. */
fun PersonalState.isEmpty(): Boolean = messages.none { it.role == "user" } && tasks.isEmpty()
