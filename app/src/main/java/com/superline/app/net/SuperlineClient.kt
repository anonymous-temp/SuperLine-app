package com.superline.app.net

import com.superline.app.Product
import com.superline.core.cards.CardReference
import com.superline.core.inbox.InboxPage
import com.superline.app.bootstrap.BootstrapConfig
import com.superline.app.bootstrap.ServerDate
import com.superline.app.bootstrap.ManagedDocuments
import com.superline.app.bootstrap.ManagedVoice
import com.superline.app.bootstrap.decodeMedicalLayer
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelCatalog
import com.wangzan101.mika.core.model.ModelEndpoint
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.ModelProtocol
import com.wangzan101.mika.core.model.OpenAiCompatModel
import com.wangzan101.mika.core.model.OpenAiSpeechModel
import com.wangzan101.mika.core.model.StreamingTtsModel
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.net.LocalHosts
import com.wangzan101.mika.settings.ProviderPresets
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class SuperlineClient(
    baseUrl: String,
    private val token: () -> String,
    private val http: OkHttpClient = managedHttp,
    private val uploadTimeoutSeconds: Long = UPLOAD_TIMEOUT_SECONDS,
) {
    @Volatile private var origin = originOf(baseUrl)

    internal val apiBase: String get() = origin.toString()
    internal fun atBase(base: String) = SuperlineClient(base, token, http, uploadTimeoutSeconds)
    internal fun useBase(base: String) {
        origin = originOf(base)
    }

    private fun originOf(baseUrl: String) = baseUrl.toHttpUrl().also {
        require(it.encodedPath == "/" && safeUrl(it) && '@' !in baseUrl && baseUrl == baseUrl.trim())
        require(it.isHttps || LocalHosts.isPrivateOrMesh(it.host))
        require(addressAllowed(it.host))
    }
    private val direct = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
    // The server closes idle keep-alive sockets after 5 s. Without retries, a reused socket fails before the
    // request reaches the server, so API calls never reuse an idle connection.
    private val apiHttp = direct.newBuilder().connectionPool(singleUseConnections())
        .retryOnConnectionFailure(false).callTimeout(10, TimeUnit.SECONDS).build()
    private val uploadHttp = apiHttp.newBuilder().callTimeout(uploadTimeoutSeconds, TimeUnit.SECONDS).build()
    private val inboxHttp = direct.newBuilder().connectionPool(ConnectionPool()).callTimeout(38, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS).build()
    private val modelHttp = direct.newBuilder().retryOnConnectionFailure(false).readTimeout(90, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            if (!allows(request.url, "/v1/chat/completions") || request.method != "POST") throw IOException("Invalid model route")
            if ((request.body?.contentLength() ?: 0) > 2_000_000) throw IOException("Model request too large")
            val response = chain.proceed(request)
            // The upstream error body may quote prompt or credential data.
            if (response.isSuccessful) response
            else {
                // Keep only a recognized protocol hint or the explicit managed budget notice.
                val hint = when (response.code) {
                    400 -> streamCompatibilityHint(response.peekBody(8192).string())
                    429 -> managedDailyBudget(429, response.peekBody(8192).string())?.proxyBody().orEmpty()
                    else -> ""
                }
                response.body?.close()
                response.newBuilder().body(hint.toResponseBody()).build()
            }
        }.build()

    // The speech relay streams raw PCM with no format headers; the stock speech client plays a stream only when it knows
    // the format, so the relay's documented format (24 kHz, 16-bit mono) is added here.
    private val speechHttp = direct.newBuilder().retryOnConnectionFailure(false)
        .readTimeout(SPEECH_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            if (!allows(request.url, SPEECH_PATH) || request.method != "POST") throw IOException("Invalid speech route")
            withSpeechFormat(chain.proceed(request))
        }.build()

    private fun streamCompatibilityHint(body: String): String {
        val error = body.lowercase()
        if ("tool_choice" in error || "thinking" in error) return ""
        if (listOf("unsupported", "not supported", "does not support", "unknown", "unrecognized", "unexpected")
                .none { it in error }) return ""
        return when {
            "stream_options" in error -> "unsupported stream_options"
            Regex("""\bstream(?:ing)?\b""").containsMatchIn(error) -> "unsupported stream"
            else -> ""
        }
    }

    suspend fun bootstrap(): BootstrapConfig {
        // Bootstrap embeds the full persona and skill documents in the response.
        // superline: The server sends the voice block only to apps that name a build at or above 104
        // (1.0.2 and 1.0.3 crash when it appears; see ConditionalCallbackScanTest).
        val root = apiHttp.newCall(request("/app/v1/bootstrap").header(APP_BUILD_HEADER, com.wangzan101.mika.BuildConfig.VERSION_CODE.toString()).build()).read { response ->
            Json.parseToJsonElement(responseText(response, 1024 * 1024L)).jsonObject
        }
        val patient = root.obj("patient")
        val id = patient.string("id").also { require(it.matches(Regex("P[0-9]{6}"))) }
        val assistant = root.obj("assistant")
        // superline: an identifier; servers send "superline" (1.0.2 required that exact value). People see Product.NAME.
        require(assistant.string("name").equals(Product.ASSISTANT, ignoreCase = true))
        val model = root.obj("model")
        val main = model.string("main").also { require(modelId(it)) }
        require(model.string("api_key") == token())
        val options = (model["options"] as? JsonArray ?: error("Missing model options")).mapNotNull { option ->
            when (option) {
                is JsonPrimitive -> option.stringOrNull()
                is JsonObject -> (option["id"] as? JsonPrimitive)?.stringOrNull()
                else -> null
            }
        }.filter(::modelId)
        val mcp = root.obj("mcp")
        require(mcp.string("bearer") == token())
        val lan = mcp.flag("allow_lan_http")
        require(origin.isHttps || lan)
        val pages = root.obj("pages")
        val wireClock = root["clock"] as? JsonObject
        val medical = (root["medical_layer"] as? JsonObject)?.let(::decodeMedicalLayer)?.let {
            it.copy(snapshotUrl = it.snapshotUrl?.let { raw -> page(raw, "/app/v1/snapshot") })
        }
        val documents = root.optional<ManagedDocuments>("documents")?.let {
            it.copy(uploadUrl = it.uploadUrl?.let { raw -> page(raw, "/app/v1/uploads") })
        }
        return BootstrapConfig(
            patient = BootstrapConfig.Patient(id, patient.string("alias")),
            assistant = BootstrapConfig.Assistant(
                personaPrompt = assistant.string("persona_prompt"),
                greeting = assistant.optionalGreeting(),
            ),
            model = BootstrapConfig.Model(endpoint(model.string("base_url"), "/v1"), main, (listOf(main) + options).distinct()),
            mcp = BootstrapConfig.Mcp(endpoint(mcp.string("url"), "/mcp"), lan, mcp.flag("trust_readonly")),
            pages = BootstrapConfig.Pages(
                page(pages.string("trajectory"), "/m/trajectory"),
                page(pages.string("memory"), "/m/memory"),
                page(pages.string("foryou"), "/m/foryou"),
            ),
            clock = (wireClock ?: root).date(root),
            version = (root["version"] as? JsonPrimitive)?.intOrNull ?: 1,
            medicalLayer = medical,
            voice = root.optional<ManagedVoice>("voice"),
            documents = documents,
            apiBase = (root["api_base"] as? JsonPrimitive)?.stringOrNull(),
        )
    }

    internal suspend fun uploadDocument(url: String, file: RequestBody): JsonObject {
        val path = "/app/v1/uploads"
        val target = endpoint(url, path).toHttpUrl()
        val mime = file.contentType()?.let { "${it.type}/${it.subtype}" }
        val suffix = when (mime) {
            "image/jpeg" -> "jpg"
            "application/pdf" -> "pdf"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "text/plain" -> "txt"
            else -> error("Unsupported document type")
        }
        val name = "lab-${java.util.UUID.randomUUID()}.$suffix"
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", name, file).build()
        return uploadHttp.newCall(request(path).url(target).post(multipart).build()).read(consume = ::jsonBody, readUploadError = true)
    }

    internal suspend fun patientPageLink(page: com.superline.app.pages.PatientPage): HttpUrl {
        val data = get("/app/v1/page-link", "page" to page.key)
        return com.superline.app.pages.PatientPagePolicy(origin, page).signedLink(data.string("url"))
            ?: throw IOException("Invalid patient page link")
    }

    internal suspend fun submitTurn(turn: com.superline.core.personal.PersonalOutboxTurn): Boolean {
        val body = buildJsonObject {
            put("request_id", turn.requestId)
            put("turn", Json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(
                com.superline.core.personal.PersonalTurnPart.serializer(),
            ), turn.parts))
        }
        return apiHttp.newCall(jsonPost("/app/v1/turns", body)).read { response ->
            if (response.code != 202) true
            else {
                val text = responseText(response)
                val status = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                status?.get("memory_unavailable") != JsonPrimitive(true)
            }
        }
    }

    internal suspend fun snapshotText(url: String): String {
        val path = "/app/v1/snapshot"
        val target = page(url, path).toHttpUrl()
        return apiHttp.newCall(request(path).url(target).build()).read(::jsonBody).string("text").take(600)
    }

    suspend fun today(): ServerDate = get("/app/v1/today").date()

    internal val managedMcpUrl get() = origin.resolve("/mcp").toString()

    suspend fun card(id: String): JsonObject {
        require(CardReference.valid(id))
        return get("/app/v1/cards/$id")
    }

    suspend fun inbox(since: Long): InboxPage {
        require(since >= 0)
        val request = request("/app/v1/inbox")
        val url = request.build().url.newBuilder()
            .addQueryParameter("since", since.toString()).addQueryParameter("wait", "25").build()
        return InboxPage.decode(inboxHttp.newCall(request.url(url).build()).read(::jsonBody))
    }

    internal fun resetInboxConnections() = inboxHttp.connectionPool.evictAll()

    suspend fun ackInbox(id: Long) {
        require(id > 0)
        val request = request("/app/v1/inbox/$id/ack").post(ByteArray(0).toRequestBody()).build()
        apiHttp.newCall(request).read { Unit }
    }

    private val modelBase get() = origin.resolve("/v1").toString()

    fun model(name: String, apiKey: String = token(), baseUrl: String = modelBase) = ManagedProxyModel(OpenAiCompatModel(
        endpoint(baseUrl, "/v1"), apiKey, name, modelCapabilities, modelHttp, allowUnterminatedBufferedSse = false,
        managedError = ::managedDailyBudget,
    ))

    /** The server's voice (`POST {base}/audio/speech`, OpenAI Speech shape) with the device token, streamed as PCM. */
    fun speech(apiKey: String = token(), baseUrl: String = modelBase): StreamingTtsModel = OpenAiSpeechModel(
        endpoint(baseUrl, "/v1"), apiKey, SPEECH_MODEL, speechCapabilities, speechHttp,
    )

    suspend fun listModels(main: String): ModelListResult {
        val base = modelBase
        val models = ModelCatalog(apiHttp).openAiCompat(base, token())
        return if (models is ModelListResult.Ok) ModelListResult.Ok(models.models.map {
            ListedModel(
                it.id, toolCalls = it.id == main,
                endpoint = ModelEndpoint(ModelProtocol.ChatCompletions, base),
            )
        }) else models
    }

    /** A read has no side effect, so a dropped connection (not an HTTP error) is tried twice more. */
    internal suspend fun get(path: String, query: Pair<String, String>? = null): JsonObject {
        var attempt = 0
        while (true) {
            try {
                return apiHttp.newCall(request(path, query).build()).read(::jsonBody)
            } catch (e: SuperlineHttpError) {
                throw e
            } catch (e: IOException) {
                if (++attempt > 2) throw e
                kotlinx.coroutines.delay(400L * attempt)
            }
        }
    }

    internal suspend fun releaseManifest() = publicRequest("/app/v1/version", "application/json").read(::jsonBody)

    internal suspend fun legalVersion() =
        publicRequest("/legal/version", "application/json").read(::jsonBody).string("version")

    internal suspend fun legalHtml(path: String): String {
        require(path == "/legal/terms" || path == "/legal/privacy")
        return publicRequest(path, "text/html").read { responseText(it, 512 * 1024L) }
    }

    internal suspend fun sendFeedback(body: JsonObject) {
        apiHttp.newCall(jsonPost("/app/v1/feedback", body)).read { Unit }
    }

    internal fun downloadUrl(raw: String): String {
        require(raw.isNotBlank())
        val origin = origin
        val url = origin.resolve(raw) ?: error("Invalid release URL")
        require(url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty())
        require(url.isHttps || (url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port))
        return url.toString()
    }

    private fun publicRequest(path: String, accept: String): Call {
        val url = origin.resolve(path) ?: error("Invalid public route")
        check(allows(url, path))
        return apiHttp.newCall(Request.Builder().url(url).header("Accept", accept).build())
    }

    internal suspend fun upcomingReminders() =
        apiHttp.newCall(request("/app/v1/reminders/upcoming").build()).read(::jsonBody)

    internal suspend fun accountRecoveryCode(): String =
        apiHttp.newCall(request("/app/v1/account/recovery-code").build()).read(::jsonBody).string("recovery_code")

    internal suspend fun rotateAccountRecoveryCode(): String =
        post("/app/v1/account/recovery-code", buildJsonObject {}).string("recovery_code")

    internal suspend fun post(path: String, body: JsonObject): JsonObject =
        apiHttp.newCall(jsonPost(path, body)).read(::jsonBody)

    private fun jsonPost(path: String, body: JsonObject): Request =
        request(path).post(body.toString().toRequestBody("application/json".toMediaType())).build()

    private fun request(path: String, query: Pair<String, String>? = null): Request.Builder {
        val url = origin.resolve(path) ?: error("Invalid API route")
        check(allows(url, path))
        val target = query?.let { url.newBuilder().addQueryParameter(it.first, it.second).build() } ?: url
        return Request.Builder().url(target).header("Authorization", "Bearer ${token()}")
            .header("Accept", "application/json")
    }

    private fun jsonBody(response: Response): JsonObject =
        Json.parseToJsonElement(responseText(response)).jsonObject

    private fun responseText(response: Response, maxBytes: Long = 256 * 1024L): String {
        val source = response.body?.source() ?: return ""
        if (source.request(maxBytes + 1)) throw IOException("API response too large")
        return source.readUtf8()
    }

    private suspend fun <T> Call.read(consume: (Response) -> T): T =
        read(consume, readUploadError = false)

    private suspend fun <T> Call.read(consume: (Response) -> T, readUploadError: Boolean): T = suspendCancellableCoroutine { result ->
        result.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { result.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                val value = runCatching {
                    response.use {
                        if (!it.isSuccessful) {
                            val message = if (readUploadError) runCatching {
                                (jsonBody(it)["message"] as? JsonPrimitive)?.stringOrNull()?.takeIf(String::isNotBlank)
                            }.getOrNull() else null
                            throw SuperlineHttpError(it.code, message)
                        }
                        consume(it)
                    }
                }
                value.fold(result::resume, result::resumeWithException)
            }
        })
    }

    private fun endpoint(raw: String, path: String): String {
        val url = raw.toHttpUrl()
        require('@' !in raw && allows(url, path))
        return url.toString()
    }

    private fun page(raw: String, path: String): String = endpoint(
        if (raw == path) origin.resolve(path).toString() else raw,
        path,
    )

    private fun allows(url: HttpUrl, path: String): Boolean {
        val origin = origin
        return safeUrl(url) && url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port &&
            url.encodedPath == path
    }

    private fun safeUrl(url: HttpUrl) =
        url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() && url.query == null && url.fragment == null

    private fun addressAllowed(host: String): Boolean =
        host !in setOf("0.0.0.0", "::", "metadata.google.internal") &&
            !host.startsWith("169.254.") && !host.startsWith("fd00:ec2:") && !host.startsWith("fe80:")

    private fun modelId(value: String) = value.matches(Regex("[a-zA-Z0-9._:/-]{1,100}"))
    private fun JsonObject.obj(key: String) = getValue(key).jsonObject
    private fun JsonPrimitive.stringOrNull(): String? = contentOrNull?.takeIf { isString && it.isNotBlank() }
    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.stringOrNull() ?: error("Invalid API field")
    private fun JsonObject.optionalGreeting(): String? {
        val greeting = (get("greeting") as? JsonPrimitive)?.stringOrNull()?.trim() ?: return null
        val length = greeting.codePointCount(0, greeting.length).coerceAtMost(MAX_GREETING_LENGTH)
        return greeting.substring(0, greeting.offsetByCodePoints(0, length)).trimEnd()
    }

    private fun JsonObject.flag(key: String) = getValue(key).jsonPrimitive.let {
        require(!it.isString)
        it.boolean
    }
    private fun JsonObject.date(legacy: JsonObject = this) = ServerDate(
        (get("today") as? JsonPrimitive)?.stringOrNull() ?: legacy.string("today"),
        (get("server_time") as? JsonPrimitive)?.stringOrNull() ?: legacy.string("server_time"),
        (get("mode") as? JsonPrimitive)?.stringOrNull(),
        (get("tz") as? JsonPrimitive)?.stringOrNull(),
    )

    private inline fun <reified T> JsonObject.optional(key: String): T? =
        get(key)?.takeUnless { it == JsonNull }?.let { bootstrapJson.decodeFromJsonElement<T>(it) }

    companion object {
        internal val managedHttp = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .connectionPool(ConnectionPool(5, 4, TimeUnit.SECONDS)).retryOnConnectionFailure(false).build()
        private val bootstrapJson = Json { ignoreUnknownKeys = true }
        /** The app's version code on the bootstrap request. */
        const val APP_BUILD_HEADER = "X-SuperLine-Build"
        private const val MAX_GREETING_LENGTH = 200
        // Recognition (OCR and structuring) can take well over a minute; the server keeps working after the app gives up.
        const val UPLOAD_TIMEOUT_SECONDS = 120L

        /** A request the server will refuse again unchanged; authentication and throttling stay retryable. */
        fun permanentRejection(status: Int) = status in 400..499 && status !in setOf(401, 403, 408, 425, 429)
        // The managed model is DeepSeek (deepseek-flash) behind the proxy: it takes Mika's own DeepSeek preset (1M context),
        // so a change to the preset reaches the managed model too. A smaller window made every phone step compact away the
        // page it had just read.
        val modelCapabilities: Capabilities get() = ProviderPresets.all.first { "deepseek" in it.familyTokens }.capabilities

        const val SPEECH_MODEL = "superline-voice"
        const val SPEECH_PATH = "/v1/audio/speech"
        /** The relay's voices; the first is the default. Text is capped at 5,000 characters by the server. */
        val speechCapabilities = TtsCapabilities(voices = linkedSetOf("stella", "tide"), maxChars = 5_000, formats = setOf("pcm", "wav"))
        const val SPEECH_SAMPLE_RATE = 24_000
        // The relay answers once its upstream sent the first audio; a stall this long between bytes is a failure.
        private const val SPEECH_READ_TIMEOUT_SECONDS = 15L
        private const val RATE_HEADER = "x-audio-sample-rate"
        private const val CHANNELS_HEADER = "x-audio-channels"

        /** Names the relay's PCM format on a successful `audio/pcm` answer that does not name one itself. */
        internal fun withSpeechFormat(response: Response): Response {
            val type = response.body?.contentType()
            if (!response.isSuccessful || type == null || type.type != "audio" || type.subtype != "pcm") return response
            if (response.header(RATE_HEADER) != null || response.header(CHANNELS_HEADER) != null) return response
            return response.newBuilder().header(RATE_HEADER, SPEECH_SAMPLE_RATE.toString()).header(CHANNELS_HEADER, "1").build()
        }
    }
}

class SuperlineHttpError(val status: Int, internal val uploadMessage: String? = null) : IOException("SuperLine request failed")

/** A pool that closes each connection once its exchange ends, for calls that must not retry on a stale socket. */
fun singleUseConnections() = ConnectionPool(0, 1, TimeUnit.SECONDS)
