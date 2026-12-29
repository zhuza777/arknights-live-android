package com.arknightslive.android.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import com.arknightslive.android.capture.CapturedFrame
import com.arknightslive.android.model.EngineSnapshot

/**
 * Headless WebView hosting the bundled v0.4.0 LiveEngine and mobile simulator.
 * Attached as a 1x1 transparent click-through overlay window so Android 14-16 ActivityManager
 * never freezes the WebView sandboxed renderer process while the game is in foreground.
 */
class EngineWebViewHost(
    context: Context,
    private val windowManager: WindowManager,
    private val onSnapshot: (EngineSnapshot) -> Unit,
    private val onReady: () -> Unit = {},
    private val onError: (String) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var attached = false
    @Volatile private var ready = false
    private val pendingScripts = ArrayDeque<String>()

    private val assetLoader = WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
        .build()

    @SuppressLint("SetJavaScriptEnabled")
    fun start(context: Context) {
        mainHandler.post {
            if (webView != null) return@post
            val wv = WebView(context.applicationContext)
            wv.alpha = 0f
            wv.settings.javaScriptEnabled = true
            wv.settings.domStorageEnabled = true
            wv.settings.allowFileAccess = false
            wv.addJavascriptInterface(JsBridge(), "AndroidBridge")
            wv.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(cm: ConsoleMessage): Boolean {
                    Log.d(TAG, "[JS ${cm.messageLevel()}] ${cm.message()}")
                    return true
                }
            }
            wv.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    return assetLoader.shouldInterceptRequest(request.url)
                }
            }

            // Attach 1x1 click-through window so Android never freezes the WebView renderer process
            val lp = WindowManager.LayoutParams(
                1,
                1,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            runCatching {
                windowManager.addView(wv, lp)
                attached = true
            }.onFailure {
                Log.w(TAG, "Could not attach 1x1 WebView host: ${it.message}")
            }

            wv.onResume()
            wv.resumeTimers()
            wv.loadUrl("https://appassets.androidplatform.net/assets/engine/index.html")
            webView = wv
        }
    }

    fun pushFrame(frame: CapturedFrame) {
        val b64 = Base64.encodeToString(frame.payload, Base64.NO_WRAP)
        val js = "window.mobileEngine && window.mobileEngine.pushFrame(${frame.timestampMs}, '${frame.dir}', ${frame.msg}, '$b64', ${frame.port});"
        evalJs(js)
    }

    fun forceSim() {
        evalJs("window.mobileEngine && window.mobileEngine.forceSim();")
    }

    fun setSimSeeds(seeds: Int) {
        evalJs("window.mobileEngine && window.mobileEngine.setSimSeeds($seeds);")
    }

    fun reset() {
        evalJs("window.mobileEngine && window.mobileEngine.reset();")
    }

    private fun evalJs(script: String) {
        mainHandler.post {
            val wv = webView ?: return@post
            if (!ready) {
                if (pendingScripts.size < 256) pendingScripts.addLast(script)
                return@post
            }
            wv.evaluateJavascript(script, null)
        }
    }

    fun destroy() {
        mainHandler.post {
            ready = false
            pendingScripts.clear()
            val wv = webView
            if (wv != null && attached) {
                runCatching { windowManager.removeView(wv) }
                attached = false
            }
            wv?.destroy()
            webView = null
        }
    }

    private inner class JsBridge {
        @JavascriptInterface
        fun onEngineReady() {
            Log.i(TAG, "Mobile LiveEngine ready")
            mainHandler.post {
                ready = true
                val wv = webView
                while (pendingScripts.isNotEmpty() && wv != null) {
                    wv.evaluateJavascript(pendingScripts.removeFirst(), null)
                }
                onReady()
            }
        }

        @JavascriptInterface
        fun onEngineUpdate(json: String) {
            runCatching { EngineSnapshot.fromJson(json) }
                .onSuccess { snap ->
                    Log.d(TAG, "Snapshot phase=${snap.phase} round=${snap.round} routes=${snap.routes.size} sim=${snap.simPredict?.status}")
                    mainHandler.post { onSnapshot(snap) }
                }
                .onFailure { err ->
                    Log.e(TAG, "Snapshot parse error: ${err.message}")
                    mainHandler.post { onError("解析状态失败: ${err.message}") }
                }
        }

        @JavascriptInterface
        fun onEngineError(msg: String) {
            Log.e(TAG, "Engine error: $msg")
            mainHandler.post { onError(msg) }
        }
    }

    companion object {
        private const val TAG = "ArknightsEngine"
    }
}
