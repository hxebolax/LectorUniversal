package com.xebolax.lector

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xebolax.lector.rss.ArticuloCompleto
import com.xebolax.lector.rss.GoogleNoticias
import com.xebolax.lector.rss.RssLector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Google Noticias (con internet): el enlace de un artículo de su fuente lleva
 * al periódico, y «Leer en la app» trae el texto del artículo, no la lista de
 * enlaces de Google.
 */
@RunWith(AndroidJUnit4::class)
class GoogleNoticiasTest {

	@Test
	fun llevaAlPeriodico() = runBlocking {
		val c = InstrumentationRegistry.getInstrumentation().targetContext
		val fuente = "https://news.google.com/rss/search?q=site:proceso.com.mx&hl=es-419&gl=MX&ceid=MX:es-419"
		val canal = RssLector.leer(RssLector.descargarTexto(fuente), fuente)
		val enlace = canal.elementos.first { GoogleNoticias.esEnlace(it.enlace) }.enlace
		val real = GoogleNoticias.resolver(c, enlace)
		Log.i("GoogleNoticias", "$enlace\n→ $real")
		assertNotNull(real)
		assertFalse(real!!.contains("google."))
		val pagina = ArticuloCompleto.pagina(c, enlace)
		Log.i("GoogleNoticias", "Leer en la app: ${pagina?.first} (${pagina?.second?.length} caracteres)")
		assertTrue((pagina?.second?.length ?: 0) > 500)
	}
}
