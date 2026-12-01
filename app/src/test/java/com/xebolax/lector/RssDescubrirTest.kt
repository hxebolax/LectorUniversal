package com.xebolax.lector

import com.xebolax.lector.rss.RssLector
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Webs sin RSS anunciado (con internet; solo si LU_RED=1): Levelup (fuente de
 * Arc Publishing), Proceso (mapa de noticias) y una portada leída como fuente.
 */
class RssDescubrirTest {

	private fun conRed() = assumeTrue(System.getenv("LU_RED") == "1")

	@Test
	fun levelupPorRutaDeArc() {
		conRed()
		val r = RssLector.descubrir("levelup.com")
		println("levelup: $r")
		assertTrue(r.isNotEmpty())
		assertTrue(RssLector.leer(RssLector.descargarTexto(r[0].second), r[0].second).elementos.isNotEmpty())
	}

	@Test
	fun procesoPorMapaDeNoticias() {
		conRed()
		val r = RssLector.descubrir("https://www.proceso.com.mx/")
		println("proceso: $r")
		assertTrue(r.isNotEmpty())
		val canal = RssLector.descargar(r[0].second).canal!!
		println("proceso: ${canal.titulo}, ${canal.elementos.size} artículos; primero: ${canal.elementos.first().titulo} ${canal.elementos.first().enlace}")
		assertTrue(canal.elementos.size >= 10)
	}

	@Test
	fun portadaComoFuente() {
		conRed()
		val url = "https://www.proceso.com.mx/"
		val canal = RssLector.descargar(url + "#" + RssLector.MARCA_PAGINA).canal!!
		println("portada: ${canal.elementos.size}: " + canal.elementos.take(5).joinToString(" | ") { it.titulo })
		assertTrue(canal.elementos.size >= 5)
	}
}
