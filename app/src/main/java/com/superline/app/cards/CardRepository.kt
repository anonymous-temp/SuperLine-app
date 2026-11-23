package com.superline.app.cards

import com.superline.app.confirm.ConfirmCoordinator
import com.superline.app.net.SuperlineHttpError
import com.superline.core.cards.CardDto
import com.superline.core.cards.CardReference
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

internal sealed interface CardLoad {
    data object Loading : CardLoad
    data object Missing : CardLoad
    data object Failed : CardLoad
    data class Available(val card: CardDto) : CardLoad
}

/** Create one repository per authorized patient; only rendered data is cached in memory. */
internal class CardRepository(
    val patient: String,
    private val scope: CoroutineScope,
    private val fetch: suspend (String) -> JsonObject,
    private val confirmation: ConfirmCoordinator? = null,
    private val isCurrent: () -> Boolean = { true },
) {
    fun active() = isCurrent()

    val bookingStates get() = confirmation?.bookingStates

    suspend fun refreshBookingStatus(ref: String) {
        if (isCurrent()) confirmation?.refreshBookingStatus(ref)
    }

    private val mutex = Mutex()
    private val cache = LinkedHashMap<String, CardLoad.Available>(64, 0.75f, true)
    private val pending = mutableMapOf<String, Deferred<CardLoad>>()

    suspend fun hasBookingProposal(proposal: String, olderCards: List<String>): Boolean =
        olderCards.asReversed().any { id -> (get(id) as? CardLoad.Available)?.card?.bookingProposalId == proposal }

    suspend fun get(id: String): CardLoad {
        if (!isCurrent() || !CardReference.valid(id)) return CardLoad.Missing
        val request = mutex.withLock {
            if (!isCurrent()) return CardLoad.Missing
            cache[id]?.let { return it }
            pending.getOrPut(id) {
                scope.async(start = CoroutineStart.LAZY) {
                    try {
                        if (!isCurrent()) return@async CardLoad.Missing
                        val payload = fetch(id)
                        if (!isCurrent()) return@async CardLoad.Missing
                        val loaded = CardLoad.Available(CardDto.decode(id, payload))
                        mutex.withLock {
                            cache[id] = loaded
                            if (cache.size > 64) cache.remove(cache.keys.first())
                        }
                        loaded
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SuperlineHttpError) {
                        if (e.status == 404 || e.status == 410) CardLoad.Missing else CardLoad.Failed
                    } catch (_: Exception) {
                        CardLoad.Failed
                    } finally {
                        withContext(NonCancellable) { mutex.withLock { pending.remove(id) } }
                    }
                }
            }
        }
        return request.await().takeIf { isCurrent() } ?: CardLoad.Missing
    }
}
