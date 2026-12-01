package com.xebolax.lector.rss

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URL
import kotlin.coroutines.resume

/**
 * Las fuentes de Google Noticias (news.google.com/rss/…) no enlazan al
 * artículo sino a una página de Google que lleva a él con JavaScript; por eso
 * al abrirlas salía una lista de enlaces sobre el mismo tema. Aquí se abre esa
 * página como lo haría el navegador, en un WebView invisible, y se toma la
 * dirección del periódico a la que lleva; con ella se descarga el artículo
 * completo como el de cualquier otra fuente.
 */
object GoogleNoticias {

	/** ¿Es un enlace de artículo de Google Noticias? */
	fun esEnlace(url: String): Boolean {
		val u = runCatching { URL(url) }.getOrNull() ?: return false
		return u.host.equals("news.google.com", true) && (u.path.contains("/articles/") || u.path.contains("/read/"))
	}

	/** Dirección del artículo en el periódico, o null si no se consigue en 20 segundos. */
	suspend fun resolver(c: Context, url: String): String? = withContext(Dispatchers.Main) {
		withTimeoutOrNull(20_000) { abrir(c.applicationContext, url) }
	}

	@SuppressLint("SetJavaScriptEnabled")
	private suspend fun abrir(c: Context, url: String): String? = suspendCancellableCoroutine { cont ->
		val web = runCatching { WebView(c) }.getOrElse {
			cont.resume(null)
			return@suspendCancellableCoroutine
		}
		// Sin la pantalla de cookies de Google (en Europa): «rechazar todo», como en YouTube
		runCatching { CookieManager.getInstance().setCookie("https://news.google.com", "SOCS=CAI; Domain=.google.com; Path=/") }
		val principal = android.os.Handler(android.os.Looper.getMainLooper())
		var hecho = false
		// El WebView no está en ninguna ventana: se para y se destruye en el hilo principal
		fun cerrar() = principal.post {
			runCatching {
				web.stopLoading()
				web.destroy()
			}
		}
		fun terminar(real: String?) {
			if (hecho) return
			hecho = true
			cerrar()
			if (cont.isActive) cont.resume(real)
		}
		fun mirar(direccion: String?): Boolean {
			val d = direccion ?: return false
			val host = runCatching { URL(d).host.lowercase() }.getOrDefault("")
			if (host.isBlank() || !d.startsWith("http")) return false
			// Todavía en Google (la página puente, la de cookies, sus recursos): sigue
			if (host.endsWith("google.com") || host.endsWith("gstatic.com") || host.endsWith("googleusercontent.com") || host.endsWith("google.es")) return false
			terminar(d)
			return true
		}
		web.settings.javaScriptEnabled = true
		web.settings.domStorageEnabled = true
		web.settings.blockNetworkImage = true
		web.webViewClient = object : WebViewClient() {
			override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = mirar(request.url.toString())

			override fun onPageStarted(view: WebView, direccion: String?, favicon: android.graphics.Bitmap?) {
				mirar(direccion)
			}
		}
		cont.invokeOnCancellation { principal.post { if (!hecho) { hecho = true; cerrar() } } }
		web.loadUrl(url)
	}
}
