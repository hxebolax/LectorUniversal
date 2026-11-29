package com.xebolax.lector.radio

import java.io.OutputStream
import java.net.URL
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Grabar una emisora HLS (la que emite «por trozos»: una lista .m3u8 que se
 * renueva cada pocos segundos con los trozos de audio). Se lee la lista, se
 * van descargando los trozos nuevos y se escriben seguidos en un archivo:
 *
 * - Trozos MPEG-TS (.ts): el archivo es un .ts que se reproduce entero.
 * - Trozos de audio AAC sueltos (ADTS): un .aac.
 * - Trozos MP4 fragmentado (con #EXT-X-MAP): primero la cabecera y luego los
 *   trozos, un .m4a.
 *
 * Con cifrado AES-128 (el de HLS normal) se descifra cada trozo; otros
 * cifrados (DRM) no se pueden grabar.
 *
 * El análisis de las listas no usa nada de Android: se prueba en el PC (GrabadorHlsTest).
 */
object GrabadorHls {

	class Clave(val metodo: String, val url: String?, val iv: ByteArray?)

	class Trozo(val url: String, val secuencia: Long, val clave: Clave?)

	class ListaMedios(
		val trozos: List<Trozo>,
		/** Segundos que dura como mucho un trozo (para saber cada cuánto volver a pedir la lista). */
		val duracionObjetivo: Int,
		/** La lista no crece más (#EXT-X-ENDLIST): un programa grabado, no un directo. */
		val terminada: Boolean,
		/** Cabecera de los trozos MP4 fragmentados (#EXT-X-MAP). */
		val mapa: String?,
	)

	/** El cifrado no es AES-128 (DRM): no se puede grabar. */
	class CifradoNoAdmitido : Exception("cifrado")

	fun esMaestra(texto: String) = texto.contains("#EXT-X-STREAM-INF")

	/** Atributos de una etiqueta («BANDWIDTH=128000,CODECS="mp4a.40.2"»). */
	fun atributos(linea: String): Map<String, String> {
		val r = HashMap<String, String>()
		val cuerpo = linea.substringAfter(':', "")
		Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""").findAll(cuerpo).forEach { m -> r[m.groupValues[1]] = m.groupValues[2].trim('"') }
		return r
	}

	/**
	 * De una lista maestra, la variante que se graba: la de más calidad entre las
	 * de solo sonido (o, si no hay, la de más calidad).
	 */
	fun elegirVariante(texto: String, base: URL): String? {
		val lineas = texto.lines().map { it.trim() }
		val variantes = ArrayList<Triple<String, Long, Boolean>>()
		for ((i, l) in lineas.withIndex()) {
			if (!l.startsWith("#EXT-X-STREAM-INF")) continue
			val a = atributos(l)
			val uri = lineas.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
			val codecs = a["CODECS"].orEmpty()
			val soloSonido = codecs.isNotEmpty() && codecs.split(',').all { it.trim().startsWith("mp4a") || it.trim().startsWith("ac-3") || it.trim().startsWith("ec-3") || it.trim().startsWith("opus") || it.trim().startsWith("mp3") }
			variantes += Triple(URL(base, uri).toString(), a["BANDWIDTH"]?.toLongOrNull() ?: 0L, soloSonido || a["RESOLUTION"] == null)
		}
		val sonido = variantes.filter { it.third }
		return (sonido.ifEmpty { variantes }).maxByOrNull { it.second }?.first
	}

	/** Lee una lista de medios: sus trozos con su número de secuencia y su clave. */
	fun analizar(texto: String, base: URL): ListaMedios {
		var secuencia = 0L
		var objetivo = 6
		var terminada = false
		var mapa: String? = null
		var clave: Clave? = null
		val trozos = ArrayList<Trozo>()
		for (l0 in texto.lines()) {
			val l = l0.trim()
			when {
				l.isEmpty() -> Unit
				l.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> secuencia = l.substringAfter(':').trim().toLongOrNull() ?: 0L
				l.startsWith("#EXT-X-TARGETDURATION:") -> objetivo = l.substringAfter(':').trim().toDoubleOrNull()?.toInt()?.coerceIn(1, 60) ?: 6
				l.startsWith("#EXT-X-ENDLIST") -> terminada = true
				l.startsWith("#EXT-X-MAP:") -> atributos(l)["URI"]?.let { mapa = URL(base, it).toString() }
				l.startsWith("#EXT-X-KEY:") -> {
					val a = atributos(l)
					val metodo = a["METHOD"].orEmpty()
					clave = if (metodo == "NONE" || metodo.isEmpty()) null else Clave(
						metodo, a["URI"]?.let { URL(base, it).toString() },
						a["IV"]?.removePrefix("0x")?.removePrefix("0X")?.let { hex -> hexABytes(hex) },
					)
				}
				l.startsWith("#") -> Unit
				else -> {
					// Un trozo (con o sin #EXTINF delante)
					trozos += Trozo(URL(base, l).toString(), secuencia, clave)
					secuencia++
				}
			}
		}
		return ListaMedios(trozos, objetivo, terminada, mapa)
	}

	private fun hexABytes(hex: String): ByteArray {
		val limpio = hex.padStart(32, '0').takeLast(32)
		return ByteArray(16) { i -> limpio.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
	}

	/**
	 * Extensión del archivo según los trozos: por la cabecera (#EXT-X-MAP: MP4),
	 * por los primeros bytes del primer trozo (0x47: MPEG-TS; ID3 o 0xFFF: AAC) y,
	 * si no se sabe, por la dirección.
	 */
	fun extension(lista: ListaMedios, primero: ByteArray? = null): String {
		if (lista.mapa != null) return "m4a"
		if (primero != null && primero.size > 2) {
			if ((primero[0].toInt() and 0xFF) == 0x47) return "ts"
			// Sin la etiqueta ID3: ADTS (AAC) tiene la capa a 00; MP3, no
			val datos = sinId3(primero)
			if (datos.size > 2) {
				val b0 = datos[0].toInt() and 0xFF
				val b1 = datos[1].toInt() and 0xFF
				if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) return if ((b1 and 0x06) == 0) "aac" else "mp3"
			}
		}
		val ruta = lista.trozos.firstOrNull()?.url?.substringBefore('?')?.lowercase().orEmpty()
		return when {
			ruta.endsWith(".aac") || ruta.endsWith(".adts") -> "aac"
			ruta.endsWith(".mp3") -> "mp3"
			ruta.endsWith(".m4s") || ruta.endsWith(".mp4") || ruta.endsWith(".m4a") -> "m4a"
			else -> "ts"
		}
	}

	/**
	 * Quita la etiqueta ID3 que llevan al principio los trozos de audio AAC
	 * sueltos: seguidas dentro del archivo harían perder el paso a algunos reproductores.
	 */
	fun sinId3(datos: ByteArray): ByteArray {
		if (datos.size < 10 || datos[0] != 'I'.code.toByte() || datos[1] != 'D'.code.toByte() || datos[2] != '3'.code.toByte()) return datos
		val tam = ((datos[6].toInt() and 0x7F) shl 21) or ((datos[7].toInt() and 0x7F) shl 14) or ((datos[8].toInt() and 0x7F) shl 7) or (datos[9].toInt() and 0x7F)
		val pie = if ((datos[5].toInt() and 0x10) != 0) 10 else 0
		val desde = (10 + tam + pie).coerceAtMost(datos.size)
		return datos.copyOfRange(desde, datos.size)
	}

	/** Lo que se conserva entre reintentos de la misma grabación. */
	class Estado {
		/** Último trozo escrito: no se repite ni se salta ninguno. */
		var ultima = -1L
		/** La cabecera de los trozos MP4 ya está en el archivo. */
		var cabecera = false
	}

	/** La dirección .m3u8 no es HLS sino una lista con la dirección de un flujo normal (Icecast…): se graba por el camino de siempre. */
	class NoEsHls(val url: String) : Exception(url)

	/** Como mucho esto por descarga (un trozo o una lista): un flujo sin fin tomado por un trozo no agota la memoria. */
	private const val MAXIMO_DESCARGA = 16L * 1024 * 1024

	/** Descifra un trozo AES-128 (IV: el de la clave o el número de secuencia). */
	fun descifrar(datos: ByteArray, clave: ByteArray, iv: ByteArray?, secuencia: Long): ByteArray {
		val vector = iv ?: ByteArray(16).also { b -> for (i in 0 until 8) b[15 - i] = (secuencia shr (8 * i)).toByte() }
		val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
		c.init(Cipher.DECRYPT_MODE, SecretKeySpec(clave, "AES"), IvParameterSpec(vector))
		return c.doFinal(datos)
	}

	/**
	 * Descarga una dirección entera (una lista o un trozo), con un tope de tamaño.
	 * alConectar recibe la conexión mientras dura (para cortarla al detener).
	 */
	fun descargar(url: String, alConectar: (java.net.HttpURLConnection?) -> Unit = {}): Pair<ByteArray, URL> {
		val a = Flujos.abrir(url, icy = false, conectar = 10_000, leer = 20_000)
		alConectar(a.conexion)
		try {
			val salida = java.io.ByteArrayOutputStream()
			a.conexion.inputStream.use { e ->
				val bufer = ByteArray(32 * 1024)
				while (true) {
					val n = e.read(bufer)
					if (n < 0) break
					salida.write(bufer, 0, n)
					if (salida.size() > MAXIMO_DESCARGA) throw java.io.IOException("demasiado grande")
				}
			}
			return salida.toByteArray() to a.url
		} finally {
			alConectar(null)
			a.conexion.disconnect()
		}
	}

	/**
	 * Graba hasta que deje de estar activa o se acabe el tiempo. alAbrir crea el
	 * archivo con la extensión que toca (o devuelve el que ya había, al reintentar);
	 * dormir espera (y se corta al detener). Lanza IOException si la red falla (se
	 * reintenta fuera con el mismo estado) y NoEsHls si la lista no es de HLS.
	 */
	suspend fun grabar(
		url: String,
		activa: () -> Boolean,
		fin: Long,
		alAbrir: (String) -> OutputStream,
		dormir: suspend (Long) -> Unit,
		alEscribir: () -> Unit = {},
		estado: Estado = Estado(),
		alConectar: (java.net.HttpURLConnection?) -> Unit = {},
	) {
		// La lista maestra (varias calidades) lleva a la de medios
		var (bytes, donde) = descargar(url, alConectar)
		var texto = String(bytes, Charsets.UTF_8)
		var urlMedios = donde.toString()
		if (esMaestra(texto)) {
			urlMedios = elegirVariante(texto, donde) ?: throw java.io.IOException("hls")
			val r = descargar(urlMedios, alConectar)
			texto = String(r.first, Charsets.UTF_8)
			donde = r.second
		}
		// Una «.m3u8» que solo trae la dirección de un flujo normal (sin trozos de HLS)
		if (!texto.contains("#EXTINF") && !texto.contains("#EXT-X-TARGETDURATION")) {
			val primera = texto.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
				?: throw java.io.IOException("hls")
			throw NoEsHls(URL(donde, primera).toString())
		}
		var salida: OutputStream? = null
		val claves = HashMap<String, ByteArray>()
		var lista = analizar(texto, donde)
		var primera = true
		while (activa() && android.os.SystemClock.elapsedRealtime() < fin) {
			if (!primera) {
				val r = descargar(urlMedios, alConectar)
				lista = analizar(String(r.first, Charsets.UTF_8), r.second)
			}
			// La emisora volvió a empezar la numeración (codificador reiniciado, otro servidor): se sigue desde su final
			val ultimaDeLista = lista.trozos.lastOrNull()?.secuencia
			// (solo con un salto grande: una lista un poco atrasada de otro servidor de la red no cuenta; se espera sin escribir)
			if (ultimaDeLista != null && estado.ultima >= 0 && estado.ultima - ultimaDeLista > lista.trozos.size + 3) estado.ultima = (ultimaDeLista - 3).coerceAtLeast(-1L)
			// La primera vez, cerca del directo: los últimos trozos (como hace un reproductor)
			val nuevos = lista.trozos.filter { it.secuencia > estado.ultima }.let { if (estado.ultima < 0 && !lista.terminada) it.takeLast(3) else it }
			for (t in nuevos) {
				if (!activa() || android.os.SystemClock.elapsedRealtime() >= fin) break
				var datos = descargar(t.url, alConectar).first
				t.clave?.let { k ->
					if (k.metodo != "AES-128" || k.url == null) throw CifradoNoAdmitido()
					val clave = claves.getOrPut(k.url) { descargar(k.url, alConectar).first }
					datos = descifrar(datos, clave, k.iv, t.secuencia)
				}
				val s = salida ?: alAbrir(extension(lista, datos)).also { salida = it }
				// La cabecera de los trozos MP4, una sola vez al principio del archivo (también si falló al reintentar)
				if (!estado.cabecera) {
					lista.mapa?.let { s.write(descargar(it, alConectar).first) }
					estado.cabecera = true
				}
				s.write(if (lista.mapa == null) sinId3(datos) else datos)
				estado.ultima = t.secuencia
				alEscribir()
			}
			primera = false
			if (lista.terminada && lista.trozos.all { it.secuencia <= estado.ultima }) break
			// La mitad de lo que dura un trozo: así no se pierde ninguno
			dormir((lista.duracionObjetivo * 500L).coerceAtLeast(1000L))
		}
	}
}
