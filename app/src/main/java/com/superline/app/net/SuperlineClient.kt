package com.superline.app.net

import com.superline.app.Product
import com.superline.app.bootstrap.BootstrapConfig
import com.superline.app.bootstrap.ServerDate
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelCatalog
import com.wangzan101.mika.core.model.ModelEndpoint
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.ModelProtocol
import com.wangzan101.mika.core.model.OpenAiCompatModel
import com.wangzan101.mika.core.net.LocalHosts
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody

class SuperlineClient(
    baseUrl: String,
    private val token: () -> String,
    http: OkHttpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(),
) {
    private val origin = baseUrl.toHttpUrl().also {
        require(it.encodedPath == "/" && safeUrl(it) && '@' !in baseUrl && baseUrl == baseUrl.trim())
        require(it.isHttps || LocalHosts.isPrivateOrMesh(it.host))
        require(addressAllowed(it.host))
    }
    private val direct = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val apiHttp = direct.newBuilder().retryOnConnectionFailure(false).callTimeout(10, TimeUnit.SECONDS).build()
    private val modelHttp = direct.newBuilder().readTimeout(90, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            if (!allows(request.url, "/v1/chat/completions") || request.method != "POST") throw IOException("Invalid model route")
            if ((request.body?.contentLength() ?: 0) > 2_000_000) throw IOException("Model request too large")
            val response = chain.proceed(request)
            // The upstream error body may quote prompt or credential data.
            if (response.isSuccessful) response
            else {
                response.body?.close()
                response.newBuilder().body("".toResponseBody()).build()
            }
        }.build()

    suspend fun bootstrap(): BootstrapConfig {
        val root = get("/app/v1/bootstrap")
        val patient = root.obj("patient")
        val id = patient.string("id").also { require(it.matches(Regex("P[0-9]{6}")) && it.drop(1).toInt() in 1..400_000) }
        val assistant = root.obj("assistant")
        require(assistant.string("name") == Product.ASSISTANT)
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
        return BootstrapConfig(
            patient = BootstrapConfig.Patient(id, patient.string("alias")),
            assistant = BootstrapConfig.Assistant(assistant.string("persona_prompt")),
            model = BootstrapConfig.Model(endpoint(model.string("base_url"), "/v1"), main, (listOf(main) + options).distinct()),
            mcp = BootstrapConfig.Mcp(endpoint(mcp.string("url"), "/mcp"), lan, mcp.flag("trust_readonly")),
            pages = BootstrapConfig.Pages(
                page(pages.string("trajectory"), "/m/trajectory"),
                page(pages.string("memory"), "/m/memory"),
                page(pages.string("foryou"), "/m/foryou"),
            ),
            clock = root.date(),
        )
    }

    internal suspend fun patientPageLink(page: com.superline.app.pages.PatientPage): HttpUrl {
        val data = get("/app/v1/page-link", "page" to page.key)
        return com.superline.app.pages.PatientPagePolicy(origin, page).signedLink(data.string("url"))
            ?: throw IOException("Invalid patient page link")
    }

    internal suspend fun submitTurn(turn: com.superline.core.personal.PersonalOutboxTurn): Boolean {
        val response = post("/app/v1/turns", buildJsonObject {
            put("request_id", turn.requestId)
            put("turn", Json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(
                com.superline.core.personal.PersonalTurnPart.serializer(),
            ), turn.parts))
        })
        return response["memory_unavailable"] != JsonPrimitive(true) &&
            (response["accepted"] as? JsonPrimitive)?.let { !it.isString && it.booleanOrNull != null } == true
    }

    suspend fun today(): ServerDate = get("/app/v1/today").date()

    internal val managedMcpUrl = origin.resolve("/mcp").toString()
    private val modelBase = origin.resolve("/v1").toString()

    fun model(name: String, apiKey: String = token()) = ManagedProxyModel(OpenAiCompatModel(
        modelBase, apiKey, name, modelCapabilities, modelHttp,
    ))

    suspend fun listModels(main: String): ModelListResult {
        val models = ModelCatalog(apiHttp).openAiCompat(modelBase, token())
        return if (models is ModelListResult.Ok) ModelListResult.Ok(models.models.map {
            ListedModel(
                it.id, toolCalls = it.id == main,
                endpoint = ModelEndpoint(ModelProtocol.ChatCompletions, modelBase),
            )
        }) else models
    }

    internal suspend fun get(path: String, query: Pair<String, String>? = null): JsonObject =
        api(path, query)

    internal suspend fun post(path: String, body: JsonObject): JsonObject =
        api(path, body = body)

    private suspend fun api(path: String, query: Pair<String, String>? = null, body: JsonObject? = null): JsonObject =
        runInterruptible(Dispatchers.IO) {
            val route = origin.resolve(path) ?: error("Invalid API route")
            check(allows(route, path))
            val url = query?.let { route.newBuilder().addQueryParameter(it.first, it.second).build() } ?: route
            val request = Request.Builder().url(url).header("Authorization", "Bearer ${token()}")
                .header("Accept", "application/json").apply {
                    body?.let { post(it.toString().toRequestBody("application/json".toMediaType())) }
                }.build()
            apiHttp.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw SuperlineHttpError(response.code)
                val source = response.body?.source() ?: throw IOException("Empty API response")
                if (source.request(256 * 1024L + 1)) throw IOException("API response too large")
                Json.parseToJsonElement(source.readUtf8()).jsonObject
            }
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

    private fun allows(url: HttpUrl, path: String) =
        safeUrl(url) && url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port &&
            url.encodedPath == path

    private fun safeUrl(url: HttpUrl) =
        url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() && url.query == null && url.fragment == null

    private fun addressAllowed(host: String): Boolean =
        host !in setOf("0.0.0.0", "::", "metadata.google.internal") &&
            !host.startsWith("169.254.") && !host.startsWith("fd00:ec2:") && !host.startsWith("fe80:")

    private fun modelId(value: String) = value.matches(Regex("[a-zA-Z0-9._:/-]{1,100}"))
    private fun JsonObject.obj(key: String) = getValue(key).jsonObject
    private fun JsonPrimitive.stringOrNull(): String? = contentOrNull?.takeIf { isString && it.isNotBlank() }
    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.stringOrNull() ?: error("Invalid API field")
    private fun JsonObject.flag(key: String) = getValue(key).jsonPrimitive.let {
        require(!it.isString)
        it.boolean
    }
    private fun JsonObject.date() = ServerDate(string("today"), string("server_time"))

    companion object {
        val modelCapabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 32_768, reasoning = false)
    }
}

class SuperlineHttpError(val status: Int) : IOException("Super-Line request failed")
