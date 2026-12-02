package com.xebolax.lector.audio

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.xebolax.lector.R
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Ecualizador de 10 bandas para el audio: audiolibros, podcasts y radio. La
 * voz que lee los documentos no pasa por aquí (va por el motor de voz), así
 * que nunca la cambia.
 *
 * Es un filtro propio dentro del reproductor (como [MezclaMono]), no el
 * ecualizador del sistema: este tiene solo 5 bandas en muchos móviles y en
 * otros no existe. Cada banda es un filtro de pico de una octava (los de la
 * «Audio EQ Cookbook» de Robert Bristow-Johnson) en las frecuencias de los
 * ecualizadores gráficos de siempre. Los cambios se oyen al momento.
 */
@UnstableApi
class Ecualizador : BaseAudioProcessor() {

	/** Lo que suena ahora: las ganancias en decibelios y la preamplificación. Lo comparten todos los reproductores. */
	class Curva(val bandas: IntArray, val previo: Int) {
		val plana get() = previo == 0 && bandas.all { it == 0 }
	}

	companion object {
		/** Las frecuencias centrales de las 10 bandas, en hercios. */
		val FRECUENCIAS = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
		const val MAX_DB = 12

		/** null = apagado (el sonido pasa sin tocar). */
		@Volatile
		var curva: Curva? = null
			private set

		fun poner(nueva: Curva?) {
			curva = nueva?.takeUnless { it.plana }
		}

		/**
		 * Los coeficientes de una banda (b0, b1, b2, a1, a2 divididos por a0).
		 * A 0 dB, o por encima de lo que cabe en el audio, el filtro neutro (no cambia nada).
		 */
		fun coeficientes(frecuencia: Int, db: Int, muestreo: Double): DoubleArray {
			if (db == 0 || frecuencia >= muestreo * 0.45) return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0)
			val a = 10.0.pow(db / 40.0)
			val w0 = 2 * PI * frecuencia / muestreo
			// Una octava de ancho (Q ≈ 1,41)
			val alfa = sin(w0) / (2 * 1.41)
			val a0 = 1 + alfa / a
			return doubleArrayOf((1 + alfa * a) / a0, (-2 * cos(w0)) / a0, (1 - alfa * a) / a0, (-2 * cos(w0)) / a0, (1 - alfa / a) / a0)
		}

		/**
		 * Cuánto sube de verdad la curva en su punto más alto, en decibelios: las
		 * bandas vecinas se suman (con 6, 5 y 4 dB en los graves, el pico pasa de 6).
		 * Se mira la respuesta de los 10 filtros juntos de 20 Hz a 20 kHz.
		 */
		fun picoDb(bandas: IntArray, muestreo: Double = 44100.0): Double {
			val filtros = FRECUENCIAS.indices.map { coeficientes(FRECUENCIAS[it], bandas.getOrElse(it) { 0 }, muestreo) }
			var maximo = 0.0
			for (paso in 0..240) {
				val f = 20.0 * 1000.0.pow(paso / 240.0)
				if (f >= muestreo / 2) break
				val w = 2 * PI * f / muestreo
				var db = 0.0
				for (q in filtros) {
					val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
					val nr = q[0] + q[1] * c1 + q[2] * c2
					val ni = -(q[1] * s1 + q[2] * s2)
					val dr = 1 + q[3] * c1 + q[4] * c2
					val di = -(q[3] * s1 + q[4] * s2)
					db += 10 * kotlin.math.log10((nr * nr + ni * ni) / (dr * dr + di * di))
				}
				if (db > maximo) maximo = db
			}
			return maximo
		}

		/** El texto de una banda: «31 hercios», «1 kilohercio»… (para leer y para ver). */
		fun nombreBanda(c: Context, i: Int): String {
			val f = FRECUENCIAS[i]
			return if (f >= 1000) c.resources.getQuantityString(R.plurals.eq_kilohercios, f / 1000, f / 1000)
			else c.resources.getQuantityString(R.plurals.eq_hercios, f, f)
		}
	}

	// Coeficientes de cada banda (b0, b1, b2, a1, a2 ya divididos por a0) y la memoria de cada canal
	private var usada: Curva? = null
	private var coeficientes = Array(0) { DoubleArray(5) }
	private var ganancia = 1.0
	/** Por canal, 4 valores por cada una de las 10 bandas (x1, x2, y1, y2), siempre en su sitio. */
	private var memoria = Array(0) { DoubleArray(0) }

	override fun onConfigure(formato: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
		// Solo PCM de 16 bits (lo normal, como la mezcla en mono); con otro formato no hace nada
		if (formato.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
		return formato
	}

	override fun onFlush() {
		// Un salto o un audio nuevo: la memoria de los filtros empieza de cero (si no, un chasquido)
		usada = null
		memoria = Array(0) { DoubleArray(0) }
	}

	override fun onReset() {
		usada = null
		coeficientes = Array(0) { DoubleArray(5) }
		memoria = Array(0) { DoubleArray(0) }
	}

	/**
	 * Calcula los filtros de la curva para la frecuencia de muestreo del audio.
	 * Las 10 bandas pasan siempre (las de 0 dB con el filtro neutro): así, al
	 * mover una banda con el audio sonando, la memoria de cada filtro sigue en
	 * su sitio y no se oye un chasquido.
	 */
	private fun preparar(c: Curva) {
		val muestreo = inputAudioFormat.sampleRate.toDouble()
		val canales = inputAudioFormat.channelCount.coerceAtLeast(1)
		coeficientes = Array(FRECUENCIAS.size) { coeficientes(FRECUENCIAS[it], c.bandas.getOrElse(it) { 0 }, muestreo) }
		ganancia = 10.0.pow(c.previo / 20.0)
		if (memoria.size != canales) memoria = Array(canales) { DoubleArray(FRECUENCIAS.size * 4) }
		usada = c
	}

	override fun queueInput(entrada: ByteBuffer) {
		if (!entrada.hasRemaining()) return
		val salida = replaceOutputBuffer(entrada.remaining())
		val c = curva
		if (c == null) {
			// Apagado: pasa tal cual; al volver a encenderlo, los filtros empiezan de cero (memoria vieja = chasquido)
			usada = null
			memoria = Array(0) { DoubleArray(0) }
			salida.put(entrada)
			salida.flip()
			return
		}
		// Curva nueva (se ha cambiado un control): la memoria de los filtros se conserva
		if (c !== usada) preparar(c)
		val canales = inputAudioFormat.channelCount.coerceAtLeast(1)
		val bandas = coeficientes.size
		var canal = 0
		while (entrada.remaining() >= 2) {
			var x = entrada.getShort() / 32768.0 * ganancia
			val m = memoria[canal]
			for (k in 0 until bandas) {
				val q = coeficientes[k]
				val o = k * 4
				val y = q[0] * x + q[1] * m[o] + q[2] * m[o + 1] - q[3] * m[o + 2] - q[4] * m[o + 3]
				m[o + 1] = m[o]
				m[o] = x
				m[o + 3] = m[o + 2]
				m[o + 2] = y
				x = y
			}
			salida.putShort((x * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort())
			canal = (canal + 1) % canales
		}
		// Si queda un byte suelto (no debería), pasa tal cual
		salida.put(entrada)
		salida.flip()
	}
}

/**
 * Los ajustes del ecualizador: encendido o apagado, tres ajustes guardados
 * (con su nombre), cuál se usa y, si se quiere, uno distinto para cada clase
 * de audio (audiolibros, podcasts y radio) o ninguno.
 */
object AjustesEcualizador {
	const val AJUSTES = 3

	/** Las clases de audio; el valor de cada una: «general», «no» o el número de ajuste. */
	enum class Ambito(val clave: String, val nombre: Int) {
		LIBROS("eq_ambito_libros", R.string.eq_ambito_libros),
		PODCASTS("eq_ambito_podcasts", R.string.eq_ambito_podcasts),
		RADIO("eq_ambito_radio", R.string.eq_ambito_radio),
	}

	/** Curvas ya hechas para cargar en un ajuste (nombre y ganancias de las 10 bandas). */
	val PREDEFINIDAS = listOf(
		R.string.eq_plano to intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
		R.string.eq_voz_clara to intArrayOf(-4, -3, -1, 0, 1, 3, 4, 3, 1, 0),
		R.string.eq_audiolibro to intArrayOf(-2, -1, 0, 1, 2, 2, 1, 0, -2, -3),
		R.string.eq_mas_graves to intArrayOf(6, 5, 4, 2, 0, 0, 0, 0, 0, 0),
		R.string.eq_mas_agudos to intArrayOf(0, 0, 0, 0, 0, 1, 2, 4, 5, 6),
		R.string.eq_musica to intArrayOf(4, 3, 1, 0, -1, -1, 0, 2, 3, 4),
		R.string.eq_altavoz to intArrayOf(-6, -4, -2, 0, 2, 3, 3, 2, 1, 0),
		R.string.eq_menos_ruido to intArrayOf(-6, -4, -1, 0, 1, 2, 1, -2, -5, -8),
	)

	private fun prefs(c: Context) = androidx.preference.PreferenceManager.getDefaultSharedPreferences(c)

	fun activo(c: Context) = prefs(c).getBoolean("eq_activo", false)
	fun ponerActivo(c: Context, si: Boolean) = prefs(c).edit().putBoolean("eq_activo", si).apply()

	/** El ajuste en uso (1, 2 o 3). */
	fun enUso(c: Context) = (prefs(c).getString("eq_ajuste", "1")?.toIntOrNull() ?: 1).coerceIn(1, AJUSTES)
	fun ponerEnUso(c: Context, n: Int) = prefs(c).edit().putString("eq_ajuste", n.toString()).apply()

	fun bandas(c: Context, n: Int): IntArray {
		val guardado = prefs(c).getString("eq_bandas_$n", "").orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }
		return IntArray(Ecualizador.FRECUENCIAS.size) { guardado.getOrElse(it) { 0 }.coerceIn(-Ecualizador.MAX_DB, Ecualizador.MAX_DB) }
	}

	fun ponerBandas(c: Context, n: Int, bandas: IntArray) = prefs(c).edit().putString("eq_bandas_$n", bandas.joinToString(",")).apply()

	fun previo(c: Context, n: Int) = prefs(c).getInt("eq_previo_$n", 0).coerceIn(-Ecualizador.MAX_DB, Ecualizador.MAX_DB)
	fun ponerPrevio(c: Context, n: Int, db: Int) = prefs(c).edit().putInt("eq_previo_$n", db).apply()

	/** Bajar el volumen lo que sube la banda más alta, para que no distorsione (por defecto, sí). */
	fun compensar(c: Context) = prefs(c).getBoolean("eq_compensar", true)
	fun ponerCompensar(c: Context, si: Boolean) = prefs(c).edit().putBoolean("eq_compensar", si).apply()

	fun nombre(c: Context, n: Int): String = prefs(c).getString("eq_nombre_$n", null)?.takeIf { it.isNotBlank() } ?: c.getString(R.string.eq_ajuste_n, n)
	fun ponerNombre(c: Context, n: Int, nombre: String) = prefs(c).edit().putString("eq_nombre_$n", nombre.trim()).apply()

	fun ambito(c: Context, a: Ambito): String = prefs(c).getString(a.clave, "general") ?: "general"
	fun ponerAmbito(c: Context, a: Ambito, valor: String) = prefs(c).edit().putString(a.clave, valor).apply()

	/** El ámbito de lo que suena: un libro de la biblioteca (o Compartidos), un podcast o noticia, o la radio. */
	fun ambitoActual(): Ambito {
		val e = ControlAudio.externo ?: return Ambito.LIBROS
		return when (e.seccionActividad) {
			com.xebolax.lector.datos.Actividad.RADIO -> Ambito.RADIO
			com.xebolax.lector.datos.Actividad.PODCASTS, com.xebolax.lector.datos.Actividad.NOTICIAS -> Ambito.PODCASTS
			else -> Ambito.LIBROS
		}
	}

	/** El ajuste que toca a lo que suena (o null: sin ecualizador). */
	fun ajusteActual(c: Context): Int? {
		if (!activo(c)) return null
		return when (val v = ambito(c, ambitoActual())) {
			"no" -> null
			"general" -> enUso(c)
			else -> v.toIntOrNull()?.coerceIn(1, AJUSTES) ?: enUso(c)
		}
	}

	/** El ajuste que suena ahora mismo (algo cargado en el reproductor y el ecualizador encendido), o null. */
	fun ajusteSonando(c: Context): Int? = if (ControlAudio.idLibro != -1L) ajusteActual(c) else null

	/** Pone en el reproductor la curva que toca ahora (al cambiar lo que suena o un ajuste). */
	fun aplicar(c: Context) {
		val n = ajusteActual(c) ?: return Ecualizador.poner(null)
		val bandas = bandas(c, n)
		// Lo que sube de verdad la curva en su punto más alto (las bandas vecinas se suman), redondeado hacia arriba
		val subida = if (compensar(c)) kotlin.math.ceil(Ecualizador.picoDb(bandas) - 0.05).toInt().coerceAtLeast(0) else 0
		Ecualizador.poner(Ecualizador.Curva(bandas, previo(c, n) - subida))
	}
}
