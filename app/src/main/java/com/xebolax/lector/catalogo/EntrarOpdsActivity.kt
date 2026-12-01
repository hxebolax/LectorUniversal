package com.xebolax.lector.catalogo

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContract
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.xebolax.lector.R
import com.xebolax.lector.ui.configurarBarra

/**
 * Entrar en un catálogo OPDS por su web (OAuth implícito de Authentication
 * for OPDS): se abre la página para entrar del catálogo, entras como siempre
 * y, cuando el catálogo vuelve a la app (opds://authorize/…), se recoge el
 * token y se cierra. La contraseña la escribes en la web del catálogo: la app
 * no la ve ni la guarda.
 */
class EntrarOpdsActivity : AppCompatActivity() {

	companion object {
		private const val EXTRA_URL = "url"
		private const val EXTRA_TITULO = "titulo"
		const val EXTRA_TOKEN = "token"
	}

	/** Para pedirlo desde un fragmento: entrada (dirección, título), salida el token o null. */
	class Contrato : ActivityResultContract<Pair<String, String>, String?>() {
		override fun createIntent(context: Context, input: Pair<String, String>) =
			Intent(context, EntrarOpdsActivity::class.java).putExtra(EXTRA_URL, input.first).putExtra(EXTRA_TITULO, input.second)

		override fun parseResult(resultCode: Int, intent: Intent?): String? =
			if (resultCode == Activity.RESULT_OK) intent?.getStringExtra(EXTRA_TOKEN)?.takeIf { it.isNotBlank() } else null
	}

	private lateinit var web: WebView

	@SuppressLint("SetJavaScriptEnabled")
	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val barra = MaterialToolbar(this)
		web = WebView(this)
		setContentView(LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			fitsSystemWindows = true
			addView(barra, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
			addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
		})
		configurarBarra(barra, getString(R.string.opds_entrar_en, intent.getStringExtra(EXTRA_TITULO).orEmpty()))
		web.settings.javaScriptEnabled = true
		web.settings.domStorageEnabled = true
		web.webChromeClient = WebChromeClient()
		web.webViewClient = object : WebViewClient() {
			override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = vuelta(request.url)

			@Deprecated("Android 6 y anteriores")
			override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = vuelta(Uri.parse(url))
		}
		onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
			override fun handleOnBackPressed() {
				if (web.canGoBack()) web.goBack() else finish()
			}
		})
		val restaurada = savedInstanceState?.let { web.restoreState(it) } != null
		if (!restaurada) web.loadUrl(intent.getStringExtra(EXTRA_URL).orEmpty())
	}

	/** opds://authorize/?…&access_token=…  (o en el fragmento #access_token=…): se recoge el token y se vuelve. */
	private fun vuelta(uri: Uri): Boolean {
		if (!uri.toString().startsWith(Opds.VUELTA_OAUTH.removeSuffix("/"))) return false
		val datos = Uri.parse("opds://x/?" + listOfNotNull(uri.encodedQuery, uri.encodedFragment).joinToString("&"))
		val token = datos.getQueryParameter("access_token").orEmpty()
		setResult(if (token.isNotBlank()) Activity.RESULT_OK else Activity.RESULT_CANCELED, Intent().putExtra(EXTRA_TOKEN, token))
		finish()
		return true
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		web.saveState(outState)
	}

	override fun onDestroy() {
		web.destroy()
		super.onDestroy()
	}
}
