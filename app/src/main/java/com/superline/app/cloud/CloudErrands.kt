package com.superline.app.cloud

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.superline.app.net.SuperlineClient
import com.superline.app.net.SuperlineHttpError
import com.superline.core.cloud.CloudErrandView
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The person's side of cloud errands (docs/design/cloud-local-phones.md): start a step on the cloud phone, follow it,
 * stop it, and watch its screen in the small window. Steps live on the server; this keeps the latest reading of each.
 */
internal class CloudErrands(
    private val api: CloudErrandApi,
    /** The server offers cloud errands to this build and this installation is not itself an executor. */
    private val offered: () -> Boolean,
    private val scope: CoroutineScope,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val _views = MutableStateFlow<Map<String, CloudErrandView>>(emptyMap())
    val views: StateFlow<Map<String, CloudErrandView>> = _views.asStateFlow()
    private val followers = ConcurrentHashMap<String, Job>()

    fun offered(): Boolean = offered.invoke()

    fun view(errand: String): CloudErrandView? = _views.value[errand]

    /**
     * The server's errand id, or null when the step should run on this phone instead: cloud not offered, no executor
     * online, the queue full, or the server not reachable. A lost reply is asked once more with the same request id,
     * which the server answers with the same step.
     */
    suspend fun start(requestId: String, goal: String, title: String): String? {
        if (!offered()) return null
        repeat(2) { attempt ->
            try {
                val reply = api.start(requestId, goal, title) ?: return null
                val view = CloudErrandView.decode(reply)
                _views.update { it + (view.id to view) }
                follow(view.id)
                return view.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (attempt == 1) return null
            } catch (_: IllegalArgumentException) {
                return null
            }
        }
        return null
    }

    /** Keep reading [errand] from the server until it is over (one follower per step). */
    fun follow(errand: String) {
        if (_views.value[errand]?.terminal == true) return
        followers.compute(errand) { _, job -> job?.takeIf { it.isActive } ?: scope.launch { followLoop(errand) } }
    }

    private suspend fun followLoop(errand: String) {
        var failures = 0
        while (currentCoroutineContext().isActive) {
            val known = _views.value[errand]
            if (known?.terminal == true) return
            try {
                val next = CloudErrandView.decode(api.read(errand, known?.lastSeq ?: 0, known?.status, FOLLOW_WAIT_S))
                _views.update { views -> views + (errand to (views[errand]?.merge(next) ?: next)) }
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: SuperlineHttpError) {
                if (e.status == 404) {
                    // The step is gone (the account's data was deleted): it ends here.
                    _views.update { it + (errand to CloudErrandView(errand, "failed", known?.title.orEmpty(), reason = "gone")) }
                    return
                }
                pause(backoff(++failures))
            } catch (_: Exception) {
                pause(backoff(++failures))
            }
        }
    }

    /** Stop the step; the server ends it at once for the person and tells the cloud phone. */
    fun stop(errand: String) {
        scope.launch {
            try {
                val stopped = CloudErrandView.decode(api.stop(errand))
                _views.update { views -> views + (errand to (views[errand]?.merge(stopped) ?: stopped)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                android.util.Log.w("SuperLineCloud", "stop not sent")
            }
        }
    }

    /**
     * The cloud phone's screen while it works on [errand], for as long as this is collected: the collector is the small
     * window on a visible chat. A watch heartbeat tells the server someone is looking (frames are sent only then), and
     * stops with the collection.
     */
    fun frames(errand: String): Flow<Bitmap> = channelFlow {
        val heartbeat = launch {
            while (isActive) {
                try { api.watch(errand, true) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                delay(WATCH_REPEAT_MS)
            }
        }
        var after = 0L
        var failures = 0
        try {
            while (isActive) {
                val got = try {
                    api.frame(errand, after, FRAME_WAIT_S).also { failures = 0 }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    delay(backoff(++failures))
                    continue
                }
                if (got == null) {
                    if (_views.value[errand]?.terminal == true) break
                    continue
                }
                after = got.first
                BitmapFactory.decodeByteArray(got.second, 0, got.second.size)?.let { send(it) }
            }
        } finally {
            heartbeat.cancel()
            withContext(NonCancellable) {
                try { withTimeoutOrNull(3_000) { api.watch(errand, false) } } catch (_: Exception) { }
            }
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        const val FOLLOW_WAIT_S = 15
        const val FRAME_WAIT_S = 10
        /** The server keeps frames coming 20 s after a heartbeat. */
        const val WATCH_REPEAT_MS = 10_000L

        internal fun backoff(failures: Int): Long = (1_000L shl failures.coerceIn(0, 5)).coerceAtMost(30_000L)
    }
}

/** The server calls [CloudErrands] makes; a seam for its tests. */
internal interface CloudErrandApi {
    suspend fun start(requestId: String, goal: String, title: String): kotlinx.serialization.json.JsonObject?
    suspend fun read(errand: String, after: Long, status: String?, wait: Int): kotlinx.serialization.json.JsonObject
    suspend fun stop(errand: String): kotlinx.serialization.json.JsonObject
    suspend fun watch(errand: String, watching: Boolean)
    suspend fun frame(errand: String, after: Long, wait: Int): Pair<Long, ByteArray>?
}

internal fun SuperlineClient.cloudErrandApi(): CloudErrandApi {
    val client = this
    return object : CloudErrandApi {
        override suspend fun start(requestId: String, goal: String, title: String) = client.startErrand(requestId, goal, title)
        override suspend fun read(errand: String, after: Long, status: String?, wait: Int) = client.errand(errand, after, status, wait)
        override suspend fun stop(errand: String) = client.stopErrand(errand)
        override suspend fun watch(errand: String, watching: Boolean) = client.watchErrand(errand, watching)
        override suspend fun frame(errand: String, after: Long, wait: Int) = client.errandFrame(errand, after, wait)
    }
}
