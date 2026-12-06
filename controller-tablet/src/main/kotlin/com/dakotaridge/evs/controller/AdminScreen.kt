package com.dakotaridge.evs.controller

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * The hub's admin page, inside the app: the same page and the same password as in a
 * browser (http://<hub>:8080/admin), so it always matches the hub. Closing it signs out,
 * so whoever picks up the tablet next needs the password again.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AdminScreen(hubHttp: String, onClose: () -> Unit) {
    val web = remember { mutableStateOf<WebView?>(null) }
    // Uploads (videos, logo, apps) from the tablet's files.
    val pending = remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        pending.value?.onReceiveValue(uris.toTypedArray()); pending.value = null
    }
    fun close() {
        // Sign out on the hub too, then forget the session here.
        web.value?.evaluateJavascript("fetch('/admin/api/logout',{method:'POST',credentials:'same-origin'})", null)
        CookieManager.getInstance().removeAllCookies(null)
        onClose()
    }
    BackHandler { if (web.value?.canGoBack() == true) web.value?.goBack() else close() }
    DisposableEffect(Unit) { onDispose { CookieManager.getInstance().removeAllCookies(null) } }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Admin", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.width(16.dp))
                Text("Closing signs out", style = MaterialTheme.typography.bodyMedium, color = EvsColors.muted)
                Spacer(Modifier.weight(1f))
                Button(onClick = ::close) { Text("Close") }
            }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        // Only the hub's admin page here; any other link opens nowhere.
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean =
                                !request.url.toString().startsWith(hubHttp)
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                                pending.value?.onReceiveValue(null)
                                pending.value = callback
                                val types = params.acceptTypes.flatMap { it.split(',') }.map { it.trim() }.filter { '/' in it }
                                runCatching { pick.launch(types.ifEmpty { listOf("*/*") }.toTypedArray()) }
                                    .onFailure { callback.onReceiveValue(null); pending.value = null }
                                return true
                            }
                        }
                        CookieManager.getInstance().removeAllCookies(null)
                        loadUrl("$hubHttp/admin")
                        web.value = this
                    }
                },
                onRelease = { it.destroy() },
            )
        }
    }
}
