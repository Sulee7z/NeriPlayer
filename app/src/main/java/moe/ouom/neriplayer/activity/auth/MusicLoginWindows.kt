package moe.ouom.neriplayer.activity.auth

import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/** A window.open request requires a new WebView transport, even when its URL is shown in the main view. */
internal class MusicLoginWindows(private val main: WebView) : WebChromeClient(), AutoCloseable {
    private val popups = mutableSetOf<WebView>()

    override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
        val popup = WebView(main.context)
        popups += popup
        popup.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.scheme !in listOf("https", "http")) return true
                main.loadUrl(request.url.toString())
                main.post {
                    popups.remove(popup)
                    popup.destroy()
                }
                return true
            }
        }
        transport.webView = popup
        resultMsg.sendToTarget()
        return true
    }

    override fun close() {
        popups.forEach(WebView::destroy)
        popups.clear()
    }
}
