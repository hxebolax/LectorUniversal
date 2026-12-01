package com.xebolax.lector

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xebolax.lector.catalogo.ClienteOpds
import com.xebolax.lector.catalogo.DescargaOpds
import com.xebolax.lector.catalogo.Opds
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Catálogos reales (con internet): Internet Archive (OPDS 2), Open Library
 * (OPDS 2 con búsqueda por plantilla), textos.info (OpenSearch) y Project
 * Gutenberg (si no está en mantenimiento: a veces da 503).
 */
@RunWith(AndroidJUnit4::class)
class CatalogosTest {

	private fun leer(url: String): Opds.Pagina = ClienteOpds.texto(url, null).let { Opds.leer(it.texto, it.url) }

	@Test
	fun internetArchiveLibresEnEspanol() {
		val url = "https://archive.org/services/opds/catalog?type=browse&section=ebooks&item=open-access&facet_section=languages&facet_item=spanish"
		val p = leer(url)
		val libros = p.entradas.filter { Opds.mejorDescarga(it) != null }
		Log.i("Catalogos", "IA español: ${p.entradas.size} entradas, ${libros.size} libros, búsqueda=${p.busqueda}, siguiente=${p.siguiente != null}")
		assertTrue(libros.isNotEmpty())
		// El archivo real de un libro (EPUB, PDF con texto o texto)
		val archivo = libros.firstNotNullOfOrNull { e -> runCatching { DescargaOpds.archivoInternetArchive(Opds.mejorDescarga(e)!!) }.getOrNull() }
		Log.i("Catalogos", "IA archivo: ${archivo?.url} (${archivo?.tipo})")
		assertTrue(archivo?.url?.startsWith("https://archive.org/download/") == true)
		val bus = Opds.buscador(p.busqueda!!) { ClienteOpds.texto(it, null).texto }
		val r = leer(Opds.direccionBusqueda(bus, "cervantes"))
		Log.i("Catalogos", "IA buscar cervantes: ${r.entradas.size}")
	}

	@Test
	fun openLibrary() {
		val p = leer("https://openlibrary.org/opds/")
		Log.i("Catalogos", "Open Library: ${p.titulo}, ${p.entradas.size} entradas, búsqueda=${p.busqueda}, autenticación=${p.autenticacion}")
		assertTrue(p.entradas.isNotEmpty())
		val bus = Opds.buscador(p.busqueda!!) { "" }
		val r = leer(Opds.direccionBusqueda(bus, "quijote"))
		val libres = r.entradas.count { Opds.mejorDescarga(it) != null }
		val prestamo = r.entradas.count { e -> e.adquisiciones.any { it.adquisicion == Opds.Adquisicion.PRESTAMO } }
		Log.i("Catalogos", "Open Library quijote: ${r.entradas.size}, libres $libres, préstamo $prestamo")
		assertTrue(r.entradas.isNotEmpty())
		assertTrue(libres > 0 && prestamo > 0)
		// Un libro libre: la edición es otra ficha, que lleva al archivo (PDF o EPUB)
		val libro = r.entradas.first { Opds.mejorDescarga(it) != null }
		val c = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
		val id = kotlinx.coroutines.runBlocking { DescargaOpds.descargar(c, libro, Opds.mejorDescarga(libro)!!, null) }
		val l = com.xebolax.lector.datos.BaseDatos.obtener(c).libro(id)!!
		Log.i("Catalogos", "Open Library descargado: ${libro.titulo} → ${l.uri} (${l.formato}, ${l.tamano} bytes)")
		assertTrue(l.formato == "PDF" || l.formato == "EPUB")
	}

	@Test
	fun textosInfo() {
		val p = leer("https://www.textos.info/catalogo.atom")
		Log.i("Catalogos", "textos.info: ${p.titulo}, ${p.entradas.size} entradas, búsqueda=${p.busqueda}, atajos=${p.atajos.map { it.first }}")
		assertTrue(p.entradas.isNotEmpty())
		val bus = Opds.buscador(p.busqueda!!) { ClienteOpds.texto(it, null).texto }
		val r = leer(Opds.direccionBusqueda(bus, "cervantes"))
		Log.i("Catalogos", "textos.info cervantes: ${r.entradas.size}, primero ${r.entradas.firstOrNull()?.titulo}")
		assertTrue(r.entradas.isNotEmpty())
	}

	@Test
	fun gutenberg() {
		val url = "https://www.gutenberg.org/ebooks/search.opds/?sort_order=downloads&query=l.es"
		val p = try {
			leer(url)
		} catch (e: ClienteOpds.ErrorHttp) {
			// En mantenimiento (503): no es un fallo de la app
			Log.w("Catalogos", "Gutenberg: HTTP ${e.codigo}")
			return
		}
		Log.i("Catalogos", "Gutenberg español: ${p.entradas.size} entradas")
		assertTrue(p.entradas.isNotEmpty())
	}
}
