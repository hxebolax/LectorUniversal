package com.xebolax.lector.servidor

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * El único intérprete de las respuestas del servidor de biblioteca: recibe el
 * estado, las cabeceras y el cuerpo, y dice qué hacer. Es una función pura
 * (sin red ni pantalla, con el reloj inyectado): se prueba en el PC.
 *
 * Los textos de error llegan del servidor ya en español y pensados para leerse
 * en voz alta: se enseñan tal cual. Una página HTML no se enseña nunca (algunos
 * servidores responden HTML en inglés): entonces el texto es null y la
 * pantalla pone uno propio según lo que se estaba haciendo.
 */
object Interprete {

	sealed class Decision {
		/** 2xx: lo que llegó (JSON, o null si no lo es o no hay cuerpo). */
		class Bien(val json: JSONObject?) : Decision()
		/** 409 con «confirmar» (o con en_la_biblioteca / parecidas): preguntar y repetir con "confirmado": true. */
		class Confirmar(val json: JSONObject) : Decision()
		/** 422: el campo que hay que corregir (vacío si no es de ninguno) y el error; libro: en los órdenes, el libro. */
		class Corregir(val campo: String, val texto: String?, val libro: Long?) : Decision()
		/** 401 con "renovar": renovar sin decir nada y repetir una vez. */
		object Renovar : Decision()
		/**
		 * 401 con "entrar" (o sin más): volver a pedir usuario y contraseña.
		 * conAccion: lo dijo el servidor con "accion": "entrar" (un 401 sin ella,
		 * de un proxy por ejemplo, no borra la sesión guardada).
		 */
		class Entrar(val texto: String?, val conAccion: Boolean = false) : Decision()
		/** 403 con "politica": hay que aceptar la política nueva en la web. */
		class Politica(val texto: String?) : Decision()
		/** 403 sin acción: no se reintenta. */
		class Prohibido(val texto: String?) : Decision()
		/** 429: no pedir nada a ese servidor hasta «hasta» (ms). */
		class Esperar(val texto: String?, val hasta: Long) : Decision()
		/** 503: igual, por mantenimiento. */
		class Mantenimiento(val texto: String?, val hasta: Long) : Decision()
		/** 404. */
		class NoEsta(val texto: String?) : Decision()
		/** Lo demás. */
		class Fallo(val estado: Int, val texto: String?) : Decision()
	}

	/** La espera si no llega Retry-After. */
	const val ESPERA_POR_DEFECTO = 60_000L

	/** Cuánto texto de un cuerpo text/plain se enseña como mucho. */
	private const val MAX_TEXTO = 500

	/**
	 * Decide qué hacer con una respuesta. cabeceras: con el nombre en
	 * minúsculas. ahora: el reloj (ms), inyectado para las pruebas.
	 */
	fun decidir(estado: Int, cabeceras: Map<String, String>, cuerpo: ByteArray?, ahora: Long): Decision {
		val tipo = cabeceras["content-type"].orEmpty().lowercase()
		val json = json(tipo, cuerpo)
		val texto = json?.let { texto(it, "error") } ?: textoPlano(tipo, cuerpo)
		val accion = json?.optString("accion").orEmpty()
		return when {
			estado in 200..299 -> Decision.Bien(json)
			estado == 409 && json != null && (json.has("confirmar") || json.has("en_la_biblioteca") || json.has("parecidas")) -> Decision.Confirmar(json)
			estado == 422 -> Decision.Corregir(
				json?.optString("campo").orEmpty(), texto,
				json?.let { j -> if (j.has("libro") && !j.isNull("libro")) j.optLong("libro") else null },
			)
			estado == 401 && accion == "renovar" -> Decision.Renovar
			estado == 401 && accion == "entrar" -> Decision.Entrar(texto, true)
			estado == 403 && accion == "politica" -> Decision.Politica(texto)
			estado == 403 -> Decision.Prohibido(texto)
			estado == 429 -> Decision.Esperar(texto, ahora + esperaDe(cabeceras["retry-after"], ahora))
			estado == 503 -> Decision.Mantenimiento(texto, ahora + esperaDe(cabeceras["retry-after"], ahora))
			estado == 404 -> Decision.NoEsta(texto)
			else -> Decision.Fallo(estado, texto)
		}
	}

	/** El cuerpo como JSON, si lo es (por el tipo o porque empieza por «{»). */
	fun json(tipo: String, cuerpo: ByteArray?): JSONObject? {
		if (cuerpo == null || cuerpo.isEmpty()) return null
		val t = String(cuerpo, Charsets.UTF_8).trimStart('﻿', ' ', '\n', '\r', '\t')
		if (!tipo.contains("json") && !t.startsWith("{")) return null
		return runCatching { JSONObject(t) }.getOrNull()
	}

	/** Un texto del JSON (null si falta, es null o está vacío). */
	fun texto(o: JSONObject?, clave: String): String? =
		if (o == null || !o.has(clave) || o.isNull(clave)) null else o.optString(clave).takeIf { it.isNotBlank() }

	/** El cuerpo text/plain corto, en UTF-8 (nunca una página HTML). */
	private fun textoPlano(tipo: String, cuerpo: ByteArray?): String? {
		if (cuerpo == null || cuerpo.isEmpty() || !tipo.startsWith("text/plain")) return null
		val t = String(cuerpo, Charsets.UTF_8).trim()
		if (t.isEmpty() || t.length > MAX_TEXTO || t.startsWith("<")) return null
		return t
	}

	/** Retry-After en segundos o como fecha HTTP; sin cabecera (o sin entenderla), un minuto. */
	fun esperaDe(retryAfter: String?, ahora: Long): Long {
		val v = retryAfter?.trim().orEmpty()
		if (v.isEmpty()) return ESPERA_POR_DEFECTO
		v.toLongOrNull()?.let { return (it * 1000).coerceAtLeast(0) }
		val fecha = runCatching {
			SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }.parse(v)
		}.getOrNull() ?: return ESPERA_POR_DEFECTO
		return (fecha.time - ahora).coerceAtLeast(0)
	}
}
