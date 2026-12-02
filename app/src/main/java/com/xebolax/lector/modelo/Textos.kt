package com.xebolax.lector.modelo

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Limpieza de texto y detección de codificaciones, comunes a todos los formatos. */
object Textos {

	/** Guion blando, espacios de anchura cero y marcas de dirección que el lector de pantalla no debe ver. */
	private val INVISIBLES = Regex("[­​‌‍⁠﻿‎‏]")
	private val ESPACIOS = Regex("[ \t  -   　]+")

	/** Quita invisibles y convierte los espacios especiales en espacios normales (sin recortar). */
	fun limpiar(texto: String): String {
		if (texto.isEmpty()) return texto
		return INVISIBLES.replace(texto, "").replace(' ', ' ').trim()
	}

	/** Une espacios seguidos en uno (para HTML y PDF). */
	fun unirEspacios(texto: String): String = ESPACIOS.replace(texto, " ")

	/**
	 * Limpia el texto de un bloque y recoloca los enlaces: quita invisibles y
	 * los espacios del principio y del final sin que los enlaces se desplacen.
	 */
	fun recortarConEnlaces(texto: String, enlaces: List<Enlace>): Pair<String, List<Enlace>> {
		val sb = StringBuilder(texto.length)
		// mapa[i] = posición en el resultado del carácter i del original
		val mapa = IntArray(texto.length + 1)
		for (i in texto.indices) {
			mapa[i] = sb.length
			val c = texto[i]
			when {
				c == '­' || c == '​' || c == '‌' || c == '‍' || c == '⁠' || c == '﻿' ||
					c == '‎' || c == '‏' -> Unit
				c == ' ' -> sb.append(' ')
				else -> sb.append(c)
			}
		}
		mapa[texto.length] = sb.length
		var inicio = 0
		while (inicio < sb.length && sb[inicio].isWhitespace()) inicio++
		var fin = sb.length
		while (fin > inicio && sb[fin - 1].isWhitespace()) fin--
		val resultado = sb.substring(inicio, fin)
		val nuevos = enlaces.mapNotNull { e ->
			val a = (mapa[e.inicio.coerceIn(0, texto.length)] - inicio).coerceIn(0, resultado.length)
			val b = (mapa[e.fin.coerceIn(0, texto.length)] - inicio).coerceIn(0, resultado.length)
			if (b > a) Enlace(a, b, e.destino) else null
		}
		return resultado to nuevos
	}

	/**
	 * Decodifica bytes de texto: BOM (UTF-8/16/32), charset declarado (XML o
	 * HTML, en los primeros 2 KB), UTF-8 estricto y, si falla, windows-1252
	 * (o la codificación indicada como alternativa).
	 */
	fun decodificar(bytes: ByteArray, alternativa: String = "windows-1252"): String {
		if (bytes.size >= 4) {
			val b0 = bytes[0].toInt() and 0xFF
			val b1 = bytes[1].toInt() and 0xFF
			val b2 = bytes[2].toInt() and 0xFF
			val b3 = bytes[3].toInt() and 0xFF
			if (b0 == 0 && b1 == 0 && b2 == 0xFE && b3 == 0xFF) return String(bytes, 4, bytes.size - 4, Charset.forName("UTF-32BE"))
			if (b0 == 0xFF && b1 == 0xFE && b2 == 0 && b3 == 0) return String(bytes, 4, bytes.size - 4, Charset.forName("UTF-32LE"))
		}
		if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
			return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
		}
		if (bytes.size >= 2) {
			if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
			if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
			// UTF-16 sin BOM: muchos ceros en posiciones pares o impares
			if (bytes.size >= 64) {
				var pares = 0
				var impares = 0
				for (i in 0 until minOf(bytes.size, 2000)) if (bytes[i].toInt() == 0) { if (i % 2 == 0) pares++ else impares++ }
				val muestra = minOf(bytes.size, 2000) / 2
				if (impares > muestra * 0.4 && pares < muestra * 0.05) return String(bytes, Charsets.UTF_16LE)
				if (pares > muestra * 0.4 && impares < muestra * 0.05) return String(bytes, Charsets.UTF_16BE)
			}
		}
		val utf8 = try {
			Charsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(bytes)).toString()
		} catch (_: CharacterCodingException) {
			null
		}
		declarado(bytes)?.let { nombre ->
			runCatching { Charset.forName(nombre) }.getOrNull()?.let { cs ->
				// Lo declarado manda, salvo si el texto es UTF-8 válido con letras fuera del ASCII: un TXT en UTF-8
				// que habla de «charset=iso-8859-1» no es de esa codificación (y por casualidad no sale UTF-8 válido)
				val sieteBits = nombre.contains("2022") || nombre.equals("utf-7", ignoreCase = true)
				if (cs != Charsets.UTF_8 && (utf8 == null || sieteBits || bytes.none { it < 0 })) return String(bytes, cs)
			}
		}
		return utf8 ?: run {
			// No es UTF-8: Windows (lo habitual) o MS-DOS (TXT antiguos, CP850 o CP437); gana la que dé texto con sentido
			val muestra = bytes.copyOf(minOf(bytes.size, 64 * 1024))
			// Con líneas de recuadros (╔════╗) es de MS-DOS seguro: leídas como Windows parecen «ÉÍÍÍ» y sumarían como tildes
			val dos = lineasDeCajas(muestra)
			// Con recuadros, se juzga el texto sin ellos y, si empatan, gana MS-DOS (va primera)
			val juzgada = if (dos) sinCajas(muestra) else muestra
			val candidatas = (if (dos) listOf("IBM850", "IBM437", alternativa) else listOf(alternativa, "IBM850", "IBM437"))
				.mapNotNull { runCatching { Charset.forName(it) }.getOrNull() }.distinct()
			val mejor = candidatas.maxByOrNull { puntuacion(String(juzgada, it)) } ?: Charsets.ISO_8859_1
			String(bytes, mejor)
		}
	}

	/** Bytes de dibujo de cajas de MS-DOS, sin el 0xB7 (en Windows, el «·» de los puntos de guía del índice). */
	private fun esCaja(v: Int) = (v in 0xB0..0xDF && v != 0xB7) || v == 0xF9 || v == 0xFA || v == 0xFE

	/**
	 * El texto sin ningún byte de cajas, para juzgar solo por lo demás: las
	 * esquinas (╔ ╗) leídas como Windows serían «É» y «»» y contarían como
	 * tildes. Las tildes de las minúsculas no están en ese rango ni en Windows
	 * ni en MS-DOS, así que siguen decidiendo.
	 */
	private fun sinCajas(b: ByteArray): ByteArray {
		val salida = java.io.ByteArrayOutputStream(b.size)
		for (x in b) if (!esCaja(x.toInt() and 0xFF)) salida.write(x.toInt())
		return salida.toByteArray()
	}

	/**
	 * ¿Hay líneas de recuadros de MS-DOS? El mismo byte de dibujo de cajas
	 * repetido (═══, ───, ░░░). En texto casi todo ASCII basta una racha de 4;
	 * si hay muchos bytes altos, hacen falta 8 (como en Paperback, #1359).
	 */
	internal fun lineasDeCajas(b: ByteArray): Boolean {
		val altos = b.count { it < 0 }
		if (altos == 0) return false
		val largo = if (altos * 2 < b.size) 4 else 8
		var racha = 0
		var anterior = -1
		for (x in b) {
			val v = x.toInt() and 0xFF
			val caja = esCaja(v)
			racha = when {
				caja && v == anterior -> racha + 1
				caja -> 1
				else -> 0
			}
			anterior = v
			if (racha >= largo) return true
		}
		return false
	}

	private val RANGO_CAJAS = '\u2500'..'\u259F'
	private val RANGO_C1 = '\u0080'..'\u009F'
	private const val SUSTITUTO = '\uFFFD'
	/** Signos que en un texto normal casi no salen, pero sí al leer MS-DOS como Windows. */
	private const val RAROS = "\u0192\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u017D\u02DC\u2122\u0161\u0153\u017E\u0178\u00A4\u00A6\u00A8\u00AF\u00B4\u00B8"
	private val LETRAS = "áéíóúñüÁÉÍÓÚÑÜàèìòùçÇ¿¡ºª€"

	/** Cuánto parece texto de verdad: letras con tilde y eñes suman; dibujos de cajas y controles restan. */
	private fun puntuacion(t: String): Int {
		var p = 0
		for (ch in t) {
			when {
				ch in LETRAS -> p += 2
				ch in RANGO_CAJAS || ch in RANGO_C1 || ch == SUSTITUTO || ch in RAROS -> p -= 3
			}
		}
		return p
	}

	private val DECLARACION = Regex("""(?:encoding|charset)\s*=\s*["']?([A-Za-z0-9_\-:.]+)""", RegexOption.IGNORE_CASE)

	/** Codificación declarada en la cabecera XML o en el meta de HTML. */
	fun declarado(bytes: ByteArray): String? {
		val cabecera = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
		return DECLARACION.find(cabecera)?.groupValues?.get(1)
	}

	/** Número de palabras aproximado. */
	fun palabras(texto: String): Int {
		var n = 0
		var dentro = false
		for (c in texto) {
			if (c.isLetterOrDigit()) {
				if (!dentro) { n++; dentro = true }
			} else dentro = false
		}
		return n
	}
}
