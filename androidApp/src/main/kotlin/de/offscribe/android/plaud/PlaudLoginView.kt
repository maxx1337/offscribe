package de.offscribe.android.plaud

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import de.offscribe.core.plaud.PlaudKeySetup
import kotlinx.coroutines.delay

/**
 * Plaud's own sign-in page (web.plaud.ai) in a web view. Offscribe reads only the `pld_ut` cookie the site sets
 * after the login (like plaude-archiver's LoginWindow, [PA]); nothing is typed into or read from the page.
 * Navigation stays on plaud.ai and the sign-in providers Plaud offers. Cookies and site data are wiped when the
 * view goes away, so the token does not stay on the phone.
 */
@SuppressLint("SetJavaScriptEnabled") // Plaud's login page is a JavaScript app.
@Composable
fun PlaudLoginView(onToken: (String) -> Unit, modifier: Modifier = Modifier.fillMaxSize()) {
    val currentOnToken = rememberUpdatedState(onToken)
    val delivered = remember { BooleanArray(1) }
    fun check() {
        if (delivered[0]) return
        val token = readToken() ?: return
        delivered[0] = true
        currentOnToken.value(token)
    }
    LaunchedEffect(Unit) {
        while (!delivered[0]) {
            delay(1_500)
            check()
        }
    }
    DisposableEffect(Unit) {
        onDispose { clearSiteData() }
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            clearSiteData()
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        !isAllowedInLogin(request.url.toString())

                    override fun onPageFinished(view: WebView, url: String?) = check()
                }
                loadUrl(PlaudKeySetup.LOGIN_URL)
            }
        },
    )
}

/** plaud.ai plus the sign-in providers its page links to. Google may refuse embedded views; e-mail login works. */
internal fun isAllowedInLogin(url: String): Boolean =
    PlaudKeySetup.isAllowedUrl(url) || LOGIN_PROVIDERS.any { url.startsWith(it) }

private val LOGIN_PROVIDERS = listOf("https://accounts.google.com/", "https://appleid.apple.com/")

private fun readToken(): String? {
    val cookies = CookieManager.getInstance().getCookie(PlaudKeySetup.LOGIN_URL) ?: return null
    return cookies.split(';').map { it.trim() }
        .firstOrNull { it.startsWith(PlaudKeySetup.TOKEN_COOKIE + "=") }
        ?.substringAfter('=')?.takeIf { it.isNotEmpty() }
}

private fun clearSiteData() {
    CookieManager.getInstance().removeAllCookies(null)
    CookieManager.getInstance().flush()
    WebStorage.getInstance().deleteAllData()
}
