package com.xebolax.lector

import com.xebolax.lector.modelo.Textos
import org.junit.Assert.assertEquals
import org.junit.Test

/** Codificación de los textos: UTF-8, Windows y los TXT antiguos de MS-DOS. */
class TextosTest {

	private val frase = "El niño soñó con una canción en el año pasado: ¿qué pequeño árbol había allí?"

	@Test
	fun msDos850() = assertEquals(frase, Textos.decodificar(frase.toByteArray(charset("IBM850"))))

	@Test
	fun windows1252() = assertEquals(frase, Textos.decodificar(frase.toByteArray(charset("windows-1252"))))

	@Test
	fun utf8() = assertEquals(frase, Textos.decodificar(frase.toByteArray(Charsets.UTF_8)))

	@Test
	fun ayudaDeDosConRecuadrosNoSeLeeComoWindows() {
		// ╔════╗ Ayuda / Pulsa una tecla, en CP850 y casi sin tildes: leído como Windows saldría «ÉÍÍÍÍ»
		val dos = byteArrayOf(0xC9.toByte(), 0xCD.toByte(), 0xCD.toByte(), 0xCD.toByte(), 0xCD.toByte(), 0xBB.toByte()) +
			"\r\nPulsa una tecla para seguir.\r\n".toByteArray(Charsets.US_ASCII)
		val t = com.xebolax.lector.modelo.Textos.decodificar(dos)
		org.junit.Assert.assertTrue(t, t.startsWith("\u2554\u2550\u2550\u2550\u2550\u2557"))
		// Un texto de Windows con tildes sigue siendo de Windows
		val win = "El café está listo. ¿Quién viene?".toByteArray(charset("windows-1252"))
		org.junit.Assert.assertEquals("El café está listo. ¿Quién viene?", com.xebolax.lector.modelo.Textos.decodificar(win))
		// Un índice de Windows con puntos de guía (·····) no es de MS-DOS
		val texto = "Capítulo 1 ······ 5\nCapítulo 2 ······ 9\n"
		val indice = texto.toByteArray(charset("windows-1252"))
		org.junit.Assert.assertEquals(texto, com.xebolax.lector.modelo.Textos.decodificar(indice))
	}
}
