package com.xebolax.lector

import com.xebolax.lector.modelo.ConstructorDocumento
import com.xebolax.lector.modelo.TipoBloque
import org.junit.Assert.assertEquals
import org.junit.Test

/** Documentos sin estructura (un Word sin estilos de título): los títulos de capítulo pasan a encabezados. */
class CapitulosTest {

	private fun construir(vararg parrafos: String, reconocer: Boolean = true) = ConstructorDocumento().apply {
		reconocerCapitulos = reconocer
		parrafos.forEach { parrafo(it) }
	}.construir()

	@Test
	fun losTitulosDeCapituloSonEncabezados() {
		val d = construir(
			"Prólogo", "Érase una vez un libro sin estilos.",
			"Capítulo 1", "El primer capítulo empieza aquí.",
			"CAPÍTULO II. El encuentro", "Y sigue con más texto.",
			"Capítulo tercero: la huida", "Fin del texto.",
		)
		val encabezados = d.bloques.filter { it.tipo == TipoBloque.ENCABEZADO }.map { it.texto }
		assertEquals(listOf("Prólogo", "Capítulo 1", "CAPÍTULO II. El encuentro", "Capítulo tercero: la huida"), encabezados)
		assertEquals(4, d.indice.size)
	}

	@Test
	fun lasPartesSonDeNivelUno() {
		val d = construir("Parte primera", "Texto.", "Capítulo 1", "Más texto.", "Capítulo 2", "Y más.")
		val niveles = d.bloques.filter { it.tipo == TipoBloque.ENCABEZADO }.map { it.nivel }
		assertEquals(listOf(1, 2, 2), niveles)
	}

	@Test
	fun noSeConfundenConFrasesCorrientes() {
		val d = construir(
			"Capítulo aparte merece su abuela.", "Parte de la gente se fue a casa.",
			"El capítulo 3 de la ley dice otra cosa, como se sabe.", "Un solo Capítulo 1 no basta.",
		)
		assertEquals(0, d.bloques.count { it.tipo == TipoBloque.ENCABEZADO })
	}

	@Test
	fun sinOpcionNoCambiaNada() {
		val d = construir("Capítulo 1", "Texto.", "Capítulo 2", "Más.", reconocer = false)
		assertEquals(0, d.bloques.count { it.tipo == TipoBloque.ENCABEZADO })
	}
}
