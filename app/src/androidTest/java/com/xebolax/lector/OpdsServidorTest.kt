package com.xebolax.lector

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xebolax.lector.catalogo.ClienteOpds
import com.xebolax.lector.catalogo.DescargaOpds
import com.xebolax.lector.catalogo.Opds
import com.xebolax.lector.datos.BaseDatos
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Catálogos OPDS contra un servidor de prueba en el PC (scratchpad
 * opds_falso.py, que el emulador ve en 10.0.2.2:8766): entrar con HTTP Basic,
 * con Digest (como el servidor de Calibre) y con el documento de
 * autenticación, OPDS 2, préstamo con token de Palace, aviso de DRM y cómic
 * por páginas (PSE). Si el servidor no está en marcha, se salta.
 */
@RunWith(AndroidJUnit4::class)
class OpdsServidorTest {

	private val raiz = "http://10.0.2.2:8766"
	private val c get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Before
	fun servidor() {
		val hay = (1..3).any {
			runCatching { (java.net.URL("$raiz/publico/opds").openConnection() as java.net.HttpURLConnection).apply { connectTimeout = 5000; readTimeout = 5000 }.responseCode == 200 }
				.getOrDefault(false)
		}
		assumeTrue("Servidor OPDS de prueba apagado", hay)
	}

	private fun leer(url: String, s: ClienteOpds.Sesion?): Opds.Pagina = ClienteOpds.texto(url, s).let { Opds.leer(it.texto, it.url) }

	private fun pideEntrar(url: String, s: ClienteOpds.Sesion?): ClienteOpds.NecesitaEntrar {
		try {
			leer(url, s)
		} catch (e: ClienteOpds.NecesitaEntrar) {
			return e
		}
		fail("Tenía que pedir entrar: $url")
		throw IllegalStateException()
	}

	@Test
	fun basica() = runBlocking {
		val url = "$raiz/basic/opds"
		assertTrue(!pideEntrar(url, null).fallo)
		// Sin cifrar (http) y sin permiso: antes de mandar la contraseña se pregunta (SinCifrar), sin mandarla
		assertTrue(pideEntrar(url, ClienteOpds.Sesion(url, "ana", "clave")) is ClienteOpds.SinCifrar)
		assertTrue(pideEntrar(url, ClienteOpds.Sesion(url, "ana", "mala", sinCifrarPermitido = true)).fallo)
		val s = ClienteOpds.Sesion(url, "ana", "clave", sinCifrarPermitido = true)
		val p = leer(url, s)
		Log.i("OpdsServidor", "Basic: ${p.titulo}, ${p.entradas.size} entradas, busqueda=${p.busqueda}, facetas=${p.facetas.size}")
		assertEquals(3, p.entradas.size)
		val libro = p.entradas.first { it.titulo == "Libro de prueba" }
		val id = DescargaOpds.descargar(c, libro, Opds.mejorDescarga(libro)!!, s)
		val l = BaseDatos.obtener(c).libro(id)!!
		Log.i("OpdsServidor", "Descargado: ${l.uri} formato=${l.formato}")
		assertEquals("EPUB", l.formato)
		assertEquals(id, DescargaOpds.yaDescargado(c, libro))
		// Cómic por páginas: un CBZ con sus 3 páginas
		val comic = p.entradas.first { it.pse != null }
		val idComic = DescargaOpds.descargarPaginas(c, comic, comic.pse!!, s) {}
		val archivo = java.io.File(android.net.Uri.parse(BaseDatos.obtener(c).libro(idComic)!!.uri).path!!)
		assertEquals(3, java.util.zip.ZipFile(archivo).use { it.size() })
		// Buscar
		val bus = Opds.buscador(p.busqueda!!) { ClienteOpds.texto(it, s).texto }
		assertTrue(leer(Opds.direccionBusqueda(bus, "prueba"), s).entradas.isNotEmpty())
	}

	@Test
	fun digestComoCalibre() {
		val url = "$raiz/digest/opds"
		pideEntrar(url, null)
		assertTrue(pideEntrar(url, ClienteOpds.Sesion(url, "ana", "mala", sinCifrarPermitido = true)).fallo)
		val p = leer(url, ClienteOpds.Sesion(url, "ana", "clave"))
		Log.i("OpdsServidor", "Digest: ${p.titulo}")
		assertEquals("Catálogo de prueba", p.titulo)
		// La segunda vez ya responde al reto que recuerda
		assertEquals(3, leer("$raiz/digest/opds", ClienteOpds.Sesion(url, "ana", "clave", sinCifrarPermitido = true)).entradas.size)
	}

	@Test
	fun documentoDeAutenticacionYOpds2() = runBlocking {
		val url = "$raiz/auth/opds2"
		val e = pideEntrar(url, null)
		val doc = e.documento
		assertNotNull(doc)
		Log.i("OpdsServidor", "Documento: ${doc!!.titulo} / ${doc.descripcion} / ${doc.metodos.map { it.tipo + " " + it.etiquetaUsuario + " " + it.etiquetaClave }} / registro=${doc.registro}")
		assertEquals("Biblioteca de prueba", doc.titulo)
		assertEquals("Carné", doc.elegido()!!.etiquetaUsuario)
		assertEquals("PIN", doc.elegido()!!.etiquetaClave)
		assertEquals("https://example.org/alta", doc.registro)
		val s = ClienteOpds.Sesion(url, "ana", "clave", sinCifrarPermitido = true)
		val p = leer(url, s)
		Log.i("OpdsServidor", "OPDS 2: ${p.titulo}, ${p.entradas.map { it.titulo + "/" + it.grupo }}, facetas=${p.facetas.map { it.grupo + ":" + it.titulo + ":" + it.activo }}, busqueda=${p.busqueda}")
		val libro = p.entradas.first { it.titulo == "Libro OPDS 2" }
		assertEquals("Destacados", libro.grupo)
		assertEquals("Saga", libro.serie)
		assertEquals("2", libro.numeroSerie)
		assertTrue(p.facetas.single().activo)
		val bus = Opds.buscador(p.busqueda!!) { "" }
		assertTrue(bus.uri && bus.porAutor && bus.porTitulo)
		// Préstamo con token de Palace: primero el token, luego el archivo con Bearer
		val prestamo = libro.adquisiciones.single()
		assertEquals(Opds.Adquisicion.PRESTAMO, prestamo.adquisicion)
		val id = DescargaOpds.descargar(c, libro, prestamo, s)
		assertEquals("EPUB", BaseDatos.obtener(c).libro(id)!!.formato)
		// Con DRM: no se descarga
		val drm = p.entradas.first { it.titulo == "Con DRM" }
		assertTrue(drm.adquisiciones.single().conDrm)
		try {
			DescargaOpds.descargar(c, drm, drm.adquisiciones.single(), s)
			fail("Un libro con DRM no se descarga")
		} catch (_: DescargaOpds.ConDrm) {
		}
	}
}
