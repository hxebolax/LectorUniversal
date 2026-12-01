package com.xebolax.lector

import com.xebolax.lector.catalogo.ClienteOpds
import com.xebolax.lector.servidor.Interprete
import com.xebolax.lector.servidor.Interprete.Decision
import com.xebolax.lector.servidor.RutasApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** El intérprete de respuestas del servidor de biblioteca, sin red y con el reloj inyectado. */
class InterpreteTest {

	private val ahora = 1_000_000_000_000L
	private val json = mapOf("content-type" to "application/json")

	private fun d(estado: Int, cuerpo: String?, cabeceras: Map<String, String> = json) =
		Interprete.decidir(estado, cabeceras, cuerpo?.toByteArray(Charsets.UTF_8), ahora)

	@Test
	fun bien() {
		val r = d(200, """{"resultado": "Añadido a Quiero leer."}""") as Decision.Bien
		assertEquals("Añadido a Quiero leer.", Interprete.texto(r.json, "resultado"))
		assertTrue(d(204, null) is Decision.Bien)
	}

	@Test
	fun confirmarYCorregir() {
		assertTrue(d(409, """{"confirmar": {"pregunta": "¿Quitar?", "boton": "Quitar"}}""") is Decision.Confirmar)
		assertTrue(d(409, """{"en_la_biblioteca": null, "parecidas": {"texto": "x"}, "boton": "Pedirlo igual"}""") is Decision.Confirmar)
		// 409 sin confirmar: un error con su texto
		assertEquals("Esta petición ya está resuelta.", (d(409, """{"error": "Esta petición ya está resuelta."}""") as Decision.Fallo).texto)
		val c = d(422, """{"error": "El texto es demasiado largo.", "campo": "texto"}""") as Decision.Corregir
		assertEquals("texto", c.campo)
		assertEquals("El texto es demasiado largo.", c.texto)
		val o = d(422, """{"error": "Número repetido.", "campo": "numero", "libro": 7}""") as Decision.Corregir
		assertEquals(7L, o.libro)
	}

	@Test
	fun entrarRenovarPolitica() {
		assertTrue(d(401, """{"error": "x", "accion": "renovar"}""") is Decision.Renovar)
		assertEquals("La sesión de este dispositivo ha terminado.", (d(401, """{"error": "La sesión de este dispositivo ha terminado.", "accion": "entrar"}""") as Decision.Entrar).texto)
		assertTrue(d(403, """{"error": "Acepta la política.", "accion": "politica"}""") is Decision.Politica)
		assertEquals("No puedes.", (d(403, """{"error": "No puedes."}""") as Decision.Prohibido).texto)
		assertEquals("No existe.", (d(404, """{"error": "No existe."}""") as Decision.NoEsta).texto)
	}

	@Test
	fun esperarConRetryAfterEnSegundosYEnFecha() {
		val e = d(429, """{"error": "Demasiados intentos."}""", json + ("retry-after" to "120")) as Decision.Esperar
		assertEquals(ahora + 120_000, e.hasta)
		assertEquals("Demasiados intentos.", e.texto)
		val fecha = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("GMT") }
			.format(java.util.Date(ahora + 300_000))
		val m = d(503, """{"error": "Mantenimiento."}""", json + ("retry-after" to fecha)) as Decision.Mantenimiento
		assertEquals(ahora + 300_000, m.hasta)
		// Sin cabecera: un minuto
		assertEquals(ahora + 60_000, (d(429, null, emptyMap()) as Decision.Esperar).hasta)
	}

	@Test
	fun textoDeErrorNuncaHtml() {
		// OPDS: el cuerpo text/plain corto se enseña
		assertEquals("Los datos introducidos son incorrectos.", (d(401, "Los datos introducidos son incorrectos.", mapOf("content-type" to "text/plain; charset=utf-8")) as Decision.Fallo).texto)
		// Una página HTML (Calibre-Web, calibre-server) no se enseña nunca
		assertNull((d(500, "<html><body>Internal Server Error</body></html>", mapOf("content-type" to "text/html")) as Decision.Fallo).texto)
		// Demasiado largo
		assertNull((d(500, "x".repeat(600), mapOf("content-type" to "text/plain")) as Decision.Fallo).texto)
	}

	@Test
	fun rutasEnUnSoloSitio() {
		assertEquals("/api/1/buscar?q=el%20quijote&en=titulo", RutasApi.buscar("el quijote", "titulo"))
		assertEquals("/api/1/autores?letra=%C3%91&pagina=3", RutasApi.pagina(RutasApi.letra(RutasApi.AUTORES, "Ñ"), 3))
		assertEquals("/api/1/generos/novela?orden=recientes", RutasApi.conOrden("/api/1/generos/novela", "recientes"))
		assertEquals("/api/1/generos/novela", RutasApi.sinParametro("/api/1/generos/novela?orden=recientes", "orden"))
		assertEquals("/api/1/novedades?pagina=2", RutasApi.pagina("/api/1/novedades?pagina=1", 2))
	}

	@Test
	fun esquemasSinEngañoPorLasComillas() {
		assertEquals(setOf("basic"), ClienteOpds.esquemas(listOf("Basic realm=\"Estanteriados\", charset=\"UTF-8\"")))
		assertEquals(setOf("digest", "basic"), ClienteOpds.esquemas(listOf("Digest realm=\"calibre\", nonce=\"x\", qop=\"auth\"", "Basic realm=\"calibre\"")))
		// Un realm que dice «Basic» no es Basic
		assertEquals(setOf("digest"), ClienteOpds.esquemas(listOf("Digest realm=\"Basic, la biblioteca\", nonce=\"x\"")))
		// El reto Digest en una cabecera combinada: solo su trozo
		assertEquals("Digest realm=\"calibre\", nonce=\"n1\", qop=\"auth\"",
			ClienteOpds.trozoDigest("Basic realm=\"Digest, falso\", Digest realm=\"calibre\", nonce=\"n1\", qop=\"auth\""))
		assertEquals("Digest realm=\"a\", nonce=\"b\"", ClienteOpds.trozoDigest("Digest realm=\"a\", nonce=\"b\", Basic realm=\"c\""))
	}
}
