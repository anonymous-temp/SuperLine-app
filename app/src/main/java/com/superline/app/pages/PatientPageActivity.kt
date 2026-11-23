package com.superline.app.pages

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.theme.MikaIcons
import com.superline.app.bootstrap.PatientLoadingDots
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.components.TopBar
import com.wangzan101.mika.ui.theme.MikaSpace
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.appearanceDark
import com.wangzan101.mika.ui.theme.systemBarsFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class PatientPageActivity : ComponentActivity() {
    private var selectedPage by mutableStateOf(PatientPage.Trajectory)
    private var error by mutableStateOf(false)
    private var loading by mutableStateOf(true)
    private var obtainingLink = false
    private var expiry = PageExpiryRetry()
    private var loadRetry = PageLoadRetry()
    private var web: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = savedInstanceState?.getString(EXTRA_PAGE) ?: intent.getStringExtra(EXTRA_PAGE)
        selectedPage = PatientPage.entries.firstOrNull { it.key == key } ?: return finish()
        val installation = (application as MikaApp).managedInstallation
        if (installation.patientPageTitle(selectedPage) == null) return finish()
        // The chat that shows the same records is not secure-flagged; debug builds keep pages capturable for acceptance.
        if (!com.wangzan101.mika.BuildConfig.DEBUG) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            val enabled by installation.medicalEnabled.collectAsState()
            LaunchedEffect(enabled) { if (!enabled) finish() }
            if (!enabled) return@setContent
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            MikaTheme(dark = dark) {
                val background = MikaTheme.colors.bg
                Column(Modifier.fillMaxSize().background(background).systemBarsPadding()) {
                    TopBar(installation.patientPageTitle(selectedPage).orEmpty(), left = MikaIcons.Back,
                        leftLabel = stringResource(R.string.back), onLeft = ::finish)
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        // The page follows the app's own light/dark choice, not only the system's: the web view sees
                        // the same night flag, and is rebuilt (reloaded) when it changes.
                        key(dark) { AndroidView(
                            factory = { context ->
                                WebView(themedContext(context, dark)).also { view ->
                                    web = view
                                    view.layoutParams = ViewGroup.LayoutParams(PatientPageWebLayout.WIDTH, PatientPageWebLayout.HEIGHT)
                                    configure(view, dark)
                                    load(selectedPage, view)
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                            update = { it.setBackgroundColor(background.toArgb()) },
                            onRelease = { view ->
                                if (web === view) web = null
                                view.stopLoading()
                                view.destroy()
                            },
                        ) }
                        if (error || loading) Box(
                            Modifier.fillMaxSize().background(background).padding(MikaSpace.Page),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (error) StateCard(MikaIcons.Info, "这页没打开", tone = TileTone.Warn) {
                                MikaButton("再试一次", {
                                    expiry = PageExpiryRetry()
                                    loadRetry = PageLoadRetry()
                                    web?.let { load(selectedPage, it) }
                                })
                            } else PatientLoadingDots()
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(EXTRA_PAGE, selectedPage.key)
        super.onSaveInstanceState(outState)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun themedContext(base: Context, dark: Boolean): Context = object : ContextThemeWrapper(base, 0) {}.also {
        it.applyOverrideConfiguration(Configuration(base.resources.configuration).apply { uiMode = nightUiMode(uiMode, dark) })
    }

    private fun configure(view: WebView, dark: Boolean) {
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        // Pages carry a light and a dark style of their own (prefers-color-scheme); the fallback darkens a page that has none.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.settings, dark)
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            @Suppress("DEPRECATION")
            WebSettingsCompat.setForceDark(view.settings, if (dark) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
                @Suppress("DEPRECATION")
                WebSettingsCompat.setForceDarkStrategy(view.settings, WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING)
            }
        }
        view.visibility = View.INVISIBLE
    }

    private fun load(page: PatientPage, view: WebView) {
        if (obtainingLink) return
        obtainingLink = true
        loading = true
        error = false
        view.visibility = View.INVISIBLE
        lifecycleScope.launch {
            var linkFailed = false
            try {
                val link = (application as MikaApp).managedInstallation.patientPageLink(page)
                    ?: error("Patient page unavailable")
                val policy = PatientPagePolicy(link, page)
                val ticket = checkNotNull(link.queryParameter("t"))
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame) return true
                        val uri = request.url
                        val target = uri.toString().toHttpUrlOrNull() ?: return true
                        if (policy.isPage(target) || target == link) return false
                        val otherPage = policy.linkedPage(target)
                        if (otherPage != null && request.hasGesture() &&
                            (application as MikaApp).managedInstallation.patientPageTitle(otherPage) != null) {
                            selectedPage = otherPage
                            expiry = PageExpiryRetry()
                            load(otherPage, view)
                            return true
                        }
                        if (policy.isExternalSource(target, ticket, request.hasGesture())) {
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
                                .onFailure { Toast.makeText(this@PatientPageActivity, "原文打不开。", Toast.LENGTH_SHORT).show() }
                        }
                        return true
                    }

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val target = request.url.toString().toHttpUrlOrNull()
                        if (target != null && (if (request.isForMainFrame) policy.isPage(target) || target == link
                            else policy.isResource(target))) return null
                        return WebResourceResponse("text/plain", "UTF-8", null)
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        if (view.webViewClient !== this || obtainingLink || error) return
                        loading = false
                        view.visibility = View.VISIBLE
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
                        if (view.webViewClient === this && request.isForMainFrame && !obtainingLink) retryOrFail(page, view)
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (view.webViewClient !== this || obtainingLink) return
                        val status = response.statusCode
                        val authFailure = status in setOf(401, 403) &&
                            (request.isForMainFrame || request.url.path?.startsWith("/m/api/") == true)
                        if (authFailure && expiry.take(status)) load(page, view)
                        else if (authFailure || request.isForMainFrame) retryOrFail(page, view)
                    }
                }
                CookieManager.getInstance().apply {
                    setCookie(link.newBuilder().encodedPath("/").query(null).build().toString(), pageCookie(ticket, link.isHttps))
                    flush()
                }
                view.loadUrl(link.toString())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                linkFailed = true
            } finally {
                obtainingLink = false
            }
            if (linkFailed) retryOrFail(page, view)
        }
    }

    /** A first load that fails is tried once more with a fresh link before the patient sees "没打开". */
    private fun retryOrFail(page: PatientPage, view: WebView) {
        if (loadRetry.take()) load(page, view) else fail(view)
    }

    private fun fail(view: WebView) {
        loading = false
        error = true
        view.visibility = View.INVISIBLE
    }

    companion object {
        private const val EXTRA_PAGE = "com.superline.app.patient_page"
        fun open(context: Context, page: PatientPage) {
            context.startActivity(Intent(context, PatientPageActivity::class.java).putExtra(EXTRA_PAGE, page.key))
        }
    }
}
