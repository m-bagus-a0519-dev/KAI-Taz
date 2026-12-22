package com.kaitaz.app.ui.preview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.kaitaz.app.ui.components.BackScaffold
import com.kaitaz.app.ui.theme.KaiTazTheme
import java.io.ByteArrayInputStream

/** Pratinjau HTML offline di proses terpisah (:preview) tanpa akses internet/data app utama. */
class PreviewActivity : ComponentActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val html = intent.getStringExtra(EXTRA_HTML).orEmpty()
        setContent {
            KaiTazTheme {
                BackScaffold("Pratinjau HTML (Offline)", onBack = { finish() }) { pad ->
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.allowFileAccess = false
                                settings.blockNetworkLoads = true
                                webViewClient = object : WebViewClient() {
                                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                        if (request.url.scheme == "about" || request.url.scheme == "data") return null
                                        return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                                    }
                                }
                                loadDataWithBaseURL("about:blank", html, "text/html", "utf-8", null)
                            }
                        },
                        modifier = Modifier.padding(pad).fillMaxSize()
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_HTML = "html"
        fun intent(ctx: Context, html: String): Intent = Intent(ctx, PreviewActivity::class.java).putExtra(EXTRA_HTML, html)
    }
}
