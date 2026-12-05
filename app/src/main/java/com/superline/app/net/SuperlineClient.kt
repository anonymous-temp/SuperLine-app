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
import com.wangzan101.mika.core.search.DeepSeekSearch
import com.wangzan101.mika.core.search.WebSearch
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
    /** superline: Called with the server's date from replies that carry one (bootstrap, model proxy headers). */
    @Volatile internal var serverDateListener: ((ServerDate) -> Unit)? = null

    // superline: Every request to our server names the installed build; the server decides from it what this build can
    // parse (for example the voice block of the bootstrap).
    private val direct = http.newBuilder().followRedirects(false).followSslRedirects(false)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header(APP_BUILD_HEADER, com.wangzan101.mika.BuildConfig.VERSION_CODE.toString()).build())
        }.build()

    /**
     * superline: How API calls use connections depends on the entry. The plain-HTTP entry (uvicorn, used in the lab)
     * closes idle keep-alive sockets on its own schedule, without a Connection: close; without retries a reused socket
     * that was just closed fails before the request reaches the server, so there each call opens its own connection.
     * The public HTTPS entry is nginx with HTTP/2: a closing connection says so with GOAWAY, one connection carries
     * every call at once, and a fresh one costs a TCP and a TLS handshake over a slow overseas route. There the calls
     * share a pool that drops a connection after [HTTPS_IDLE_SECONDS] idle (nginx keeps one 75 s), and a ping every
     * [HTTPS_PING_SECONDS] finds a connection the network dropped before a call is lost on it. Blind retries stay off:
     * several of these calls are not idempotent. The choice follows the current origin, which [useBase] can change.
     */
    private val pooled = direct.newBuilder().connectionPool(httpsPool).pingInterval(HTTPS_PING_SECONDS, TimeUnit.SECONDS).build()
    private val plainApiHttp = apiClient(direct.newBuilder().connectionPool(singleUseConnections()).build())
    private val pooledApiHttp = apiClient(pooled)
    private val apiHttp: OkHttpClient get() = if (origin.isHttps) pooledApiHttp else plainApiHttp
    private val plainUploadHttp = plainApiHttp.newBuilder().callTimeout(uploadTimeoutSeconds, TimeUnit.SECONDS).build()
    private val pooledUploadHttp = pooledApiHttp.newBuilder().callTimeout(uploadTimeoutSeconds, TimeUnit.SECONDS).build()
    private val uploadHttp: OkHttpClient get() = if (origin.isHttps) pooledUploadHttp else plainUploadHttp
    // DeepSeek's own search takes up to 8 s on the server, behind a slow route; the 10 s of an API call is too tight.
    private val plainSearchHttp = plainApiHttp.newBuilder().callTimeout(SEARCH_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    private val pooledSearchHttp = pooledApiHttp.newBuilder().callTimeout(SEARCH_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    private val inboxHttp = direct.newBuilder().connectionPool(ConnectionPool()).callTimeout(38, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS).build()
    // superline: Over HTTPS the model shares the API pool too: a step every ~10 s outlives the 4 s pool of plain HTTP,
    // so each step paid a fresh handshake. A call lost on a stale connection is asked once more by ManagedProxyModel.
    private val plainModelHttp = modelClient(direct)
    private val pooledModelHttp = modelClient(pooled)

    private fun apiClient(base: OkHttpClient) =
        base.newBuilder().retryOnConnectionFailure(false).callTimeout(10, TimeUnit.SECONDS).build()

    private fun modelClient(base: OkHttpClient) = base.newBuilder().retryOnConnectionFailure(false).readTimeout(90, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            if (!allows(request.url, "/v1/chat/completions") || request.method != "POST") throw IOException("Invalid model route")
            if ((request.body?.contentLength() ?: 0) > MAX_MODEL_REQUEST_BYTES) throw IOException("Model request too large")
            val response = chain.proceed(request)
            // superline: The proxy stamps its replies with the server's time; the prompt clock takes it as a reading.
            serverDateListener?.let { listener ->
                proxyDate(response.header(TIME_HEADER), response.header(TODAY_HEADER))?.let(listener)
            }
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
        // (1.0.2 and 1.0.3 crash when it appears; see ConditionalCallbackScanTest). The build header rides on every request.
        val root = apiHttp.newCall(request("/app/v1/bootstrap").build()).read { response ->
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
        val clock = (wireClock ?: root).date(root)
        return BootstrapConfig(
            patient = BootstrapConfig.Patient(id, patient.string("alias")),
            assistant = BootstrapConfig.Assistant(
                personaPrompt = assistant.string("persona_prompt"),
                greeting = assistant.optionalGreeting(),
            ),
            model = BootstrapConfig.Model(endpoint(model.string("base_url"), "/v1"), main, (listOf(main) + options).distinct(),
                vision = (model["vision"] as? JsonPrimitive)?.booleanOrNull == true),
            mcp = BootstrapConfig.Mcp(endpoint(mcp.string("url"), "/mcp"), lan, mcp.flag("trust_readonly")),
            pages = BootstrapConfig.Pages(
                page(pages.string("trajectory"), "/m/trajectory"),
                page(pages.string("memory"), "/m/memory"),
                page(pages.string("foryou"), "/m/foryou"),
            ),
            clock = clock,
            version = (root["version"] as? JsonPrimitive)?.intOrNull ?: 1,
            medicalLayer = medical,
            voice = root.optional<ManagedVoice>("voice"),
            documents = documents,
            apiBase = (root["api_base"] as? JsonPrimitive)?.stringOrNull(),
            // superline: A malformed block reads as absent: the 1.0.5 behaviour (no cloud, no executor mode).
            executor = runCatching { root.optional<com.superline.app.bootstrap.ExecutorConfig>("executor") }.getOrNull(),
            cloudErrands = runCatching { root.optional<com.superline.app.bootstrap.CloudErrandsConfig>("cloud_errands") }.getOrNull(),
        ).also { serverDateListener?.invoke(clock) }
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

    /** superline: A realtime call's transcript (round 25); the server shows only the owner's calls (404 otherwise). */
    internal suspend fun realtimeCall(id: String): JsonObject {
        require(REALTIME_CALL_ID.matches(id))
        return get("/app/v1/realtime/calls/$id")
    }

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

    // ---------- superline: cloud errands (server: docs/design/cloud-local-phones.md, docs/contracts/08-app-and-web.md "Cloud errands") ----------

    /**
     * Long-polls (a step's progress, its frames, the executor's control) wait up to 20 s on the server. They go over their
     * own pool with the inbox's timeouts; frames are JPEG bodies, so a plain HTTP long-poll needs nothing the client does
     * not already do (no WebSocket, nothing new in the entry's proxy).
     */
    private val pollHttp = direct.newBuilder().connectionPool(ConnectionPool()).retryOnConnectionFailure(false)
        .callTimeout(35, TimeUnit.SECONDS).readTimeout(32, TimeUnit.SECONDS).build()

    /** A new cloud step, or the one [requestId] already started; null when the server cannot take it on the cloud now. */
    internal suspend fun startErrand(requestId: String, goal: String, title: String): JsonObject? = try {
        apiHttp.newCall(jsonPost("/app/v1/errands", buildJsonObject {
            put("request_id", requestId)
            put("goal", goal)
            put("title", title)
        })).read(::jsonBody, readUploadError = false, readErrorCode = true)
    } catch (e: SuperlineHttpError) {
        // A proxy can send the same HTTP status after the server has accepted the step.
        if (e.errorCode == "cloud_unavailable") null else throw e
    }

    internal suspend fun errand(id: String, after: Long, status: String?, wait: Int): JsonObject {
        val path = errandPath(id, "")
        val url = request(path).build().url.newBuilder().addQueryParameter("after", after.toString())
            .addQueryParameter("wait", wait.coerceIn(0, 20).toString())
            .apply { status?.let { addQueryParameter("status", it) } }.build()
        return pollHttp.newCall(request(path).url(url).build()).read(::jsonBody)
    }

    internal suspend fun stopErrand(id: String): JsonObject = post(errandPath(id, "/stop"), buildJsonObject {})

    internal suspend fun watchErrand(id: String, watching: Boolean) {
        post(errandPath(id, "/watch"), buildJsonObject { put("watching", watching) })
    }

    /** The cloud phone's newest frame after [after]: its number and JPEG bytes, or null when none came within [wait] s. */
    internal suspend fun errandFrame(id: String, after: Long, wait: Int): Pair<Long, ByteArray>? {
        val path = errandPath(id, "/frame")
        val url = request(path).build().url.newBuilder().addQueryParameter("after", after.toString())
            .addQueryParameter("wait", wait.coerceIn(0, 10).toString()).build()
        return pollHttp.newCall(request(path).url(url).header("Accept", "image/jpeg").build()).read { response ->
            if (response.code == 204) null
            else {
                val seq = response.header("X-Frame-Seq")?.toLongOrNull()?.takeIf { it > 0 } ?: throw IOException("Invalid frame")
                seq to responseBytes(response, FRAME_MAX_BYTES)
            }
        }
    }

    /** Executor mode: the inbox as raw JSON; [com.superline.core.cloud.ExecutorInbox] reads the rows it acts on. */
    internal suspend fun executorInbox(since: Long): JsonObject {
        require(since >= 0)
        val request = request("/app/v1/inbox")
        val url = request.build().url.newBuilder()
            .addQueryParameter("since", since.toString()).addQueryParameter("wait", "25").build()
        return inboxHttp.newCall(request.url(url).build()).read(::jsonBody)
    }

    internal suspend fun claimStep(id: String): JsonObject = post(stepPath(id, "/start"), buildJsonObject {})

    internal suspend fun stepControl(id: String, watching: Boolean, wait: Int): JsonObject {
        val path = stepPath(id, "/control")
        val url = request(path).build().url.newBuilder().addQueryParameter("watching", if (watching) "1" else "0")
            .addQueryParameter("wait", wait.coerceIn(0, 20).toString()).build()
        return pollHttp.newCall(request(path).url(url).build()).read(::jsonBody)
    }

    internal suspend fun stepEvents(id: String, titles: List<String>): JsonObject = post(stepPath(id, "/events"), buildJsonObject {
        put("events", JsonArray(titles.take(20).map { title -> buildJsonObject { put("title", title) } }))
    })

    internal suspend fun stepFrame(id: String, jpeg: ByteArray): JsonObject {
        require(jpeg.size <= FRAME_MAX_BYTES)
        val path = stepPath(id, "/frame")
        return apiHttp.newCall(request(path).post(jpeg.toRequestBody("image/jpeg".toMediaType())).build()).read(::jsonBody)
    }

    internal suspend fun finishStep(id: String, body: JsonObject) {
        try {
            apiHttp.newCall(jsonPost(stepPath(id, "/finish"), body)).read({})
        } catch (e: SuperlineHttpError) {
            if (e.status != 409) throw e
            // A conflict can be transient. Only an explicit stop settles an unacknowledged result.
            if (stepControl(id, false, 0)["cancel"] != JsonPrimitive(true)) throw e
        }
    }

    private fun errandPath(id: String, suffix: String): String {
        require(com.superline.core.cloud.CLOUD_ERRAND_ID.matches(id))
        return "/app/v1/errands/$id$suffix"
    }

    private fun stepPath(id: String, suffix: String): String {
        require(com.superline.core.cloud.CLOUD_ERRAND_ID.matches(id))
        return "/app/v1/executor/steps/$id$suffix"
    }

    private fun responseBytes(response: Response, maxBytes: Long): ByteArray {
        val source = response.body?.source() ?: return ByteArray(0)
        if (source.request(maxBytes + 1)) throw IOException("API response too large")
        return source.readByteArray()
    }

    suspend fun ackInbox(id: Long) {
        require(id > 0)
        val request = request("/app/v1/inbox/$id/ack").post(ByteArray(0).toRequestBody()).build()
        apiHttp.newCall(request).read { Unit }
    }

    /**
     * superline: Web search through our server: `POST /v1/tools/search` speaks DeepSeek's own request and reply, and
     * takes the device token as its key, so upstream's DeepSeek client is used unchanged. It goes over this client's
     * connections (no user proxy), not the proxy-aware client upstream's search uses.
     */
    fun webSearch(): WebSearch = DeepSeekSearch(
        token(), if (origin.isHttps) pooledSearchHttp else plainSearchHttp, checkNotNull(origin.resolve(SEARCH_PATH)),
    )

    /** The client API calls use now; for tests of the connection policy. */
    internal val apiConnections: OkHttpClient get() = apiHttp

    private val modelBase get() = origin.resolve("/v1").toString()

    fun model(name: String, apiKey: String = token(), baseUrl: String = modelBase, vision: Boolean = false) = ManagedProxyModel(OpenAiCompatModel(
        endpoint(baseUrl, "/v1"), apiKey, name, capabilitiesFor(vision), if (origin.isHttps) pooledModelHttp else plainModelHttp,
        allowUnterminatedBufferedSse = false,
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

    /** superline: The sign-in methods the server offers; asked without the device token, before there is an account. */
    internal suspend fun loginMethods(): com.superline.app.bootstrap.LoginMethods =
        com.superline.app.bootstrap.LoginMethods.decode(publicRequest("/app/v1/auth/methods", "application/json").read(::jsonBody))

    /** superline: Text a sign-in code to [phone]; returns the seconds before another may be asked for. */
    internal suspend fun sendSmsCode(phone: String): Int =
        accountPost("/app/v1/auth/sms/send", buildJsonObject { put("phone", phone) }).let { reply ->
            (reply["resend_after"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..3600 }
                ?: com.superline.app.bootstrap.PhoneLogin.DEFAULT_RESEND_SECONDS
        }

    /** superline: Prove [phone] with its code; the installation then holds the account that owns the number. */
    internal suspend fun verifySmsCode(phone: String, code: String): JsonObject =
        accountPost("/app/v1/auth/sms/verify", buildJsonObject {
            put("phone", phone)
            put("code", code)
        })

    /** superline: The masked number bound to this account, or null. */
    internal suspend fun accountPhone(): String? =
        (get("/app/v1/account/phone")["phone"] as? JsonPrimitive)?.stringOrNull()?.takeIf { it.length <= 32 }

    /** A call whose refusal names a stable `reason` (and maybe `Retry-After`), kept on the [SuperlineHttpError]. */
    private suspend fun accountPost(path: String, body: JsonObject): JsonObject =
        apiHttp.newCall(jsonPost(path, body)).read(::jsonBody, readUploadError = false, readReason = true)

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

    private suspend fun <T> Call.read(
        consume: (Response) -> T,
        readUploadError: Boolean,
        readReason: Boolean = false,
        readErrorCode: Boolean = false,
    ): T = suspendCancellableCoroutine { result ->
        result.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { result.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                val value = runCatching {
                    response.use {
                        if (!it.isSuccessful) {
                            val error = if (readUploadError || readReason || readErrorCode) runCatching { jsonBody(it) }.getOrNull() else null
                            val message = if (readUploadError) {
                                (error?.get("message") as? JsonPrimitive)?.stringOrNull()?.takeIf(String::isNotBlank)
                            } else null
                            // superline: Only a short identifier is kept; the reason picks the words the person reads.
                            val reason = if (readReason) {
                                (error?.get("reason") as? JsonPrimitive)?.stringOrNull()?.takeIf { r -> REASON.matches(r) }
                            } else null
                            val retryAfter = it.header("Retry-After")?.trim()?.toIntOrNull()?.takeIf { s -> s in 1..86_400 }
                            val code = if (readErrorCode) {
                                ((error?.get("error") as? JsonObject)?.get("code") as? JsonPrimitive)?.stringOrNull()
                            } else null
                            throw SuperlineHttpError(it.code, message, reason, retryAfter, code)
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
        /** The app's version code, on every request to our server. */
        const val APP_BUILD_HEADER = "X-SuperLine-Build"
        /** A refusal's `reason` as the server writes it: a short lower-case identifier. */
        private val REASON = Regex("[a-z0-9_]{1,64}")
        /** A realtime call id as it may stand in a path. */
        private val REALTIME_CALL_ID = Regex("[A-Za-z0-9_-]{1,40}")
        /** The server's time and date on every reply of the model proxy. */
        internal const val TIME_HEADER = "X-Superline-Time"
        internal const val TODAY_HEADER = "X-Superline-Today"
        internal const val SEARCH_PATH = "/v1/tools/search"
        /** HTTPS connections idle longer than this are closed here, before nginx closes them (75 s). */
        const val HTTPS_IDLE_SECONDS = 60L
        /** An HTTP/2 ping at this interval; a connection whose ping goes unanswered is dropped from the pool. */
        const val HTTPS_PING_SECONDS = 30L
        const val SEARCH_TIMEOUT_SECONDS = 20L
        /** One pool for every client of the HTTPS entry, so a call finds the connection another call opened. */
        internal val httpsPool = ConnectionPool(5, HTTPS_IDLE_SECONDS, TimeUnit.SECONDS)

        /** The proxy's time header as a server date; null when absent, malformed or not the date the proxy named. */
        internal fun proxyDate(time: String?, today: String?): ServerDate? = time?.let {
            runCatching { ServerDate(today ?: java.time.OffsetDateTime.parse(it).toLocalDate().toString(), it) }.getOrNull()
        }
        private const val MAX_GREETING_LENGTH = 200
        /** superline: The largest cloud phone frame either way (the server takes 256 KB). */
        const val FRAME_MAX_BYTES = 256 * 1024L
        // Recognition (OCR and structuring) can take well over a minute; the server keeps working after the app gives up.
        const val UPLOAD_TIMEOUT_SECONDS = 120L

        /** A request the server will refuse again unchanged; authentication and throttling stay retryable. */
        fun permanentRejection(status: Int) = status in 400..499 && status !in setOf(401, 403, 408, 425, 429)
        // The managed model is DeepSeek (deepseek-flash) behind the proxy: it takes Mika's own DeepSeek preset (1M context),
        // so a change to the preset reaches the managed model too. A smaller window made every phone step compact away the
        // page it had just read.
        val modelCapabilities: Capabilities get() = ProviderPresets.all.first { "deepseek" in it.familyTokens }.capabilities

        /**
         * superline: The preset says the model takes no images; deepseek-flash has taken them since 2026-08-21. Whether an
         * installation sends screenshots is the server's call (bootstrap `model.vision`), so it can be tried on one account
         * and turned off again without a new build.
         */
        fun capabilitiesFor(vision: Boolean): Capabilities = if (vision) modelCapabilities.copy(vision = true) else modelCapabilities

        /**
         * superline: The largest model request the app sends. It was 2 MB, which a long phone task reached on its own
         * (a history of about 570k tokens) and then failed as a model error; screenshots add to it. The server takes 16 MiB.
         */
        const val MAX_MODEL_REQUEST_BYTES = 12_000_000L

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

class SuperlineHttpError(
    val status: Int,
    internal val uploadMessage: String? = null,
    /** superline: The server's stable refusal reason, read only on account calls (sign-in by mobile number). */
    internal val reason: String? = null,
    internal val retryAfterSeconds: Int? = null,
    internal val errorCode: String? = null,
) : IOException("SuperLine request failed")

/** A pool that closes each connection once its exchange ends, for calls that must not retry on a stale socket. */
fun singleUseConnections() = ConnectionPool(0, 1, TimeUnit.SECONDS)
