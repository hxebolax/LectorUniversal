package com.xebolax.lector

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.xebolax.lector.audio.Ecualizador
import com.xebolax.lector.datos.OrdenNaturalTexto
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** El ecualizador cambia lo que debe (y solo eso), y el orden natural de la Biblioteca. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class EcualizadorTest {

	private val muestreo = 44100

	@After
	fun apagar() = Ecualizador.poner(null)

	/** El volumen eficaz (RMS) de un tono puro tras pasar por el ecualizador, sin el arranque del filtro. */
	private fun rms(frecuencia: Double, canales: Int = 1): Double {
		val e = Ecualizador()
		e.configure(AudioProcessor.AudioFormat(muestreo, canales, C.ENCODING_PCM_16BIT))
		e.flush()
		val n = muestreo / 2
		val entrada = ByteBuffer.allocateDirect(n * 2 * canales).order(ByteOrder.nativeOrder())
		for (i in 0 until n) {
			val v = (sin(2 * PI * frecuencia * i / muestreo) * 8000).toInt().toShort()
			repeat(canales) { entrada.putShort(v) }
		}
		entrada.flip()
		e.queueInput(entrada)
		val salida = e.output.order(ByteOrder.nativeOrder())
		val muestras = ArrayList<Int>()
		while (salida.remaining() >= 2) muestras += salida.getShort().toInt()
		assertEquals(n * canales, muestras.size)
		// Solo la segunda mitad (el filtro ya está asentado) y el primer canal
		val tramo = muestras.drop(muestras.size / 2).filterIndexed { i, _ -> i % canales == 0 }
		return sqrt(tramo.sumOf { it.toDouble() * it } / tramo.size)
	}

	private val base by lazy { 8000 / sqrt(2.0) }

	@Test
	fun apagadoNoCambiaNada() {
		Ecualizador.poner(null)
		assertEquals(1.0, rms(1000.0) / base, 0.01)
		// Una curva plana es lo mismo que apagado
		Ecualizador.poner(Ecualizador.Curva(IntArray(10), 0))
		assertEquals(null, Ecualizador.curva)
	}

	@Test
	fun subeSuBandaYNoLasDemas() {
		// +6 dB en 1 kHz: el tono de 1 kHz dobla su amplitud; uno de 62 Hz queda igual
		Ecualizador.poner(Ecualizador.Curva(intArrayOf(0, 0, 0, 0, 0, 6, 0, 0, 0, 0), 0))
		assertEquals(2.0, rms(1000.0) / base, 0.1)
		assertEquals(1.0, rms(62.0) / base, 0.05)
		// −6 dB en 62 Hz: la mitad, también en estéreo (cada canal con su propio filtro)
		Ecualizador.poner(Ecualizador.Curva(intArrayOf(0, -6, 0, 0, 0, 0, 0, 0, 0, 0), 0))
		assertEquals(0.5, rms(62.0, canales = 2) / base, 0.05)
	}

	@Test
	fun preamplificacionYSinSaturar() {
		Ecualizador.poner(Ecualizador.Curva(IntArray(10), -6))
		assertEquals(0.5, rms(1000.0) / base, 0.02)
		// +12 dB a un tono fuerte: se recorta en el máximo, nunca da la vuelta (no hay chasquidos de desbordamiento)
		Ecualizador.poner(Ecualizador.Curva(intArrayOf(0, 0, 0, 0, 0, 12, 0, 0, 0, 0), 0))
		assertTrue(rms(1000.0) <= 32768.0)
	}

	@Test
	fun picoRealConBandasVecinas() {
		// 6, 5 y 4 dB seguidos en los graves suman más de 6 dB: la compensación debe ser mayor que la banda más alta
		val p = Ecualizador.picoDb(intArrayOf(6, 5, 4, 2, 0, 0, 0, 0, 0, 0))
		assertTrue("pico $p", p > 6.5)
		assertEquals(0.0, Ecualizador.picoDb(IntArray(10)), 0.01)
		// Una sola banda: su pico es su ganancia
		assertEquals(6.0, Ecualizador.picoDb(intArrayOf(0, 0, 0, 0, 0, 6, 0, 0, 0, 0)), 0.3)
	}

	@Test
	fun ordenNatural() {
		val lista = listOf("Capítulo 10", "capítulo 2", "Zeta", "Álvaro", "alba", "Capítulo 1")
		assertEquals(listOf("alba", "Álvaro", "Capítulo 1", "capítulo 2", "Capítulo 10", "Zeta"), lista.sortedWith(OrdenNaturalTexto))
		assertEquals(listOf("01 Inicio.mp3", "2 Medio.mp3", "10 Final.mp3"), listOf("10 Final.mp3", "01 Inicio.mp3", "2 Medio.mp3").sortedWith(OrdenNaturalTexto))
	}
}
