package com.tossfront.launcher.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Message
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import org.json.JSONObject

data class BridgeAuthRequest(
    val sessionKey: String,
    val loginUrl: String,
    val cookieDomain: String,
    val requiredCookies: List<String> = emptyList(),
    val title: String = "서비스 로그인"
) {
    companion object {
        fun defaultGrok(): BridgeAuthRequest = BridgeAuthRequest(
            sessionKey = "grok",
            loginUrl = "https://accounts.x.ai/sign-in?redirect=grok-com",
            cookieDomain = "https://grok.com",
            requiredCookies = listOf("sso", "sso-rw"),
            title = "Grok 로그인"
        )

        fun fromJson(raw: String): BridgeAuthRequest? = runCatching {
            val o = JSONObject(raw)
            val key = o.optString("sessionKey", "").trim()
            val loginUrl = o.optString("loginUrl", "").trim()
            val cookieDomain = o.optString("cookieDomain", "").trim().ifBlank { loginUrl }
            if (key.isBlank() || !(loginUrl.startsWith("http://") || loginUrl.startsWith("https://"))) {
                return null
            }
            if (!(cookieDomain.startsWith("http://") || cookieDomain.startsWith("https://"))) {
                return null
            }
            val reqArr = o.optJSONArray("requiredCookies")
            val reqList = mutableListOf<String>()
            if (reqArr != null) {
                for (i in 0 until reqArr.length()) {
                    val item = reqArr.optString(i, "").trim()
                    if (item.isNotBlank()) reqList.add(item)
                }
            }
            val title = o.optString("title", "").trim().ifBlank { "$key 로그인" }
            BridgeAuthRequest(
                sessionKey = key,
                loginUrl = loginUrl,
                cookieDomain = cookieDomain,
                requiredCookies = reqList,
                title = title
            )
        }.getOrNull()

        fun hasRequiredCookies(cookieHeader: String?, requiredCookies: List<String>): Boolean {
            val raw = cookieHeader?.trim().orEmpty()
            if (raw.isBlank()) return false
            if (requiredCookies.isEmpty()) return true
            val pairs = raw.split(";").mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null
                else part.substring(0, idx).trim() to part.substring(idx + 1).trim()
            }
            return requiredCookies.any { req ->
                pairs.any { (k, v) -> k.equals(req, ignoreCase = true) && v.isNotBlank() }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BridgeAuthWebViewOverlay(
    request: BridgeAuthRequest,
    onSessionCaptured: (sessionKey: String, cookie: String) -> Unit,
    onClose: () -> Unit
) {
    var progress by remember(request) { mutableIntStateOf(0) }
    var currentUrl by remember(request) { mutableStateOf(request.loginUrl) }
    var detectedCookie by remember(request) { mutableStateOf<String?>(null) }
    var completed by remember(request) { mutableStateOf(false) }
    var webViewRef by remember(request) { mutableStateOf<WebView?>(null) }

    val targetHost = remember(request.cookieDomain) {
        runCatching { Uri.parse(request.cookieDomain).host.orEmpty().lowercase() }.getOrDefault("")
    }

    fun readTargetCookies(): String? {
        val cm = CookieManager.getInstance()
        val raw = cm.getCookie(request.cookieDomain).orEmpty().trim()
        return if (BridgeAuthRequest.hasRequiredCookies(raw, request.requiredCookies)) raw else null
    }

    fun finishWithCookie(cookie: String) {
        if (completed) return
        completed = true
        runCatching { CookieManager.getInstance().flush() }
        onSessionCaptured(request.sessionKey, cookie)
    }

    // Periodically check CookieManager for a valid session on cookieDomain
    LaunchedEffect(request) {
        var settledTicks = 0
        while (!completed) {
            delay(1000L)
            val cookie = readTargetCookies()
            if (cookie != null) {
                detectedCookie = cookie
                val curHost = runCatching { Uri.parse(currentUrl).host.orEmpty().lowercase() }.getOrDefault("")
                val onTargetHost = targetHost.isBlank() ||
                    curHost == targetHost ||
                    curHost.endsWith(".$targetHost")
                val isSignInPage = currentUrl.contains("sign-in", ignoreCase = true) ||
                    currentUrl.contains("signin", ignoreCase = true)
                if (onTargetHost && !isSignInPage) {
                    settledTicks++
                    if (settledTicks >= 2) {
                        finishWithCookie(cookie)
                        break
                    }
                }
            }
        }
    }

    DisposableEffect(request) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF080C13))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0E1522))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = request.title,
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (detectedCookie != null) {
                        "로그인 세션 감지됨 · 자동 연동 중..."
                    } else {
                        val hostLabel = targetHost.ifBlank { request.sessionKey }
                        "${hostLabel}에 로그인하면 자동으로 기기에 연동됩니다"
                    },
                    color = if (detectedCookie != null) Color(0xFF34D399) else Color(0xFF94A3B8),
                    fontSize = 12.sp
                )
            }
            if (detectedCookie != null) {
                Button(
                    onClick = { detectedCookie?.let { finishWithCookie(it) } },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981))
                ) {
                    Text("연동 완료", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.width(6.dp))
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "닫기", tint = Color.White)
            }
        }

        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                color = Color(0xFF38BDF8),
                trackColor = Color(0xFF1E293B),
                modifier = Modifier.fillMaxWidth()
            )
        }

        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    val parentWebView = this
                    webViewRef = this
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.setSupportMultipleWindows(true)
                    settings.userAgentString =
                        "Mozilla/5.0 (Linux; Android 11; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.6099.230 Mobile Safari/537.36"

                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            progress = newProgress
                        }

                        override fun onCreateWindow(
                            view: WebView?,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: Message?
                        ): Boolean {
                            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                            val popup = WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        popupView: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val targetUrl = request?.url?.toString()
                                        if (!targetUrl.isNullOrBlank()) {
                                            parentWebView.loadUrl(targetUrl)
                                        }
                                        popupView?.destroy()
                                        return true
                                    }
                                }
                            }
                            transport.webView = popup
                            resultMsg.sendToTarget()
                            return true
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            if (!url.isNullOrBlank()) currentUrl = url
                            readTargetCookies()?.let { detectedCookie = it }
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val u = request?.url?.toString() ?: return false
                            return !(u.startsWith("http://") || u.startsWith("https://"))
                        }
                    }

                    loadUrl(request.loginUrl)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )
    }
}
