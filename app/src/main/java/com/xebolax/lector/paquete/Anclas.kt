package com.xebolax.lector.paquete

import com.xebolax.lector.modelo.Documento
import java.security.MessageDigest

/**
 * Cómo se dice «dónde» en un paquete .vupaq para que lo entiendan el Visor
 * Universal de Windows y esta app, que convierten el libro a texto cada uno a
 * su manera (ver adjuntos/FORMATO_PAQUETE_VUPAQ.md del Visor, § 1.2 y 1.3).
 *
 * Cada sitio va con varias formas de encontrarlo, de la más exacta a la más
 * aproximada: la posición propia de la app que lo hizo, el capítulo (archivo
 * del libro), el trozo de texto exacto con unas letras de antes y de después,
 * y el porcentaje. El algoritmo de búsqueda es el mismo que el del Visor
 * (nucleo/paquete.py, reanclar), para que las dos apps coloquen igual cada nota.
 *
 * Sin nada de Android: se prueba en el PC (AnclasTest).
 */
object Anclas {

	/** Letras de contexto antes y después de cada anotación (como en el Visor). */
	const val CONTEXTO = 48

	/** Tope del trozo exacto de un resaltado. */
	const val MAXIMO_EXACTO = 600

	/** Espacios de cualquier tipo (también el de no separación), igual en el PC y en Android. */
	private const val ESPACIO = "[\\s\\p{Z}\\u0085\\u200B\\uFEFF]"
	private val ESPACIOS = Regex("$ESPACIO+")

	/** Posición en el texto de esta app: bloque y carácter (y fin, en los tramos). */
	data class Lector(val bloque: Int, val caracter: Int, val bloqueFin: Int, val caracterFin: Int)

	data class Ancla(
		val porcentaje: Double,
		/** Posición del Visor de Windows (inicio, fin): solo la usa el Visor. */
		val visorInicio: Int? = null,
		val visorFin: Int? = null,
		val lector: Lector? = null,
		val seccionRuta: String = "",
		val seccionTitulo: String = "",
		val exacto: String = "",
		val antes: String = "",
		val despues: String = "",
	)

	/** Cómo se ha encontrado un ancla (para el resumen de la importación). */
	enum class Como { POSICION, TEXTO, CONTEXTO, PORCENTAJE }

	class Encontrada(val inicio: Int, val fin: Int, val como: Como)

	/**
	 * El texto plano de referencia del documento: los bloques unidos con «\n»
	 * (§ 3.3). Se monta una vez por importación o exportación.
	 */
	class Texto(val documento: Documento) {
		val texto: String
		/** Desplazamiento en el que empieza cada bloque. */
		val inicios: IntArray

		init {
			val n = documento.bloques.size
			inicios = IntArray(n)
			val sb = StringBuilder((documento.caracteres + n).coerceAtMost(Int.MAX_VALUE.toLong() - 8).toInt())
			for ((i, b) in documento.bloques.withIndex()) {
				if (i > 0) sb.append('\n')
				inicios[i] = sb.length
				sb.append(b.texto)
			}
			texto = sb.toString()
		}

		val longitud: Int get() = texto.length

		/** Desplazamiento de un bloque y un carácter suyo. */
		fun desplazamiento(bloque: Int, caracter: Int): Int {
			if (inicios.isEmpty()) return 0
			val b = bloque.coerceIn(0, inicios.size - 1)
			val largo = documento.bloques[b].texto.length
			return inicios[b] + caracter.coerceIn(0, largo)
		}

		/** Bloque y carácter de un desplazamiento (el «\n» entre dos bloques cuenta como final del primero). */
		fun posicion(desplazamiento: Int): Pair<Int, Int> {
			if (inicios.isEmpty()) return 0 to 0
			val d = desplazamiento.coerceIn(0, texto.length)
			var bajo = 0
			var alto = inicios.size - 1
			while (bajo < alto) {
				val medio = (bajo + alto + 1) / 2
				if (inicios[medio] <= d) bajo = medio else alto = medio - 1
			}
			return bajo to (d - inicios[bajo]).coerceIn(0, documento.bloques[bajo].texto.length)
		}

		/** Como posicion, pero un punto en el salto entre dos bloques es el principio del siguiente (para marcadores y comienzos). */
		fun posicionInicio(desplazamiento: Int): Pair<Int, Int> {
			val (b, c) = posicion(desplazamiento)
			return if (c >= documento.bloques[b].texto.length && b + 1 < documento.bloques.size) (b + 1) to 0 else b to c
		}

		/** Tramo (inicio, fin) del capítulo con esa ruta, si el documento la tiene. */
		fun tramoDe(ruta: String): Pair<Int, Int>? {
			if (ruta.isBlank()) return null
			val buscada = normalizarRuta(ruta)
			val lista = documento.secciones
			for ((i, s) in lista.withIndex()) {
				if (normalizarRuta(s.ruta) != buscada) continue
				val desde = desplazamiento(s.bloque, 0)
				val hasta = lista.getOrNull(i + 1)?.let { desplazamiento(it.bloque, 0) } ?: texto.length
				return desde to hasta.coerceAtLeast(desde)
			}
			return null
		}

		/** SHA-256 del texto: dice si otra copia de esta app ve exactamente el mismo texto. */
		val huella: String by lazy {
			// Bloque a bloque: da lo mismo que el SHA-256 del texto unido, sin otra copia de 60 MB en memoria
			val md = MessageDigest.getInstance("SHA-256")
			val salto = byteArrayOf('\n'.code.toByte())
			for ((i, b) in documento.bloques.withIndex()) {
				if (i > 0) md.update(salto)
				md.update(b.texto.toByteArray(Charsets.UTF_8))
			}
			md.digest().joinToString("") { "%02x".format(it) }
		}
	}

	/** Rutas dentro del libro comparables: sin «./», sin «../», con «/», sin «/» inicial y con los %20 decodificados (§ 3.1). */
	fun normalizarRuta(ruta: String): String {
		val decodificada = runCatching { java.net.URLDecoder.decode(ruta.replace("+", "%2B"), "UTF-8") }.getOrDefault(ruta)
		val partes = ArrayList<String>()
		for (p in decodificada.replace('\\', '/').substringBefore('#').split('/')) when (p) {
			"", "." -> Unit
			".." -> if (partes.isNotEmpty()) partes.removeAt(partes.size - 1)
			else -> partes += p
		}
		return partes.joinToString("/")
	}

	fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

	// --- Crear anclas -----------------------------------------------------------------------

	/** Hasta n puntos de código antes de i (sin partir un emoji). */
	private fun antesDe(t: String, i: Int, n: Int): String {
		val desde = runCatching { t.offsetByCodePoints(i, -n) }.getOrDefault(0)
		return t.substring(desde.coerceIn(0, i), i)
	}

	/** Hasta n puntos de código desde i. */
	private fun desdeHasta(t: String, i: Int, n: Int): String {
		val hasta = runCatching { t.offsetByCodePoints(i, n) }.getOrDefault(t.length)
		return t.substring(i, hasta.coerceIn(i, t.length))
	}

	/** Todas las formas de volver a encontrar un tramo (o un punto si fin == inicio). */
	fun crear(ref: Texto, inicio: Int, fin: Int = inicio): Ancla {
		val t = ref.texto
		val ini = inicio.coerceIn(0, t.length)
		val f = fin.coerceIn(ini, t.length)
		val (bloque, caracter) = ref.posicionInicio(ini)
		val (bloqueFin, caracterFin) = if (f == ini) bloque to caracter else ref.posicion(f)
		val seccion = ref.documento.seccionDe(bloque)
		val capitulo = ref.documento.capituloDe(bloque)?.titulo.orEmpty()
		val exacto = t.substring(ini, f).let { if (it.codePointCount(0, it.length) > MAXIMO_EXACTO) desdeHasta(it, 0, MAXIMO_EXACTO) else it }
		return Ancla(
			porcentaje = Math.round(ini * 100.0 / t.length.coerceAtLeast(1) * 10000.0) / 10000.0,
			lector = Lector(bloque, caracter, bloqueFin, caracterFin),
			seccionRuta = seccion?.ruta.orEmpty(),
			seccionTitulo = capitulo,
			exacto = exacto,
			antes = antesDe(t, ini, CONTEXTO),
			despues = desdeHasta(t, f, CONTEXTO),
		)
	}

	// --- Encontrar anclas (§ 1.3) ---------------------------------------------------------------

	private fun normalizar(t: String) = t.split(ESPACIOS).filter { it.isNotEmpty() }.joinToString(" ")

	/** Expresión que encuentra el trozo aunque cambien los espacios y saltos de línea. */
	private fun flexible(trozo: String): Regex? {
		val palabras = trozo.split(ESPACIOS).filter { it.isNotEmpty() }
		if (palabras.isEmpty()) return null
		return Regex(palabras.joinToString("$ESPACIO+") { Regex.escape(it) })
	}

	/** Dónde aparece el trozo entre desde y hasta: primero tal cual y, si no, con espacios flexibles. */
	internal fun coincidencias(texto: String, buscado: String, desde: Int, hasta: Int, tope: Int = 500): List<Pair<Int, Int>> {
		val salida = ArrayList<Pair<Int, Int>>()
		if (buscado.isEmpty()) return salida
		val limite = hasta.coerceAtMost(texto.length)
		val inicio = desde.coerceIn(0, limite)
		// Literal y solo dentro del tramo (indexOf no tiene tope y recorrería el resto del libro)
		val literal = java.util.regex.Pattern.compile(buscado, java.util.regex.Pattern.LITERAL).matcher(texto)
		var sitio = inicio
		while (sitio <= limite && salida.size < tope) {
			literal.region(sitio, limite)
			if (!literal.find()) break
			salida += literal.start() to literal.end()
			sitio = literal.start() + 1
		}
		if (salida.isNotEmpty()) return salida
		val patron = flexible(buscado) ?: return salida
		val m = patron.toPattern().matcher(texto)
		m.region(inicio, limite)
		while (m.find() && salida.size < tope) salida += m.start() to m.end()
		return salida
	}

	/** Letras que coinciden empezando por el final (contexto de antes). */
	private fun parecidoFinal(uno: String, otro: String): Int {
		val a = normalizar(uno)
		val b = normalizar(otro)
		var n = 0
		while (n < minOf(a.length, b.length) && a[a.length - 1 - n] == b[b.length - 1 - n]) n++
		return n
	}

	/** Letras que coinciden empezando por el principio (contexto de después). */
	private fun parecidoInicial(uno: String, otro: String): Int {
		val a = normalizar(uno)
		val b = normalizar(otro)
		var n = 0
		while (n < minOf(a.length, b.length) && a[n] == b[n]) n++
		return n
	}

	/**
	 * Encuentra en este documento el tramo que describe un ancla.
	 * mismaApp: el paquete lo hizo esta app con exactamente el mismo texto
	 * (misma huella): su posición propia vale tal cual.
	 */
	fun encontrar(ref: Texto, a: Ancla, mismaApp: Boolean = false): Encontrada {
		val texto = ref.texto
		val total = texto.length
		val propia = a.lector
		if (mismaApp && propia != null) {
			val ini = ref.desplazamiento(propia.bloque, propia.caracter)
			val fin = ref.desplazamiento(propia.bloqueFin, propia.caracterFin).coerceAtLeast(ini)
			return Encontrada(ini, fin, Como.POSICION)
		}
		val cerca = (total * a.porcentaje.coerceIn(0.0, 100.0) / 100.0).toInt()
		// Dónde buscar primero: el mismo capítulo, si este documento lo tiene
		val tramos = listOfNotNull(ref.tramoDe(a.seccionRuta), 0 to total)

		fun elegir(candidatos: List<Pair<Int, Int>>): Pair<Int, Int> = candidatos.maxWith(
			compareBy<Pair<Int, Int>>(
				{ c ->
					parecidoFinal(texto.substring((c.first - CONTEXTO * 2).coerceAtLeast(0), c.first), a.antes) +
						parecidoInicial(texto.substring(c.second, (c.second + CONTEXTO * 2).coerceAtMost(total)), a.despues)
				},
				{ c -> -kotlin.math.abs(c.first - cerca) },
			)
		)

		if (a.exacto.isNotBlank()) for ((desde, hasta) in tramos) {
			val candidatos = coincidencias(texto, a.exacto, desde, hasta)
			if (candidatos.isNotEmpty()) {
				val (ini, fin) = elegir(candidatos)
				return Encontrada(ini, fin, Como.TEXTO)
			}
		}
		// Un marcador sin selección se encuentra por lo que lo rodea
		val juntos = a.antes + a.despues
		for ((alrededor, desplazamiento, esDespues) in listOf(
			Triple(juntos, a.antes.length, a.antes.isEmpty()),
			Triple(a.despues, 0, true),
			Triple(a.antes, a.antes.length, false),
		)) {
			if (alrededor.trim().length < 12) continue
			for ((desde, hasta) in tramos) {
				val candidatos = coincidencias(texto, alrededor, desde, hasta)
				if (candidatos.isEmpty()) continue
				val ini = elegir(candidatos.map { it.first to it.first }).first
				var punto = (ini + desplazamiento).coerceAtMost(total)
				// Con espacios flexibles la longitud real puede variar: se busca el final del contexto de antes
				if (!esDespues && a.antes.isNotBlank()) {
					coincidencias(texto, a.antes, (ini - 4).coerceAtLeast(0), (ini + a.antes.length + 64).coerceAtMost(total), tope = 1)
						.firstOrNull()?.let { punto = it.second }
				}
				// Si lo que venía detrás empezaba con letra, el punto va en la letra y no en un espacio de delante
				if (a.despues.isNotEmpty() && !a.despues[0].isWhitespace()) {
					while (punto < total && texto[punto].isWhitespace()) punto++
				}
				return Encontrada(punto, punto, Como.CONTEXTO)
			}
		}
		// Por el porcentaje: al principio de su bloque
		val (bloque, _) = ref.posicion(cerca)
		val punto = if (total == 0) 0 else ref.desplazamiento(bloque, 0)
		return Encontrada(punto, punto, Como.PORCENTAJE)
	}
}
