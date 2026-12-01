package com.xebolax.lector.catalogo

import android.util.Base64
import com.xebolax.lector.BuildConfig
import kotlinx.coroutines.ensureActive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Conexión con los catálogos OPDS: descarga listas y libros entrando con tu
 * usuario y contraseña cuando el catálogo lo pide.
 *
 * - HTTP Basic (Calibre-Web, Komga, Ubooquity, COPS con contraseña…) y HTTP
 *   Digest (el servidor de contenido de Calibre lo usa por defecto).
 * - Token de OAuth («Bearer»), conseguido con usuario y contraseña (OAuth con
 *   contraseña de Authentication for OPDS) o entrando en la web del catálogo
 *   (OAuth implícito).
 * - Si el catálogo dice que hay que entrar (401), se lanza NecesitaEntrar con
 *   su documento de autenticación, si lo tiene (en la respuesta o en la
 *   cabecera Link), para pedir los datos con sus propias etiquetas.
 *
 * Seguridad: los datos solo se envían al servidor del catálogo (no a otro al
 * que redirija) y nunca sin cifrar si el catálogo es https.
 */
object ClienteOpds {

	/** Cómo entrar en un catálogo. origen: la dirección del catálogo (los datos solo van a ese servidor). */
	class Sesion(
		val origen: String, val usuario: String = "", val clave: String = "", val token: String = "",
		/** La persona aceptó mandar la contraseña sin cifrar (http) a este catálogo. */
		val sinCifrarPermitido: Boolean = false,
	) {
		val vacia: Boolean get() = usuario.isBlank() && token.isBlank()
	}

	/**
	 * Hay que entrar: con el documento de autenticación del catálogo, si lo
	 * tiene. fallo: los datos dados no valen. texto: lo que dice el servidor
	 * (texto corto, nunca una página HTML).
	 */
	open class NecesitaEntrar(val documento: Opds.Autenticacion?, val fallo: Boolean, val url: String, val texto: String? = null) : Exception("401")

	/** El catálogo pide la contraseña con HTTP Basic y la conexión no está cifrada: antes hay que preguntar. */
	class SinCifrar(url: String) : NecesitaEntrar(null, false, url)

	/** texto: lo que dice el servidor (corto, nunca HTML); hasta: con 429 o 503, cuándo se puede volver a pedir (ms). */
	class ErrorHttp(val codigo: Int, val url: String, val texto: String? = null, val hasta: Long = 0) : Exception("HTTP $codigo")

	class Respuesta(val texto: String, val tipo: String, val url: String)

	class Archivo(val tipo: String, val nombre: String?, val url: String)

	private const val AGENTE = "LectorUniversal/${BuildConfig.VERSION_NAME} (Android; OPDS)"
	private const val ACEPTA = "application/atom+xml;profile=opds-catalog, application/opds+json, application/opds-publication+json, application/atom+xml;q=0.9, application/json;q=0.8, application/xml;q=0.7, */*;q=0.5"

	/** Retos Digest por servidor y zona, para no pedir dos veces cada lista. */
	private val retos = java.util.concurrent.ConcurrentHashMap<String, Reto>()

	/** Servidores que piden HTTP Basic: a esos se les manda la contraseña sin esperar a que la pidan otra vez. */
	private val basicas = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

	/** Con 429 o 503 no se pide nada a ese servidor hasta pasado Retry-After: (código, texto, hasta). */
	private val esperas = java.util.concurrent.ConcurrentHashMap<String, Triple<Int, String?, Long>>()

	/**
	 * Los esquemas de autenticación de las cabeceras WWW-Authenticate, sin
	 * dejarse engañar por lo que va entre comillas (un realm="Basic…").
	 */
	fun esquemas(cabeceras: List<String>): Set<String> = cabeceras.flatMap { c ->
		c.replace(Regex(""""(?:[^"\\]|\\.)*""""), "\"\"").split(',').mapNotNull { parte ->
			val ficha = parte.trim().substringBefore(' ')
			if (ficha.isBlank() || ficha.contains('=')) null else ficha.lowercase()
		}
	}.toSet()

	/**
	 * El reto Digest de una cabecera, aunque venga junto a otros esquemas
	 * («Basic realm=…, Digest realm=…»): desde «Digest» hasta el esquema
	 * siguiente, sin mirar dentro de las comillas.
	 */
	fun trozoDigest(cabecera: String): String? {
		// Las comillas se tapan sin cambiar las posiciones
		val tapada = Regex(""""(?:[^"\\]|\\.)*"""").replace(cabecera) { m -> "\"" + " ".repeat((m.value.length - 2).coerceAtLeast(0)) + "\"" }
		val esquemas = Regex("(?i)(?:^|,)\\s*([a-z][a-z0-9-]*)(?=\\s+[a-z0-9-]+=|\\s*(?:,|$))").findAll(tapada).toList()
		val i = esquemas.indexOfFirst { it.groupValues[1].equals("digest", true) }
		if (i < 0) return null
		val desde = esquemas[i].groups[1]!!.range.first
		val hasta = esquemas.getOrNull(i + 1)?.range?.first ?: cabecera.length
		return cabecera.substring(desde, hasta).trim().trimEnd(',')
	}

	/** El texto corto que manda el servidor (text/plain en UTF-8, hasta 500 caracteres); nunca una página HTML. */
	private fun textoDeError(c: HttpURLConnection): String? = runCatching {
		if (!c.contentType.orEmpty().lowercase().startsWith("text/plain")) return@runCatching null
		val bytes = c.errorStream?.use { e -> val b = ByteArray(2048); val n = e.read(b); b.copyOf(maxOf(n, 0)) } ?: return@runCatching null
		String(bytes, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() && it.length <= 500 && !it.startsWith("<") }
	}.getOrNull()

	/** Lo que no es una descarga no pasa de 20 MB (un feed más grande no es normal y podría tumbar la app). */
	private const val MAX_TEXTO = 20L * 1024 * 1024

	fun texto(url: String, sesion: Sesion?): Respuesta = abrir(url, sesion).let { (c, final) ->
		try {
			val bytes = c.inputStream.use { e ->
				val s = java.io.ByteArrayOutputStream()
				val b = ByteArray(16 * 1024)
				while (true) {
					val n = e.read(b)
					if (n < 0) break
					s.write(b, 0, n)
					if (s.size() > MAX_TEXTO) throw com.xebolax.lector.servidor.ClienteServidor.DemasiadoGrande()
				}
				s.toByteArray()
			}
			Respuesta(com.xebolax.lector.modelo.Textos.decodificar(bytes, "utf-8"), c.contentType.orEmpty(), final)
		} finally {
			c.disconnect()
		}
	}

	/**
	 * Descarga un archivo a destino. avance(bytes, total) se llama cada poco
	 * (total -1 si el servidor no lo dice). Cancelar la corrutina la para de verdad.
	 */
	suspend fun archivo(url: String, destino: File, sesion: Sesion?, avance: (Long, Long) -> Unit = { _, _ -> }): Archivo {
		val (c, final) = abrir(url, sesion)
		try {
			val total = c.contentLengthLong
			var hecho = 0L
			var ultimo = 0L
			c.inputStream.use { e ->
				destino.outputStream().use { s ->
					val bloque = ByteArray(256 * 1024)
					while (true) {
						kotlin.coroutines.coroutineContext.ensureActive()
						val n = e.read(bloque)
						if (n < 0) break
						s.write(bloque, 0, n)
						hecho += n
						val ahora = System.currentTimeMillis()
						if (ahora - ultimo > 700) {
							ultimo = ahora
							avance(hecho, total)
						}
					}
				}
			}
			return Archivo(c.contentType.orEmpty(), NombreDescarga.deCabecera(c.getHeaderField("Content-Disposition")), final)
		} finally {
			c.disconnect()
		}
	}

	private fun mismoServidor(aqui: URL, origen: URL): Boolean {
		if (!aqui.host.equals(origen.host, true)) return false
		// Nunca de https a http
		if (origen.protocol == "https" && aqui.protocol != "https") return false
		if (puerto(aqui) == puerto(origen)) return true
		// De http a https en el mismo servidor con los puertos de siempre (80 → 443): sí
		return origen.protocol == "http" && aqui.protocol == "https" && puerto(origen) == 80 && puerto(aqui) == 443
	}

	/** El catálogo pide mandar la contraseña sin cifrar a otro sitio: no se manda. */
	class Inseguro(val url: String) : Exception("inseguro")

	private fun puerto(u: URL) = if (u.port >= 0) u.port else u.defaultPort

	/** Abre la dirección (siguiendo redirecciones) y devuelve la conexión ya respondida con 2xx y la dirección final. */
	private fun abrir(url: String, sesion: Sesion?): Pair<HttpURLConnection, String> {
		var actual = url
		val origen = runCatching { URL(sesion?.origen ?: url) }.getOrElse { URL(url) }
		var digestProbado = false
		var basicaProbada = false
		var reintentos = 0
		var intentos = 0
		while (intentos++ < 10) {
			val aqui = URL(actual)
			// El servidor pidió esperar (429 o 503): nada hasta entonces
			esperas[clave(aqui)]?.let { (codigo, texto, hasta) ->
				if (System.currentTimeMillis() < hasta) throw ErrorHttp(codigo, actual, texto, hasta) else esperas.remove(clave(aqui))
			}
			val c = aqui.openConnection() as HttpURLConnection
			// 10 segundos para conectar y 30 para leer
			c.connectTimeout = 10_000
			c.readTimeout = 30_000
			c.instanceFollowRedirects = false
			c.setRequestProperty("User-Agent", AGENTE)
			c.setRequestProperty("Accept", ACEPTA)
			c.setRequestProperty("Accept-Language", java.util.Locale.getDefault().toLanguageTag() + ",en;q=0.5")
			val conDatos = sesion != null && !sesion.vacia && mismoServidor(aqui, origen)
			var basicaEnviada = false
			if (conDatos) {
				val s = sesion!!
				val reto = retos[clave(aqui)]
				when {
					s.token.isNotBlank() -> c.setRequestProperty("Authorization", "Bearer ${s.token}")
					reto != null -> c.setRequestProperty("Authorization", reto.cabecera("GET", rutaDe(aqui), s.usuario, s.clave))
					// Basic solo cuando el servidor la ha pedido (primero se pregunta sin datos: puede preferir Digest),
					// y sin cifrar solo si la persona lo ha aceptado. Usuario y contraseña en UTF-8
					// (sin cifrar y sin permiso, no se manda nada: si el servidor pide Basic, se pregunta antes)
					clave(aqui) in basicas && (aqui.protocol == "https" || s.sinCifrarPermitido) -> {
						c.setRequestProperty("Authorization", "Basic " + Base64.encodeToString("${s.usuario}:${s.clave}".toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
						basicaEnviada = true
					}
				}
			}
			val codigo = try {
				c.responseCode
			} catch (e: java.io.IOException) {
				// Conexión reutilizada que el servidor ya había cerrado (pasa con servidores caseros): otra vez (como mucho 3)
				c.disconnect()
				if (reintentos >= 3 || (e !is java.net.SocketException && e !is java.io.EOFException)) throw e
				reintentos++
				continue
			}
			if (codigo in 300..399) {
				val nueva = c.getHeaderField("Location") ?: run { c.disconnect(); throw ErrorHttp(codigo, actual) }
				actual = URL(aqui, nueva).toString()
				c.disconnect()
				continue
			}
			if (codigo == 401) {
				val retosCabecera = c.headerFields.entries.filter { it.key?.equals("WWW-Authenticate", true) == true }.flatMap { it.value }
				val ofrecidos = esquemas(retosCabecera)
				// Si ofrece Digest y Basic, se usa Digest (no manda la contraseña)
				val digest = if ("digest" in ofrecidos) retosCabecera.firstNotNullOfOrNull { trozoDigest(it) } else null
				val texto = textoDeError(c)
				// Digest: se responde al reto una vez con los datos (y se recuerda para las siguientes)
				if (conDatos && sesion!!.token.isBlank() && digest != null && !digestProbado) {
					Reto.leer(digest)?.let { retos[clave(aqui)] = it }
					digestProbado = true
					c.disconnect()
					continue
				}
				// El documento de autenticación: en la respuesta o anunciado en la cabecera Link
				val documento = runCatching {
					if (Opds.esTipoAutenticacion(c.contentType.orEmpty())) {
						val t = (c.errorStream ?: c.inputStream).use { com.xebolax.lector.modelo.Textos.decodificar(it.readBytes(), "utf-8") }
						Opds.leerAutenticacion(t, actual)
					} else Opds.autenticacionEnCabecera(c.getHeaderField("Link"), actual)?.let { doc ->
						Opds.leerAutenticacion(texto(doc, null).texto, doc)
					}
				}.getOrNull()
				c.disconnect()
				// Sin cifrar, la contraseña solo va si el servidor la pide con HTTP Basic (en la cabecera o en su documento de autenticación)
				val pideBasica = "basic" in ofrecidos || documento?.elegido()?.tipo == Opds.ENTRAR_BASICA
				if (conDatos && sesion!!.token.isBlank() && !basicaEnviada && !basicaProbada && digest == null && pideBasica) {
					// Antes de mandar la contraseña sin cifrar, se pregunta a la persona
					if (aqui.protocol != "https" && !sesion.sinCifrarPermitido) {
						basicas += clave(aqui)
						throw SinCifrar(actual)
					}
					basicas += clave(aqui)
					basicaProbada = true
					continue
				}
				retos.remove(clave(aqui))
				// Pide entrar otro servidor (al que redirigió el catálogo): a ese no se le mandan tus datos
				if (!conDatos && sesion != null && !sesion.vacia) throw ErrorHttp(401, actual, texto)
				throw NecesitaEntrar(documento, conDatos, actual, texto)
			}
			if (codigo !in 200..299) {
				val texto = textoDeError(c)
				var hasta = 0L
				if (codigo == 429 || codigo == 503) {
					hasta = System.currentTimeMillis() + com.xebolax.lector.servidor.Interprete.esperaDe(c.getHeaderField("Retry-After"), System.currentTimeMillis())
					esperas[clave(aqui)] = Triple(codigo, texto, hasta)
				}
				c.disconnect()
				throw ErrorHttp(codigo, actual, texto, hasta)
			}
			return c to actual
		}
		throw ErrorHttp(310, actual)
	}

	private fun clave(u: URL) = u.protocol + "://" + u.host.lowercase() + ":" + puerto(u)

	private fun rutaDe(u: URL): String = (u.path.ifBlank { "/" }) + (u.query?.let { "?$it" } ?: "")

	/**
	 * OAuth con contraseña (Authentication for OPDS 3.4.6): se piden un token con
	 * usuario y contraseña y se guarda solo el token (la contraseña no se guarda).
	 */
	fun pedirToken(entrar: String, origen: String, usuario: String, clave: String): String {
		// La contraseña solo va cifrada, o sin cifrar solo al mismo servidor del catálogo
		val destino = URL(entrar)
		if (destino.protocol != "https" && !runCatching { mismoServidor(destino, URL(origen)) }.getOrDefault(false)) throw Inseguro(entrar)
		val c = destino.openConnection() as HttpURLConnection
		try {
			c.connectTimeout = 20_000
			c.readTimeout = 30_000
			c.requestMethod = "POST"
			c.doOutput = true
			c.setRequestProperty("User-Agent", AGENTE)
			c.setRequestProperty("Accept", "application/json")
			c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
			fun cod(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
			val cuerpo = "grant_type=password&username=${cod(usuario)}&password=${cod(clave)}&client_id=${cod(Opds.CLIENTE_OAUTH)}"
			c.outputStream.use { it.write(cuerpo.toByteArray()) }
			val codigo = c.responseCode
			if (codigo == 400 || codigo == 401) throw NecesitaEntrar(null, true, entrar)
			if (codigo !in 200..299) throw ErrorHttp(codigo, entrar)
			val t = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
			val token = org.json.JSONObject(t).optString("access_token")
			if (token.isBlank()) throw NecesitaEntrar(null, true, entrar)
			return token
		} finally {
			c.disconnect()
		}
	}

	/** Dirección para entrar por la web con OAuth implícito (con la vuelta a la app). */
	fun direccionOauth(entrar: String, idDocumento: String): String {
		fun cod(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
		val sep = if (entrar.contains('?')) "&" else "?"
		return entrar + sep + "response_type=token&client_id=" + cod(Opds.CLIENTE_OAUTH) + "&redirect_uri=" + cod(Opds.VUELTA_OAUTH) +
			"&state=" + cod(idDocumento)
	}

	/** Reto HTTP Digest (RFC 7616), con MD5 o SHA-256 y qop=auth. */
	class Reto(private val zona: String, private val nonce: String, private val qop: String, private val opaco: String?, private val algoritmo: String) {
		private var cuenta = 0

		companion object {
			fun leer(cabecera: String): Reto? {
				val p = Regex("""(\w+)\s*=\s*(?:"([^"]*)"|([^,\s]*))""").findAll(cabecera.substringAfter(' '))
					.associate { it.groupValues[1].lowercase() to (it.groupValues[2].ifEmpty { it.groupValues[3] }) }
				val nonce = p["nonce"] ?: return null
				return Reto(p["realm"].orEmpty(), nonce, p["qop"].orEmpty(), p["opaque"], p["algorithm"].orEmpty().ifBlank { "MD5" })
			}
		}

		private fun h(s: String): String {
			val nombre = if (algoritmo.uppercase().startsWith("SHA-256")) "SHA-256" else "MD5"
			return MessageDigest.getInstance(nombre).digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
		}

		@Synchronized
		fun cabecera(metodo: String, uri: String, usuario: String, clave: String): String {
			cuenta++
			val nc = "%08x".format(cuenta)
			val cnonce = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
			var ha1 = h("$usuario:$zona:$clave")
			if (algoritmo.uppercase().endsWith("-SESS")) ha1 = h("$ha1:$nonce:$cnonce")
			val ha2 = h("$metodo:$uri")
			val conQop = qop.split(',').map { it.trim() }.contains("auth")
			val respuesta = if (conQop) h("$ha1:$nonce:$nc:$cnonce:auth:$ha2") else h("$ha1:$nonce:$ha2")
			return buildString {
				append("Digest username=\"").append(usuario.replace("\"", "\\\"")).append("\", realm=\"").append(zona)
				append("\", nonce=\"").append(nonce).append("\", uri=\"").append(uri).append("\", algorithm=").append(algoritmo)
				append(", response=\"").append(respuesta).append('"')
				if (conQop) append(", qop=auth, nc=").append(nc).append(", cnonce=\"").append(cnonce).append('"')
				opaco?.let { append(", opaque=\"").append(it).append('"') }
			}
		}
	}
}
