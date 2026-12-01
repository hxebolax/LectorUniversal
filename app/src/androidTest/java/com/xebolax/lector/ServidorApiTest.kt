package com.xebolax.lector

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xebolax.lector.servidor.AlmacenCodigos
import com.xebolax.lector.servidor.ClienteServidor
import com.xebolax.lector.servidor.Interprete
import com.xebolax.lector.servidor.RutasApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Cliente del servidor de biblioteca contra el servidor falso del PC
 * (scratchpad servidor_api.py, que el emulador ve en 10.0.2.2:8767): detectar
 * el servidor sin mandar datos, entrar (con «ñ» en la contraseña), los códigos
 * cifrados con el llavero, renovar de uno en uno, esperar con 429, confirmar
 * (409), corregir un campo (422), descargar y salir.
 */
@RunWith(AndroidJUnit4::class)
class ServidorApiTest {

	private val base = "http://10.0.2.2:8767/"
	private val c get() = InstrumentationRegistry.getInstrumentation().targetContext

	/** Los códigos en memoria (para contar qué se guarda). */
	private class Memoria : ClienteServidor.Almacen {
		var codigos: ClienteServidor.Codigos? = null
		var guardados = 0
		override fun leer() = codigos
		override fun guardar(codigos: ClienteServidor.Codigos?) {
			this.codigos = codigos
			guardados++
		}
	}

	private fun prueba(ruta: String, metodo: String = "POST"): JSONObject? {
		val h = java.net.URL("http://10.0.2.2:8767$ruta").openConnection() as java.net.HttpURLConnection
		h.requestMethod = metodo
		val t = (if (h.responseCode < 400) h.inputStream else h.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
		h.disconnect()
		return if (t.startsWith("{")) JSONObject(t) else null
	}

	@Before
	fun servidor() {
		val hay = (1..3).any { runCatching { prueba("/prueba/estado", "GET") != null }.getOrDefault(false) }
		assumeTrue("Servidor de biblioteca de prueba apagado", hay)
	}

	@Test
	fun detectarEntrarYNavegar() = runBlocking {
		assertTrue(ClienteServidor.esServidor(base))
		val m = Memoria()
		val cli = ClienteServidor(base, m)
		// Datos que no valen: 401 «entrar», sin reintentar solo
		try {
			cli.entrar("ana@prueba.es", "mala", "Lector Universal (prueba)")
			fail("Tenía que rechazar la contraseña")
		} catch (e: ClienteServidor.ErrorServidor) {
			assertTrue(e.decision is Interprete.Decision.Entrar)
			Log.i("ServidorApi", "Rechazo: ${(e.decision as Interprete.Decision.Entrar).texto}")
		}
		assertNull(m.codigos)
		cli.entrar("ana@prueba.es", "contraseña ñ", "Lector Universal (prueba)")
		assertNotNull(m.codigos)
		val p = cli.pedir("GET", RutasApi.PRESENTACION)!!
		assertEquals("Biblioteca de prueba", p.optString("nombre_del_sitio"))
		val nov = cli.pedir("GET", RutasApi.NOVEDADES)!!
		assertEquals(3, nov.optInt("paginas"))
		assertEquals(50, nov.optJSONArray("libros")!!.length())
		val tercera = cli.pedir("GET", RutasApi.pagina(RutasApi.NOVEDADES, 3))!!
		assertEquals(20, tercera.optJSONArray("libros")!!.length())
		val letras = cli.pedir("GET", RutasApi.pagina(RutasApi.letra(RutasApi.AUTORES, "Ñ"), 1))!!
		assertEquals("Ñ", letras.optString("letra"))
		val ficha = cli.pedir("GET", RutasApi.libro(1))!!
		Log.i("ServidorApi", "Ficha: ${ficha.optString("titulo")}, acciones ${ficha.optJSONArray("acciones_de_lectura")}")
		// No está: 404 con su texto
		try {
			cli.pedir("GET", RutasApi.libro(999))
			fail()
		} catch (e: ClienteServidor.ErrorServidor) {
			assertEquals("Este libro ya no se encuentra en la biblioteca.", (e.decision as Interprete.Decision.NoEsta).texto)
		}
		cli.salir()
		assertNull(m.codigos)
	}

	@Test
	fun renovarDeUnoEnUno() = runBlocking {
		val m = Memoria()
		val cli = ClienteServidor(base, m)
		cli.entrar("ana@prueba.es", "contraseña ñ", "Lector Universal (prueba)")
		val antes = prueba("/prueba/estado", "GET")!!.optInt("renovar")
		prueba("/prueba/caducar")
		// Cinco peticiones a la vez con el código caducado: una sola renovación
		val r = (1..5).map { async { cli.pedir("GET", RutasApi.libro(it.toLong()))!!.optString("titulo") } }.awaitAll()
		val despues = prueba("/prueba/estado", "GET")!!.optInt("renovar")
		Log.i("ServidorApi", "Renovaciones: ${despues - antes}; libros: $r")
		assertEquals(1, despues - antes)
		assertEquals(5, r.size)
		cli.salir()
	}

	@Test
	fun esperarSinPedirNada() = runBlocking {
		var reloj = System.currentTimeMillis()
		val m = Memoria()
		val cli = ClienteServidor(base, m) { reloj }
		cli.entrar("ana@prueba.es", "contraseña ñ", "Lector Universal (prueba)")
		prueba("/prueba/esperar")
		try {
			cli.pedir("GET", RutasApi.NOVEDADES)
			fail()
		} catch (e: ClienteServidor.ErrorServidor) {
			assertTrue(e.decision is Interprete.Decision.Esperar)
		}
		val pedidas = prueba("/prueba/estado", "GET")!!.optInt("peticiones_api")
		// Mientras dura la espera, nada llega al servidor
		try {
			cli.pedir("GET", RutasApi.RECOMENDADOS)
			fail()
		} catch (e: ClienteServidor.ErrorServidor) {
			assertTrue(e.decision is Interprete.Decision.Esperar)
		}
		assertEquals(pedidas, prueba("/prueba/estado", "GET")!!.optInt("peticiones_api"))
		// Pasado Retry-After (120 s), sí
		reloj += 121_000
		assertNotNull(cli.pedir("GET", RutasApi.RECOMENDADOS))
		cli.salir()
	}

	@Test
	fun accionesConfirmarCorregirYDescargar() = runBlocking {
		// Con el almacén de verdad (códigos cifrados con el llavero)
		val almacen = AlmacenCodigos(c, base)
		val cli = ClienteServidor(base, almacen)
		cli.entrar("ana@prueba.es", "contraseña ñ", "Lector Universal (prueba)")
		val guardado = c.getSharedPreferences(AlmacenCodigos.ARCHIVO, android.content.Context.MODE_PRIVATE).getString("$base#uso", "").orEmpty()
		assertTrue(guardado.isNotBlank() && almacen.leer()!!.uso !in guardado)
		val leido = cli.pedir("POST", RutasApi.lectura(2), JSONObject().put("accion", "leido"))!!
		assertEquals("Marcado como leído.", leido.optString("resultado"))
		assertEquals("Nota guardada.", cli.pedir("PUT", RutasApi.nota(2), JSONObject().put("texto", "Me gustó"))!!.optString("resultado"))
		// Quitar de Leídos con nota: 409 con confirmar; repetido con "confirmado": true, sí
		try {
			cli.pedir("POST", RutasApi.lectura(2), JSONObject().put("accion", "quitar"))
			fail()
		} catch (e: ClienteServidor.ErrorServidor) {
			val conf = (e.decision as Interprete.Decision.Confirmar).json.optJSONObject("confirmar")!!
			assertEquals("Quitar de Leídos", conf.optString("boton"))
		}
		assertEquals("Quitado de tus listas.", cli.pedir("POST", RutasApi.lectura(2), JSONObject().put("accion", "quitar").put("confirmado", true))!!.optString("resultado"))
		// 422 con el campo
		try {
			cli.pedir("POST", RutasApi.reporte(2), JSONObject().put("texto", ""))
			fail()
		} catch (e: ClienteServidor.ErrorServidor) {
			assertEquals("texto", (e.decision as Interprete.Decision.Corregir).campo)
		}
		// Descargar: el nombre de Content-Disposition (con ñ) y el archivo
		val f = File(c.cacheDir, "prueba_servidor.epub")
		val d = cli.descargar("/api/1/libros/1/descargar/epub", f)
		Log.i("ServidorApi", "Descargado: ${d.nombre} (${d.tipo}, ${f.length()} bytes)")
		assertEquals("Libro 1 ñ.epub", d.nombre)
		assertTrue(f.length() > 300)
		f.delete()
		cli.salir()
		assertNull(almacen.leer())
	}
}
