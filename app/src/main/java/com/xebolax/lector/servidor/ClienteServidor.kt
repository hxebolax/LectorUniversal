package com.xebolax.lector.servidor

import android.content.Context
import com.xebolax.lector.BuildConfig
import com.xebolax.lector.datos.Llavero
import com.xebolax.lector.datos.Secretos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Conexión con un servidor de biblioteca (la API /api/1 de la guía de
 * clientes): entrar con correo y contraseña, la sesión con códigos (de uso y
 * de renovación), las peticiones y las descargas. Lo que se hace con cada
 * respuesta lo decide Interprete; aquí solo se conecta.
 *
 * - La contraseña no se guarda: tras entrar se guardan los dos códigos,
 *   cifrados con el llavero de Android.
 * - Renovar es de uno en uno: si varias peticiones lo necesitan a la vez, una
 *   renueva y las demás esperan al par nuevo, que se guarda antes de usarlo.
 * - Con 429 o 503 no se pide nada a ese servidor hasta pasado Retry-After.
 * - 10 s para conectar y 30 para leer; nunca más de 20 MB de una respuesta
 *   que no sea una descarga.
 * - En el registro no se escriben ni la contraseña ni los códigos.
 */
class ClienteServidor(
	/** La dirección que escribió la persona: las rutas se resuelven contra ella. */
	val base: String,
	private val almacen: Almacen,
	/** El reloj (ms), inyectado para las pruebas. */
	private val ahora: () -> Long = System::currentTimeMillis,
) {

	class Codigos(val uso: String, val renovacion: String)

	/** Dónde se guardan los códigos de este servidor. */
	interface Almacen {
		fun leer(): Codigos?
		fun guardar(codigos: Codigos?)
	}

	/** La respuesta no fue «bien»: la decisión del intérprete. */
	class ErrorServidor(val decision: Interprete.Decision) : Exception(decision.javaClass.simpleName)

	class Descargado(val tipo: String, val nombre: String?)

	/** Una respuesta (que no es una descarga) de más de 20 MB: no se lee. */
	class DemasiadoGrande : IOException("20 MB")

	companion object {
		const val MAX_RESPUESTA = 20L * 1024 * 1024
		private const val CONECTAR = 10_000
		private const val LEER = 30_000

		/** Esperas por servidor tras un 429 o un 503: (hasta cuándo, qué se dijo). */
		private val bloqueos = ConcurrentHashMap<String, Interprete.Decision>()

		/** Un candado de renovación por servidor (de uno en uno). */
		private val candados = ConcurrentHashMap<String, Mutex>()

		val agente = "LectorUniversal/${BuildConfig.VERSION_NAME} (Android)"

		/**
		 * ¿Hay un servidor de biblioteca en esa dirección? Se pregunta sin mandar
		 * ningún dato: sin código, la API responde 401 en JSON con una acción.
		 */
		fun esServidor(base: String): Boolean = runCatching {
			val c = URL(URL(base), RutasApi.PRESENTACION).openConnection() as HttpURLConnection
			try {
				c.connectTimeout = CONECTAR
				c.readTimeout = LEER
				c.instanceFollowRedirects = false
				c.setRequestProperty("User-Agent", agente)
				c.setRequestProperty("Accept", "application/json")
				val estado = c.responseCode
				val cuerpo = (c.errorStream ?: runCatching { c.inputStream }.getOrNull())?.use { leerHasta(it, 64 * 1024) }
				val json = Interprete.json(c.contentType.orEmpty().lowercase(), cuerpo)
				estado == 401 && json != null && json.has("accion")
			} finally {
				c.disconnect()
			}
		}.getOrDefault(false)

		private fun leerHasta(e: java.io.InputStream, max: Long): ByteArray {
			val s = ByteArrayOutputStream()
			val b = ByteArray(16 * 1024)
			while (true) {
				val n = e.read(b)
				if (n < 0) break
				s.write(b, 0, n)
				if (s.size() > max) throw DemasiadoGrande()
			}
			return s.toByteArray()
		}
	}

	private fun claveServidor(u: URL) = "${u.protocol}://${u.host.lowercase()}:${if (u.port >= 0) u.port else u.defaultPort}"

	private val servidor: String = runCatching { claveServidor(URL(base)) }.getOrDefault(base)

	fun url(ruta: String): String = URL(URL(base), ruta).toString()

	/** ¿La dirección va sin cifrar? (antes de mandar la contraseña hay que preguntar) */
	val sinCifrar: Boolean get() = base.trim().startsWith("http://", true)

	val conSesion: Boolean get() = almacen.leer() != null

	private class Bruta(val estado: Int, val cabeceras: Map<String, String>, val cuerpo: ByteArray?)

	/** Si el servidor pidió esperar (429 o 503), no se le pide nada hasta entonces. */
	private fun comprobarEspera() {
		val d = bloqueos[servidor] ?: return
		val hasta = when (d) {
			is Interprete.Decision.Esperar -> d.hasta
			is Interprete.Decision.Mantenimiento -> d.hasta
			else -> 0L
		}
		if (ahora() < hasta) throw ErrorServidor(d) else bloqueos.remove(servidor)
	}

	private fun recordarEspera(d: Interprete.Decision) {
		if (d is Interprete.Decision.Esperar || d is Interprete.Decision.Mantenimiento) bloqueos[servidor] = d
	}

	private fun abrir(metodo: String, ruta: String, cuerpo: JSONObject?, codigo: String?): HttpURLConnection {
		val destino = URL(url(ruta))
		val c = destino.openConnection() as HttpURLConnection
		c.connectTimeout = CONECTAR
		c.readTimeout = LEER
		c.instanceFollowRedirects = false
		c.requestMethod = metodo
		c.setRequestProperty("User-Agent", agente)
		c.setRequestProperty("Accept", "application/json")
		// El código de uso solo va a este servidor (nunca a otro al que apunte una ruta)
		if (codigo != null && claveServidor(destino) == servidor) c.setRequestProperty("Authorization", "Bearer $codigo")
		if (cuerpo != null) {
			c.doOutput = true
			c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
			c.outputStream.use { it.write(cuerpo.toString().toByteArray(Charsets.UTF_8)) }
		}
		return c
	}

	private fun cabeceras(c: HttpURLConnection): Map<String, String> =
		c.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.joinToString(", ") }

	/** Una petición tal cual (sin renovar), con el cuerpo leído (como mucho 20 MB). */
	private suspend fun bruta(metodo: String, ruta: String, cuerpo: JSONObject?, codigo: String?): Bruta = withContext(Dispatchers.IO) {
		comprobarEspera()
		val c = abrir(metodo, ruta, cuerpo, codigo)
		try {
			val estado = c.responseCode
			val flujo = if (estado >= 400) c.errorStream else runCatching { c.inputStream }.getOrNull()
			Bruta(estado, cabeceras(c), flujo?.use { leerHasta(it, MAX_RESPUESTA) })
		} finally {
			c.disconnect()
		}
	}

	private fun decidir(b: Bruta): Interprete.Decision = Interprete.decidir(b.estado, b.cabeceras, b.cuerpo, ahora()).also { recordarEspera(it) }

	private fun guardarCodigos(json: JSONObject?): Codigos {
		val uso = json?.optString("codigo_de_uso").orEmpty()
		val renovacion = json?.optString("codigo_de_renovacion").orEmpty()
		if (uso.isBlank() || renovacion.isBlank()) throw ErrorServidor(Interprete.Decision.Fallo(200, null))
		return Codigos(uso, renovacion).also { almacen.guardar(it) }
	}

	/**
	 * Entrar con correo y contraseña. Si los datos no valen, no se reintenta
	 * (cada intento cuenta como fallido en el servidor). La contraseña no se
	 * guarda: solo los códigos que devuelve.
	 */
	suspend fun entrar(correo: String, password: String, dispositivo: String): JSONObject? {
		val cuerpo = JSONObject().put("correo", correo).put("password", password).put("dispositivo", dispositivo.take(60))
		val r = bruta("POST", RutasApi.ENTRAR, cuerpo, null)
		return when (val d = decidir(r)) {
			is Interprete.Decision.Bien -> {
				guardarCodigos(d.json)
				d.json
			}
			else -> throw ErrorServidor(d)
		}
	}

	/**
	 * Renueva los códigos, de uno en uno: si otra petición ya los renovó
	 * mientras se esperaba, no se hace nada. Si se corta la red, se repite una
	 * vez con el mismo código (el servidor da otro par si el perdido no se usó).
	 */
	private suspend fun renovar(usado: String) = candados.getOrPut(servidor) { Mutex() }.withLock {
		val actuales = almacen.leer() ?: throw ErrorServidor(Interprete.Decision.Entrar(null))
		if (actuales.uso != usado) return@withLock
		// Sin cancelar a medias: si el servidor ya dio el par nuevo, se guarda aunque se cierre la pantalla
		// (si no, se quedaría guardado el gastado y la siguiente renovación parecería una copia)
		withContext(NonCancellable) { renovarYa(actuales) }
	}

	private suspend fun renovarYa(actuales: Codigos) {
		var intentos = 0
		while (true) {
			val r = try {
				bruta("POST", RutasApi.RENOVAR, JSONObject().put("codigo_de_renovacion", actuales.renovacion), null)
			} catch (e: IOException) {
				if (intentos++ >= 1) throw e
				continue
			}
			when (val d = decidir(r)) {
				// El par nuevo se guarda antes de usarlo
				is Interprete.Decision.Bien -> {
					guardarCodigos(d.json)
					return
				}
				is Interprete.Decision.Entrar -> {
					almacen.guardar(null)
					throw ErrorServidor(d)
				}
				else -> throw ErrorServidor(d)
			}
		}
	}

	/**
	 * Una petición con la sesión. Con 401 «renovar», renueva sin decir nada y
	 * repite una vez. Con «entrar», se olvidan los códigos (hay que volver a
	 * entrar). Devuelve el JSON de la respuesta (null si no trae).
	 */
	suspend fun pedir(metodo: String, ruta: String, cuerpo: JSONObject? = null): JSONObject? {
		var renovado = false
		while (true) {
			val codigos = almacen.leer() ?: throw ErrorServidor(Interprete.Decision.Entrar(null))
			val d = decidir(bruta(metodo, ruta, cuerpo, codigos.uso))
			when {
				d is Interprete.Decision.Bien -> return d.json
				d is Interprete.Decision.Renovar && !renovado -> {
					renovar(codigos.uso)
					renovado = true
				}
				// Salió con el código de antes y otra petición ya renovó: se repite con el nuevo (una vez)
				d is Interprete.Decision.Entrar && !renovado && almacen.leer()?.uso.let { it != null && it != codigos.uso } -> renovado = true
				d is Interprete.Decision.Entrar || d is Interprete.Decision.Renovar -> {
					// Solo se olvida la sesión si el servidor lo dice y es la de ahora (no una vieja ya renovada)
					if ((d !is Interprete.Decision.Entrar || d.conAccion) && almacen.leer()?.uso == codigos.uso) almacen.guardar(null)
					throw ErrorServidor(if (d is Interprete.Decision.Entrar) d else Interprete.Decision.Entrar(null))
				}
				else -> throw ErrorServidor(d)
			}
		}
	}

	/** Salir: el servidor olvida este dispositivo y aquí se borran los códigos (aunque falle la red). */
	suspend fun salir() {
		try {
			// Con el código caducado, se renueva antes (si no, el servidor no olvidaría este móvil)
			if (almacen.leer() != null) pedir("POST", RutasApi.SALIR)
		} finally {
			almacen.guardar(null)
		}
	}

	/**
	 * Descarga a destino (por partes, sin el límite de 20 MB), con el código de
	 * uso. avance(bytes, total) cada poco (total -1 si no se sabe). Los errores
	 * llegan en JSON y los decide el intérprete.
	 */
	suspend fun descargar(ruta: String, destino: File, avance: (Long, Long) -> Unit = { _, _ -> }): Descargado = withContext(Dispatchers.IO) {
		var renovado = false
		while (true) {
			comprobarEspera()
			val codigos = almacen.leer() ?: throw ErrorServidor(Interprete.Decision.Entrar(null))
			val c = abrir("GET", ruta, null, codigos.uso)
			c.setRequestProperty("Accept", "*/*")
			try {
				val estado = c.responseCode
				if (estado !in 200..299) {
					val d = decidir(Bruta(estado, cabeceras(c), c.errorStream?.use { leerHasta(it, 1024 * 1024) }))
					if (d is Interprete.Decision.Renovar && !renovado) {
						renovar(codigos.uso)
						renovado = true
						continue
					}
					if (d is Interprete.Decision.Entrar && !renovado && almacen.leer()?.uso.let { it != null && it != codigos.uso }) {
						renovado = true
						continue
					}
					if (d is Interprete.Decision.Entrar && d.conAccion && almacen.leer()?.uso == codigos.uso) almacen.guardar(null)
					throw ErrorServidor(d)
				}
				val total = c.contentLengthLong
				var hecho = 0L
				var ultimo = 0L
				c.inputStream.use { e ->
					destino.outputStream().use { s ->
						val b = ByteArray(256 * 1024)
						while (true) {
							ensureActive()
							val n = e.read(b)
							if (n < 0) break
							s.write(b, 0, n)
							hecho += n
							if (ahora() - ultimo > 700) {
								ultimo = ahora()
								avance(hecho, total)
							}
						}
					}
				}
				return@withContext Descargado(c.contentType.orEmpty(), com.xebolax.lector.catalogo.NombreDescarga.deCabecera(c.getHeaderField("Content-Disposition")))
			} finally {
				c.disconnect()
			}
		}
		@Suppress("UNREACHABLE_CODE")
		throw IllegalStateException()
	}
}

/**
 * Los códigos de un servidor, cifrados con el llavero de Android, en su propio
 * archivo (codigos_servidor.xml), que no va en ninguna copia de seguridad: un
 * par restaurado estaría gastado y el servidor lo tomaría por una copia. Se
 * escriben los dos a la vez y en el acto (commit), antes de usarlos.
 */
class AlmacenCodigos(c: Context, private val url: String) : ClienteServidor.Almacen {

	companion object {
		const val ARCHIVO = "codigos_servidor"
		/** En memoria (descifrar con el llavero cada vez es lento): url -> códigos (o null si no hay sesión). */
		private val memoria = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<ClienteServidor.Codigos>>()
	}

	private val prefs = c.applicationContext.getSharedPreferences(ARCHIVO, Context.MODE_PRIVATE)

	override fun leer(): ClienteServidor.Codigos? = synchronized(memoria) {
		memoria[url]?.let { return it.orElse(null) }
		val uso = prefs.getString("$url#uso", null)?.let { Llavero.descifrar(it) }
		val renovacion = prefs.getString("$url#renovacion", null)?.let { Llavero.descifrar(it) }
		val r = if (uso.isNullOrBlank() || renovacion.isNullOrBlank()) null else ClienteServidor.Codigos(uso, renovacion)
		memoria[url] = java.util.Optional.ofNullable(r)
		return r
	}

	override fun guardar(codigos: ClienteServidor.Codigos?) = synchronized(memoria) {
		val e = prefs.edit()
		if (codigos == null) e.remove("$url#uso").remove("$url#renovacion")
		else e.putString("$url#uso", Llavero.cifrar(codigos.uso)).putString("$url#renovacion", Llavero.cifrar(codigos.renovacion))
		e.commit()
		memoria[url] = java.util.Optional.ofNullable(codigos)
	}
}
