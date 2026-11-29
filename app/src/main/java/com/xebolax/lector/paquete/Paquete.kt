package com.xebolax.lector.paquete

import android.content.Context
import android.net.Uri
import com.xebolax.lector.BuildConfig
import com.xebolax.lector.R
import com.xebolax.lector.biblioteca.Importador
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.datos.DescripcionImagen
import com.xebolax.lector.datos.Libro
import com.xebolax.lector.datos.Pronunciacion
import com.xebolax.lector.formatos.ExcepcionClave
import com.xebolax.lector.formatos.Fuente
import com.xebolax.lector.lectura.Abiertos
import com.xebolax.lector.lectura.ImagenLibro
import com.xebolax.lector.modelo.Contenido
import com.xebolax.lector.modelo.Documento
import com.xebolax.lector.modelo.Posicion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/**
 * Paquetes .vupaq: un libro con todo lo que se ha hecho en él (por dónde se
 * iba, marcadores, notas, pasajes resaltados con sus etiquetas, descripciones
 * de imágenes hechas con IA y pronunciación), en un solo archivo que se lleva
 * entre esta app y el Visor Universal de Windows (desde su versión 1.4.0).
 *
 * Es un ZIP como un EPUB: «mimetype» el primero y sin comprimir, el manifiesto
 * «paquete.json», el documento tal cual en «documento/» y cada dato en su JSON
 * de «datos/». La especificación está en adjuntos/FORMATO_PAQUETE_VUPAQ.md del
 * Visor Universal; aquí se siguen sus mismas reglas de mezcla: nada se pierde
 * y importar dos veces no duplica nada.
 */
object Paquete {

	const val FORMATO = "vupaq"
	const val VERSION = 1
	const val EXTENSION = ".vupaq"
	const val MIME = "application/vnd.xebolax.vupaq+zip"
	const val APLICACION = "Lector Universal"

	/** Lo que puede traer un paquete, en el orden en que se ofrece. */
	enum class Parte(val clave: String, val archivo: String?, val nombre: Int) {
		DOCUMENTO("documento", null, R.string.paq_parte_documento),
		LECTURA("lectura", "datos/lectura.json", R.string.paq_parte_lectura),
		ANOTACIONES("anotaciones", "datos/anotaciones.json", R.string.paq_parte_anotaciones),
		DESCRIPCIONES("descripciones", "datos/descripciones.json", R.string.paq_parte_descripciones),
		PRONUNCIACION("pronunciacion", "datos/pronunciacion.json", R.string.paq_parte_pronunciacion),
		CORRECCIONES("correcciones", "datos/correcciones.json", R.string.paq_parte_correcciones),
	}

	/** Error con un mensaje para el usuario (en lenguaje llano y diciendo qué hacer). */
	class ErrorPaquete(mensaje: String) : Exception(mensaje)

	/** El paquete no trae el documento y el libro no está en la biblioteca: hay que elegirlo. */
	class FaltaLibro(val nombre: String) : Exception(nombre)

	/** Lo que se ha metido o sacado de un paquete, para contarlo. */
	class Resumen {
		var libro = -1L
		var marcadores = 0
		var notas = 0
		var resaltados = 0
		var descripciones = 0
		var reglas = 0
		var correcciones = 0
		var aproximadas = 0
		var posicion = false

		fun frase(c: Context): String {
			val r = c.resources
			val partes = listOfNotNull(
				r.getQuantityString(R.plurals.paq_marcadores, marcadores, marcadores).takeIf { marcadores > 0 },
				r.getQuantityString(R.plurals.paq_notas, notas, notas).takeIf { notas > 0 },
				r.getQuantityString(R.plurals.paq_resaltados, resaltados, resaltados).takeIf { resaltados > 0 },
				r.getQuantityString(R.plurals.paq_descripciones, descripciones, descripciones).takeIf { descripciones > 0 },
				r.getQuantityString(R.plurals.paq_reglas, reglas, reglas).takeIf { reglas > 0 },
				c.getString(R.string.paq_con_correcciones).takeIf { correcciones > 0 },
			)
			var texto = if (partes.isEmpty()) c.getString(R.string.paq_ningun_dato) else partes.joinToString(", ")
			if (aproximadas > 0) texto += ". " + r.getQuantityString(R.plurals.paq_aproximadas, aproximadas, aproximadas)
			return texto
		}
	}

	/** El manifiesto (paquete.json) ya comprobado. */
	class Manifiesto(val json: JSONObject) {
		private val doc = json.optJSONObject("documento") ?: JSONObject()
		private val creado = json.optJSONObject("creado_por") ?: JSONObject()
		val aplicacion: String = creado.optString("aplicacion")
		val versionApp: String = creado.optString("version")
		val plataforma: String = creado.optString("plataforma")
		val fecha: String = json.optString("fecha")
		val nombre: String = doc.optString("nombre")
		val titulo: String = doc.optString("titulo")
		val autor: String = doc.optString("autor")
		val carpeta: Boolean = doc.optBoolean("carpeta") || doc.optString("archivo").endsWith("/")
		val archivo: String = doc.optString("archivo")
		val tamano: Long = doc.optLong("tamano", -1)
		val sha256: String = doc.optString("sha256").lowercase(Locale.ROOT)
		val huellaTexto: String = json.optJSONObject("texto")?.optString("huella_texto").orEmpty()
		val ficha: JSONObject = json.optJSONObject("ficha") ?: JSONObject()
		val partes: Map<String, String> = json.optJSONObject("partes")?.let { p -> p.keys().asSequence().associateWith { p.optString(it) } }.orEmpty()

		fun tiene(parte: Parte) = partes[parte.clave]?.isNotBlank() == true
		fun ruta(parte: Parte): String = partes[parte.clave]?.takeIf { it.isNotBlank() } ?: parte.archivo.orEmpty()
	}

	/** Un paquete abierto: la copia local del ZIP y su manifiesto. */
	class Abierto(val archivo: File, val manifiesto: Manifiesto) : AutoCloseable {
		val zip = ZipFile(archivo)

		/** Las partes que trae de verdad (dichas en el manifiesto y presentes en el ZIP). */
		val partes: List<Parte> = Parte.entries.filter { p ->
			manifiesto.tiene(p) && when (p) {
				Parte.DOCUMENTO -> if (manifiesto.carpeta) zip.entries().asSequence().any { it.name.startsWith(manifiesto.archivo) } else zip.getEntry(manifiesto.archivo) != null
				else -> zip.getEntry(manifiesto.ruta(p)) != null
			}
		}

		fun json(parte: Parte): JSONObject? = runCatching {
			val entrada = zip.getEntry(manifiesto.ruta(parte)) ?: return null
			JSONObject(zip.getInputStream(entrada).use { it.readBytes() }.toString(Charsets.UTF_8).removePrefix("\uFEFF"))
		}.getOrNull()

		override fun close() = runCatching { zip.close() }.let { }
	}

	// --- Reconocerlo ---------------------------------------------------------------------------

	/** ¿Es un paquete? Por el contenido, no por el nombre: la primera entrada es «mimetype» con el tipo de los paquetes. */
	fun esPaquete(c: Context, uri: Uri): Boolean = runCatching {
		c.contentResolver.openInputStream(uri)?.use { e -> esPaquete(e) } ?: false
	}.getOrDefault(false)

	fun esPaquete(e: InputStream): Boolean {
		val zip = ZipInputStream(e)
		val primera = zip.nextEntry ?: return false
		if (primera.name != "mimetype") return false
		val bytes = ByteArray(64)
		var n = 0
		while (n < bytes.size) {
			val leidos = zip.read(bytes, n, bytes.size - n)
			if (leidos < 0) break
			n += leidos
		}
		return String(bytes, 0, n, Charsets.US_ASCII).trim() == MIME
	}

	/** ¿Lo dice el nombre o el tipo? (para decidir rápido sin abrir el archivo). */
	fun pareceNombre(nombre: String?, tipo: String?) = tipo == MIME || nombre?.lowercase(Locale.ROOT)?.endsWith(EXTENSION) == true

	/** Copia el paquete a la caché (un content:// no siempre deja leerlo a saltos) y lee su manifiesto. */
	suspend fun abrir(c: Context, uri: Uri): Abierto = withContext(Dispatchers.IO) {
		val carpeta = File(c.cacheDir, "paquetes").apply { mkdirs() }
		// Los que quedaran de otras veces (de hace más de un día: uno más reciente puede estar abierto en otra pantalla)
		val ayer = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
		carpeta.listFiles()?.filter { it.name.startsWith("entrada_") && it.lastModified() < ayer }?.forEach { it.delete() }
		val local = File(carpeta, "entrada_${System.currentTimeMillis()}.vupaq")
		try {
			val flujo = c.contentResolver.openInputStream(uri) ?: throw ErrorPaquete(c.getString(R.string.paq_no_se_lee))
			flujo.use { e -> local.outputStream().use { s -> copiar(e, s) } }
		} catch (e: ErrorPaquete) {
			throw e
		} catch (e: kotlinx.coroutines.CancellationException) {
			local.delete()
			throw e
		} catch (e: Exception) {
			local.delete()
			throw ErrorPaquete(c.getString(R.string.paq_no_se_lee))
		}
		val manifiesto = leerManifiesto(c, local)
		Abierto(local, manifiesto)
	}

	fun leerManifiesto(c: Context, archivo: File): Manifiesto {
		val json = try {
			ZipFile(archivo).use { z ->
				val entrada = z.getEntry("paquete.json") ?: throw ErrorPaquete(c.getString(R.string.paq_no_es_paquete))
				JSONObject(z.getInputStream(entrada).use { it.readBytes() }.toString(Charsets.UTF_8).removePrefix("\uFEFF"))
			}
		} catch (e: ErrorPaquete) {
			throw e
		} catch (e: Exception) {
			throw ErrorPaquete(c.getString(R.string.paq_danado))
		}
		if (json.optString("formato") != FORMATO) throw ErrorPaquete(c.getString(R.string.paq_no_es_paquete))
		if (json.optInt("version", 0) > VERSION) throw ErrorPaquete(c.getString(R.string.paq_version_nueva, json.opt("version").toString()))
		return Manifiesto(json)
	}

	/** El resumen del paquete para la pantalla de importar: un dato por línea. */
	fun descripcion(c: Context, a: Abierto): String {
		val m = a.manifiesto
		val lineas = mutableListOf<String>()
		lineas += c.getString(R.string.paq_dato_titulo, m.titulo.ifBlank { m.nombre })
		if (m.autor.isNotBlank()) lineas += c.getString(R.string.paq_dato_autor, m.autor)
		if (m.nombre.isNotBlank()) lineas += c.getString(R.string.paq_dato_archivo, m.nombre)
		val plataforma = when (m.plataforma) {
			"windows" -> "Windows"
			"android" -> "Android"
			else -> m.plataforma
		}
		lineas += c.getString(R.string.paq_dato_hecho, listOf(m.aplicacion, m.versionApp).filter { it.isNotBlank() }.joinToString(" "), plataforma)
		if (m.fecha.isNotBlank()) lineas += c.getString(R.string.paq_dato_fecha, fechaLegible(m.fecha))
		if (Parte.DOCUMENTO !in a.partes) lineas += c.getString(R.string.paq_sin_documento)
		return lineas.joinToString("\n")
	}

	private fun fechaLegible(iso: String): String = runCatching {
		val d = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.ROOT).parse(iso.replace(Regex("([+-]\\d\\d):(\\d\\d)$"), "$1$2"))!!
		java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.LONG, java.text.DateFormat.SHORT).format(d)
	}.getOrDefault(iso)

	/** Cuántas cosas trae cada parte, para el texto de su casilla. */
	fun recuento(c: Context, a: Abierto, parte: Parte): String? {
		val r = c.resources
		return when (parte) {
			Parte.LECTURA -> a.json(parte)?.optDouble("progreso", Double.NaN)?.takeIf { !it.isNaN() }?.let { c.getString(R.string.paq_por_ciento, Math.round(it).toInt()) }
			Parte.ANOTACIONES -> a.json(parte)?.optJSONArray("anotaciones")?.let { l ->
				val tipos = (0 until l.length()).mapNotNull { l.optJSONObject(it)?.optString("tipo") }
				val m = tipos.count { it != "nota" && it != "resaltado" }
				val n = tipos.count { it == "nota" }
				val s = tipos.count { it == "resaltado" }
				listOf(
					r.getQuantityString(R.plurals.paq_marcadores, m, m), r.getQuantityString(R.plurals.paq_notas, n, n),
					r.getQuantityString(R.plurals.paq_resaltados, s, s),
				).joinToString(", ")
			}
			Parte.DESCRIPCIONES -> a.json(parte)?.optJSONArray("imagenes")?.length()?.let { r.getQuantityString(R.plurals.paq_descripciones, it, it) }
			Parte.PRONUNCIACION -> a.json(parte)?.optJSONArray("reglas")?.length()?.let { r.getQuantityString(R.plurals.paq_reglas, it, it) }
			else -> null
		}
	}

	// --- Importar ------------------------------------------------------------------------------

	/**
	 * Vuelca el paquete en la biblioteca. Si el libro ya está (misma huella), se
	 * usa ese; si no, se saca del paquete; si el paquete no lo trae, hay que
	 * elegirlo (FaltaLibro) y se vuelve a llamar con libroElegido.
	 */
	suspend fun importar(
		c: Context, a: Abierto, partes: Set<Parte>, llevarPosicion: Boolean, libroElegido: Long? = null, avance: (String) -> Unit = {},
	): Resumen = withContext(Dispatchers.IO) {
		val db = BaseDatos.obtener(c)
		val m = a.manifiesto
		val resumen = Resumen()
		avance(c.getString(R.string.paq_buscando_libro))
		var libro = libroElegido?.let { db.libro(it) } ?: buscarLibro(c, m)
		if (libro == null) {
			if (Parte.DOCUMENTO in partes && Parte.DOCUMENTO in a.partes) {
				avance(c.getString(R.string.paq_copiando_documento))
				libro = extraerDocumento(c, a)
			} else throw FaltaLibro(m.nombre.ifBlank { m.titulo })
		}
		resumen.libro = libro.id
		if (m.sha256.isNotBlank() && !m.carpeta && db.huella(libro.id).isBlank() && libroElegido == null) db.guardarHuella(libro.id, m.sha256)

		// El libro convertido con nuestro propio lector: en él se buscan las anclas
		avance(c.getString(R.string.paq_convirtiendo))
		val contenido = try {
			val tarea = coroutineContext[kotlinx.coroutines.Job]
			Abiertos.abrir(c, db.libro(libro.id) ?: libro, Abiertos.opciones(c), cancelado = { tarea?.isActive == false })
		} catch (e: ExcepcionClave) {
			throw ErrorPaquete(c.getString(R.string.paq_protegido))
		} catch (e: kotlinx.coroutines.CancellationException) {
			throw e
		} catch (e: Exception) {
			throw ErrorPaquete(c.getString(R.string.paq_no_se_abre_libro, e.message.orEmpty()))
		}
		val documento = (contenido as? Contenido.Texto)?.documento
		val ref = documento?.let { Anclas.Texto(it) }
		val misma = ref != null && m.aplicacion == APLICACION && m.huellaTexto.isNotBlank() && m.huellaTexto == ref.huella

		if (Parte.LECTURA in partes && Parte.LECTURA in a.partes) a.json(Parte.LECTURA)?.let { lectura ->
			val posicion = lectura.optJSONObject("posicion")
			if (posicion != null && llevarPosicion && ref != null && documento != null && documento.bloques.isNotEmpty()) {
				val e = Anclas.encontrar(ref, ancla(posicion), misma)
				val (bloque, caracter) = ref.posicionInicio(e.inicio)
				db.guardarPosicion(libro.id, Posicion.texto(bloque, caracter), documento.porcentaje(bloque, caracter))
				resumen.posicion = true
			}
			lectura.optJSONObject("lectura")?.optDouble("segundos", 0.0)?.let { db.ponerSegundosSiNoHay(libro.id, it.toLong()) }
		}

		if (Parte.ANOTACIONES in partes && Parte.ANOTACIONES in a.partes && ref != null && documento != null && documento.bloques.isNotEmpty()) {
			a.json(Parte.ANOTACIONES)?.optJSONArray("anotaciones")?.let { lista ->
				importarAnotaciones(c, db, libro.id, documento, ref, lista, misma, resumen, avance)
			}
		}

		if (Parte.PRONUNCIACION in partes && Parte.PRONUNCIACION in a.partes) a.json(Parte.PRONUNCIACION)?.optJSONArray("reglas")?.let { reglas ->
			val propias = db.pronunciaciones(libro.id).filter { it.libro == libro.id }
			val vistas = propias.map { (if (it.regex) desescapar(it.buscar) ?: it.buscar else it.buscar) to it.reemplazar }.toMutableSet()
			for (i in 0 until reglas.length()) {
				val r = reglas.optJSONObject(i) ?: continue
				val buscar = r.optString("buscar")
				if (buscar.isBlank()) continue
				val decir = r.optString("decir")
				if (!vistas.add(buscar to decir)) continue
				val regex = r.optBoolean("regex", false)
				val palabra = r.optBoolean("palabra", true)
				// Aquí, una regla normal es siempre de palabra completa; la que no lo es va como expresión literal
				db.guardarPronunciacion(Pronunciacion(
					id = 0,
					buscar = if (regex || palabra) buscar else Regex.escape(buscar),
					reemplazar = decir,
					regex = regex || !palabra,
					mayusculas = r.optBoolean("mayusculas", false),
					activo = true,
					libro = libro.id,
				))
				resumen.reglas++
			}
		}

		if (Parte.DESCRIPCIONES in partes && Parte.DESCRIPCIONES in a.partes) a.json(Parte.DESCRIPCIONES)?.optJSONArray("imagenes")?.let { imagenes ->
			importarDescripciones(c, db, db.libro(libro.id) ?: libro, documento, imagenes, resumen, avance)
		}

		if (Parte.CORRECCIONES in partes && Parte.CORRECCIONES in a.partes && db.correcciones(libro.id).isBlank()) {
			a.zip.getEntry(m.ruta(Parte.CORRECCIONES))?.let { e ->
				val texto = a.zip.getInputStream(e).use { it.readBytes() }.toString(Charsets.UTF_8)
				if (texto.isNotBlank()) {
					db.guardarCorrecciones(libro.id, texto)
					resumen.correcciones = 1
				}
			}
		}

		// La colección del libro (si aún no estaba en ninguna)
		m.ficha.optString("coleccion").takeIf { it.isNotBlank() }?.let { nombre ->
			if (db.coleccionesDe(libro.id).isEmpty()) db.ponerEnColeccion(libro.id, db.crearColeccion(nombre), true)
		}
		db.avisarCambios()
		resumen
	}

	/** El libro de la biblioteca con la misma huella (calcula la de los que miden igual y aún no la tienen). */
	private suspend fun buscarLibro(c: Context, m: Manifiesto): Libro? {
		val db = BaseDatos.obtener(c)
		if (m.sha256.isBlank()) return db.porNombre(m.nombre).singleOrNull()
		val (exacto, porTamano) = db.candidatosPorHuella(m.sha256, m.tamano)
		if (exacto != null) return exacto
		for (l in porTamano) {
			coroutineContext.ensureActive()
			val huella = runCatching { Fuente(c, Uri.parse(l.uri), l.nombre).abrir().use { huellaDe(it) } }.getOrNull() ?: continue
			db.guardarHuella(l.id, huella)
			if (huella == m.sha256) return db.libro(l.id)
		}
		return null
	}

	private fun nombreSeguro(nombre: String): String =
		nombre.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1f]"), "_").trim(' ', '.').ifBlank { "documento" }

	/** Saca el documento a la biblioteca de la app (sin pisar otro distinto con el mismo nombre) y lo da de alta. */
	private suspend fun extraerDocumento(c: Context, a: Abierto): Libro {
		val m = a.manifiesto
		val db = BaseDatos.obtener(c)
		val carpeta = File(c.filesDir, "biblioteca").apply { mkdirs() }
		val nombre = nombreSeguro(m.nombre.ifBlank { m.archivo.trimEnd('/').substringAfterLast('/') })
		if (m.carpeta) {
			// Libro DAISY: el árbol entero, sin dejar que un nombre con «..» se salga de su carpeta
			val destino = libre(carpeta, nombre) { false }
			val raiz = destino.canonicalPath + File.separator
			for (e in a.zip.entries().asSequence()) {
				coroutineContext.ensureActive()
				if (e.isDirectory || !e.name.startsWith(m.archivo)) continue
				val salida = File(destino, e.name.substring(m.archivo.length))
				if (!salida.canonicalPath.startsWith(raiz)) continue
				salida.parentFile?.mkdirs()
				a.zip.getInputStream(e).use { ent -> salida.outputStream().use { copiar(ent, it) } }
			}
			val id = Importador.anadirLocal(c, Uri.fromFile(destino), nombre)
			return db.libro(id) ?: throw ErrorPaquete(c.getString(R.string.paq_danado))
		}
		val entrada = a.zip.getEntry(m.archivo) ?: throw ErrorPaquete(c.getString(R.string.paq_danado))
		val destino = libre(carpeta, nombre) { f -> m.sha256.isNotBlank() && f.length() == entrada.size && f.inputStream().use { huellaDe(it) } == m.sha256 }
		if (!destino.exists()) {
			val temporal = File(carpeta, destino.name + ".parte")
			try {
				val huella = a.zip.getInputStream(entrada).use { e -> temporal.outputStream().use { s -> copiarConHuella(e, s) } }
				if (m.sha256.isNotBlank() && huella != m.sha256) throw ErrorPaquete(c.getString(R.string.paq_documento_danado))
				if (!temporal.renameTo(destino)) throw ErrorPaquete(c.getString(R.string.error_guardar_archivo))
			} finally {
				temporal.delete()
			}
		}
		val uri = Uri.fromFile(destino)
		val id = db.libroPorUri(uri.toString())?.id ?: Importador.anadirLocal(c, uri, nombre)
		if (m.sha256.isNotBlank()) db.guardarHuella(id, m.sha256)
		return db.libro(id) ?: throw ErrorPaquete(c.getString(R.string.paq_danado))
	}

	/** «nombre.epub», o «nombre (2).epub»… si ya hay otro distinto (si es el mismo, ese). */
	private fun libre(carpeta: File, nombre: String, esElMismo: (File) -> Boolean): File {
		val primero = File(carpeta, nombre)
		if (!primero.exists() || (primero.isFile && esElMismo(primero))) return primero
		val base = nombre.substringBeforeLast('.', nombre)
		val ext = nombre.substringAfterLast('.', "").let { if (it.isEmpty() || it == nombre) "" else ".$it" }
		for (n in 2 until 1000) {
			val f = File(carpeta, "$base ($n)$ext")
			if (!f.exists() || (f.isFile && esElMismo(f))) return f
		}
		return File(carpeta, "${System.currentTimeMillis()}_$nombre")
	}

	/** Lee un ancla del JSON del paquete. */
	fun ancla(j: JSONObject): Anclas.Ancla {
		val visor = j.optJSONObject("visor")
		val lector = j.optJSONObject("lector")
		val seccion = j.optJSONObject("seccion")
		val cita = j.optJSONObject("cita")
		return Anclas.Ancla(
			porcentaje = j.optDouble("porcentaje", 0.0).takeIf { !it.isNaN() } ?: 0.0,
			visorInicio = visor?.optInt("inicio"),
			visorFin = visor?.optInt("fin"),
			lector = lector?.let {
				val bloque = it.optInt("bloque")
				val caracter = it.optInt("caracter")
				Anclas.Lector(bloque, caracter, it.optInt("bloque_fin", bloque), it.optInt("caracter_fin", caracter))
			},
			seccionRuta = seccion?.optString("ruta").orEmpty(),
			seccionTitulo = seccion?.optString("titulo").orEmpty(),
			exacto = cita?.optString("exacto").orEmpty(),
			antes = cita?.optString("antes").orEmpty(),
			despues = cita?.optString("despues").orEmpty(),
		)
	}

	private fun etiquetasDe(j: JSONObject): List<String> =
		j.optJSONArray("etiquetas")?.let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() } }.orEmpty()

	private suspend fun importarAnotaciones(
		c: Context, db: BaseDatos, libro: Long, doc: Documento, ref: Anclas.Texto, lista: JSONArray, misma: Boolean, resumen: Resumen, avance: (String) -> Unit,
	) {
		val marcadores = db.marcadores(libro).map { it.posicion.toString() to it.nota }.toMutableSet()
		val subrayados = db.subrayados(libro).map { listOf(it.bloque, it.inicio, it.fin) to it.nota }.toMutableSet()
		val total = lista.length()
		var ultimoAviso = 0L
		for (i in 0 until total) {
			coroutineContext.ensureActive()
			val ahora = System.currentTimeMillis()
			if (ahora - ultimoAviso > 1500) {
				ultimoAviso = ahora
				avance(c.getString(R.string.paq_colocando, i + 1, total))
			}
			val j = lista.optJSONObject(i) ?: continue
			val anclaJson = j.optJSONObject("ancla") ?: continue
			val a = ancla(anclaJson)
			val tipo = j.optString("tipo", "marcador")
			val nota = j.optString("nota")
			val etiquetas = etiquetasDe(j)
			val e = Anclas.encontrar(ref, a, misma)
			val aproximada = e.como == Anclas.Como.PORCENTAJE || (e.como == Anclas.Como.CONTEXTO && tipo == "resaltado")
			if (tipo == "resaltado") {
				val (bIni, cIni) = ref.posicionInicio(e.inicio)
				var (bFin, cFin) = if (e.fin > e.inicio) ref.posicion(e.fin) else bIni to cIni
				if (bFin < bIni || (bFin == bIni && cFin < cIni)) {
					bFin = bIni
					cFin = cIni
				}
				// Encontrado solo por el contexto o el porcentaje: tanto como el texto que se resaltó, sin salir del párrafo
				if (bFin == bIni && cFin <= cIni) {
					val textoB = doc.bloques[bIni].texto
					cFin = (cIni + a.exacto.length.coerceAtLeast(1)).coerceAtMost(textoB.length)
					// Sin partir un emoji
					if (cFin in 1 until textoB.length && Character.isLowSurrogate(textoB[cFin])) cFin++
				}
				var trozos = (bIni..bFin).mapNotNull { b ->
					val largo = doc.bloques[b].texto.length
					val ini = if (b == bIni) cIni else 0
					val fin = if (b == bFin) cFin else largo
					if (fin > ini) Triple(b, ini, fin) else null
				}
				// Nunca se descarta una anotación: como poco, el párrafo en el que cae
				if (trozos.isEmpty()) {
					val largo = doc.bloques[bIni].texto.length
					trozos = if (largo > 0) listOf(Triple(bIni, 0, largo)) else emptyList()
				}
				if (trozos.isEmpty()) {
					val posicion = Posicion.texto(bIni, 0)
					if (marcadores.add(posicion.toString() to nota)) {
						db.anadirMarcador(libro, posicion, j.optString("fragmento"), nota, a.seccionTitulo, etiquetas, avisando = false)
						resumen.resaltados++
						resumen.aproximadas++
					}
					continue
				}
				val primero = trozos.first()
				if (!subrayados.add(listOf(primero.first, primero.second, primero.third) to nota)) continue
				var grupo = 0L
				for ((k, t) in trozos.withIndex()) {
					val texto = doc.bloques[t.first].texto.substring(t.second, t.third)
					val id = db.anadirSubrayado(libro, t.first, t.second, t.third, texto, etiquetas.firstOrNull().orEmpty(), nota, etiquetas.drop(1), grupo, avisando = false)
					if (k == 0 && trozos.size > 1) {
						grupo = id
						db.ponerGrupoSubrayado(id, id)
					}
				}
				resumen.resaltados++
			} else {
				val (bloque, caracter) = ref.posicionInicio(e.inicio)
				val posicion = Posicion.texto(bloque, caracter)
				if (!marcadores.add(posicion.toString() to nota)) continue
				val extracto = j.optString("fragmento").ifBlank { doc.bloques[bloque].texto.substring(caracter.coerceAtMost(doc.bloques[bloque].texto.length)).take(200) }
				val lugar = a.seccionTitulo.ifBlank { doc.capituloDe(bloque)?.titulo.orEmpty() }
				db.anadirMarcador(libro, posicion, extracto, nota, lugar, etiquetas, avisando = false)
				if (tipo == "nota" || nota.isNotBlank()) resumen.notas++ else resumen.marcadores++
			}
			if (aproximada) resumen.aproximadas++
		}
	}

	private suspend fun importarDescripciones(c: Context, db: BaseDatos, libro: Libro, doc: Documento?, imagenes: JSONArray, resumen: Resumen, avance: (String) -> Unit) {
		avance(c.getString(R.string.paq_guardando_descripciones, imagenes.length()))
		// Las imágenes de nuestro documento, con su ruta normalizada (§ 3.1)
		val propias = doc?.imagenes?.values?.distinct()?.associateBy { Anclas.normalizarRuta(it) }.orEmpty()
		// Por si la ruta no coincide (libro reempaquetado): sus huellas, solo si hacen falta
		val porHuella by lazy {
			propias.values.filter { esDelLibro(it) }.mapNotNull { r ->
				runCatching { ImagenLibro.leer(c, Uri.parse(libro.uri), libro.nombre, r) }.getOrNull()?.let { Anclas.sha256(it) to r }
			}.toMap()
		}
		for (i in 0 until imagenes.length()) {
			coroutineContext.ensureActive()
			val j = imagenes.optJSONObject(i) ?: continue
			val original = j.optString("referencia").takeIf { it.isNotBlank() } ?: continue
			val d = j.optJSONObject("descripcion") ?: continue
			val texto = d.optString("texto").trim()
			if (texto.isEmpty()) continue
			val sha = j.optString("sha256").lowercase(Locale.ROOT)
			val referencia = propias[Anclas.normalizarRuta(original)]
				?: sha.takeIf { it.isNotBlank() && propias.isNotEmpty() && Anclas.normalizarRuta(original) !in propias }?.let { porHuella[it] }
				?: Anclas.normalizarRuta(original)
			val nueva = DescripcionImagen(
				libro = libro.id, referencia = referencia, texto = texto,
				prompt = d.optString("prompt"), modelo = d.optString("modelo"), fecha = d.optString("fecha"), sha256 = sha,
				datos = d.optString("datos"), datosTitulo = d.optString("datos_titulo"), datosUnidades = d.optString("datos_unidades"),
				datosNota = d.optString("datos_nota"), datosFiabilidad = d.optString("datos_fiabilidad"), datosPorQue = d.optString("datos_por_que"),
			)
			// Solo sustituye a la de aquí si es más reciente
			val vieja = db.descripcion(libro.id, referencia)
			if (vieja != null && vieja.fecha >= nueva.fecha) continue
			db.guardarDescripcion(nueva, avisando = false)
			resumen.descripciones++
		}
	}

	/** ¿La imagen está dentro del archivo del libro? (las de la web no se descargan para calcular su huella) */
	private fun esDelLibro(referencia: String) = !referencia.startsWith("http://") && !referencia.startsWith("https://") && !referencia.startsWith("data:")

	/** Si la regla es una expresión que solo escapa un texto literal, ese texto (para comparar con las del paquete). */
	private fun desescapar(patron: String): String? =
		if (patron.startsWith("\\Q") && patron.endsWith("\\E") && !patron.substring(2, patron.length - 2).contains("\\E")) patron.substring(2, patron.length - 2) else null

	// --- Exportar ------------------------------------------------------------------------------

	/** Recuentos para las casillas de la ventana de exportar. */
	class Contenidos(val marcadores: Int, val notas: Int, val resaltados: Int, val descripciones: Int, val reglas: Int, val correcciones: Boolean, val progreso: Int)

	fun contenidos(c: Context, libro: Libro): Contenidos {
		val db = BaseDatos.obtener(c)
		val marcadores = db.marcadores(libro.id).filter { !it.posicion.audio }
		val grupos = db.subrayados(libro.id).distinctBy { if (it.grupo > 0) -it.grupo else it.id }
		return Contenidos(
			marcadores.count { it.nota.isBlank() }, marcadores.count { it.nota.isNotBlank() }, grupos.size,
			db.descripciones(libro.id).size, db.pronunciaciones(libro.id).count { it.libro == libro.id },
			db.correcciones(libro.id).isNotBlank(), Math.round(libro.progreso).toInt(),
		)
	}

	/** Crea el paquete en un archivo de la caché (para guardarlo donde se elija o compartirlo). */
	suspend fun exportar(c: Context, idLibro: Long, partes: Set<Parte>, avance: (String) -> Unit = {}): Pair<File, Resumen> = withContext(Dispatchers.IO) {
		val db = BaseDatos.obtener(c)
		val libro = db.libro(idLibro) ?: throw ErrorPaquete(c.getString(R.string.paq_no_se_abre_libro, ""))
		val resumen = Resumen().apply { this.libro = idLibro }
		val fuente = Fuente(c, Uri.parse(libro.uri), libro.nombre)
		avance(c.getString(R.string.paq_convirtiendo))
		val contenido = try {
			val tarea = coroutineContext[kotlinx.coroutines.Job]
			Abiertos.abrir(c, libro, Abiertos.opciones(c), cancelado = { tarea?.isActive == false })
		} catch (e: kotlinx.coroutines.CancellationException) {
			throw e
		} catch (e: Exception) {
			throw ErrorPaquete(c.getString(R.string.paq_no_se_abre_libro, e.message.orEmpty()))
		}
		val documento = (contenido as? Contenido.Texto)?.documento
		val ref = documento?.let { Anclas.Texto(it) }
		// Los exportados van aparte: limpiar los viejos no toca un paquete que se está importando
		val carpeta = File(c.cacheDir, "paquetes/salida").apply { mkdirs() }
		carpeta.listFiles()?.forEach { it.delete() }
		val titulo = nombreSeguro(libro.tituloVisible).let { t -> if (t.codePointCount(0, t.length) > 80) t.substring(0, t.offsetByCodePoints(0, 80)) else t }
		val destino = File(carpeta, titulo + EXTENSION)
		val temporal = File(carpeta, destino.name + ".parte")

		val docJson = JSONObject()
			.put("nombre", fuente.nombre)
			.put("tipo", if (fuente.esCarpeta) "carpeta" else fuente.extension)
			.put("carpeta", fuente.esCarpeta)
			.put("titulo", documento?.titulo?.ifBlank { null } ?: libro.tituloVisible)
			.put("autor", documento?.autor?.ifBlank { null } ?: libro.autor)
			.put("idioma", documento?.idioma?.ifBlank { null } ?: libro.idioma)
		val manifiesto = JSONObject()
			.put("formato", FORMATO)
			.put("version", VERSION)
			.put("creado_por", JSONObject().put("aplicacion", APLICACION).put("version", BuildConfig.VERSION_NAME).put("plataforma", "android"))
			.put("fecha", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.ROOT).format(Date()))
			.put("documento", docJson)
		if (ref != null) manifiesto.put("texto", JSONObject().put("caracteres", ref.longitud).put("huella_texto", ref.huella))
		val ficha = JSONObject()
		listOf("titulo" to docJson.optString("titulo"), "autor" to docJson.optString("autor"), "idioma" to docJson.optString("idioma"))
			.filter { it.second.isNotBlank() }.forEach { ficha.put(it.first, it.second) }
		db.nombresColecciones(libro.id).firstOrNull()?.let { ficha.put("coleccion", it) }
		manifiesto.put("ficha", ficha)
		val partesJson = JSONObject()

		try {
			ZipOutputStream(temporal.outputStream().buffered()).use { zip ->
				// Como en el EPUB: el primero y sin comprimir, para reconocerlo por sus primeros bytes
				val mime = MIME.toByteArray(Charsets.US_ASCII)
				zip.putNextEntry(ZipEntry("mimetype").apply {
					method = ZipEntry.STORED
					size = mime.size.toLong()
					compressedSize = mime.size.toLong()
					crc = CRC32().apply { update(mime) }.value
				})
				zip.write(mime)
				zip.closeEntry()

				if (Parte.DOCUMENTO in partes) {
					avance(c.getString(R.string.paq_copiando_documento))
					if (fuente.esCarpeta) {
						if (fuente.uri.scheme == "file") {
							val raiz = File(fuente.uri.path!!)
							for (f in raiz.walkTopDown().filter { it.isFile }) {
								coroutineContext.ensureActive()
								zip.putNextEntry(ZipEntry("documento/${raiz.name}/" + f.relativeTo(raiz).invariantSeparatorsPath))
								f.inputStream().use { copiar(it, zip) }
								zip.closeEntry()
							}
							docJson.put("archivo", "documento/${raiz.name}/")
							partesJson.put("documento", "documento/${raiz.name}/")
						}
					} else {
						zip.putNextEntry(ZipEntry("documento/" + fuente.nombre))
						val huella = fuente.abrir().use { copiarConHuella(it, zip) }
						zip.closeEntry()
						docJson.put("archivo", "documento/" + fuente.nombre).put("tamano", fuente.tamano).put("sha256", huella)
						partesJson.put("documento", "documento/" + fuente.nombre)
						db.guardarHuella(libro.id, huella)
					}
				}
				if (!fuente.esCarpeta && !docJson.has("sha256")) {
					// Sin el documento se apuntan igual su tamaño y su huella: así el otro lado sabe si tiene el mismo libro
					val huella = db.huella(libro.id).ifBlank { fuente.abrir().use { huellaDe(it) }.also { db.guardarHuella(libro.id, it) } }
					docJson.put("tamano", fuente.tamano).put("sha256", huella)
				}

				fun json(parte: Parte, contenidoJson: JSONObject) {
					zip.putNextEntry(ZipEntry(parte.archivo!!))
					zip.write(contenidoJson.toString(1).toByteArray(Charsets.UTF_8))
					zip.closeEntry()
					partesJson.put(parte.clave, parte.archivo)
				}

				if (Parte.LECTURA in partes && ref != null) {
					val lectura = JSONObject()
					libro.posicion?.takeIf { !it.audio }?.let { p ->
						lectura.put("posicion", anclaJson(Anclas.crear(ref, ref.desplazamiento(p.bloque, p.caracter))))
					}
					lectura.put("progreso", Math.round(libro.progreso * 100.0) / 100.0)
					lectura.put("historial", JSONArray())
					lectura.put("indice_historial", 0)
					// Sin «segundos_ritmo» el Visor tomaría todo como muestra de ritmo con 0 caracteres
					lectura.put("lectura", JSONObject().put("segundos", libro.segundos.toDouble()).put("caracteres", 0).put("segundos_ritmo", 0))
					lectura.put("actualizado", libro.abierto / 1000.0)
					json(Parte.LECTURA, lectura)
				}

				if (Parte.ANOTACIONES in partes && ref != null) {
					avance(c.getString(R.string.paq_juntando_anotaciones))
					val lista = JSONArray()
					for (mk in db.marcadores(libro.id)) {
						if (mk.posicion.audio) continue
						val desde = ref.desplazamiento(mk.posicion.bloque, mk.posicion.caracter)
						val tipo = if (mk.nota.isNotBlank()) "nota" else "marcador"
						if (tipo == "nota") resumen.notas++ else resumen.marcadores++
						lista.put(JSONObject().put("tipo", tipo).put("nota", mk.nota).put("fragmento", mk.extracto)
							.put("etiquetas", JSONArray(mk.etiquetas)).put("ancla", anclaJson(Anclas.crear(ref, desde))))
					}
					// Un resaltado que cruza párrafos está en varios trozos con el mismo grupo: sale como uno solo
					for ((_, trozos) in db.subrayados(libro.id).groupBy { if (it.grupo > 0) -it.grupo else it.id }) {
						val ordenados = trozos.sortedWith(compareBy({ it.bloque }, { it.inicio }))
						val primero = ordenados.first()
						val ultimo = ordenados.last()
						val desde = ref.desplazamiento(primero.bloque, primero.inicio)
						val hasta = ref.desplazamiento(ultimo.bloque, ultimo.fin)
						resumen.resaltados++
						lista.put(JSONObject().put("tipo", "resaltado").put("nota", primero.nota)
							.put("fragmento", ordenados.joinToString(" ") { it.texto }.take(200))
							.put("etiquetas", JSONArray(primero.todasLasEtiquetas)).put("ancla", anclaJson(Anclas.crear(ref, desde, hasta))))
					}
					json(Parte.ANOTACIONES, JSONObject().put("anotaciones", lista))
				}

				if (Parte.DESCRIPCIONES in partes) {
					val descripciones = db.descripciones(libro.id)
					avance(c.getString(R.string.paq_juntando_descripciones, descripciones.size))
					// Dónde aparece cada imagen por primera vez
					val primera = HashMap<String, Int>()
					documento?.imagenes?.entries?.sortedBy { it.key }?.forEach { (b, r) -> primera.putIfAbsent(r, b) }
					val lista = JSONArray()
					for (d in descripciones.values) {
						coroutineContext.ensureActive()
						val o = JSONObject().put("referencia", d.referencia)
						val desc = JSONObject().put("texto", d.texto)
						listOf("prompt" to d.prompt, "modelo" to d.modelo, "fecha" to d.fecha, "datos" to d.datos, "datos_titulo" to d.datosTitulo,
							"datos_unidades" to d.datosUnidades, "datos_nota" to d.datosNota, "datos_fiabilidad" to d.datosFiabilidad, "datos_por_que" to d.datosPorQue,
						).filter { it.second.isNotBlank() }.forEach { desc.put(it.first, it.second) }
						o.put("descripcion", desc)
						(if (esDelLibro(d.referencia)) runCatching { ImagenLibro.leer(c, Uri.parse(libro.uri), libro.nombre, d.referencia) }.getOrNull() else null)?.let { bytes ->
							o.put("sha256", Anclas.sha256(bytes)).put("tamano", bytes.size)
						} ?: d.sha256.takeIf { it.isNotBlank() }?.let { o.put("sha256", it) }
						if (ref != null) primera[d.referencia]?.let { b -> o.put("ancla", anclaJson(Anclas.crear(ref, ref.desplazamiento(b, 0)))) }
						lista.put(o)
						resumen.descripciones++
					}
					json(Parte.DESCRIPCIONES, JSONObject().put("imagenes", lista))
				}

				if (Parte.PRONUNCIACION in partes) {
					val reglas = JSONArray()
					for (p in db.pronunciaciones(libro.id).filter { it.libro == libro.id }) {
						val literal = if (p.regex) desescapar(p.buscar) else p.buscar
						val o = JSONObject().put("buscar", literal ?: p.buscar).put("decir", p.reemplazar)
							.put("palabra", !p.regex).put("mayusculas", p.mayusculas)
						// Una expresión regular de verdad: el Visor no las tiene, pero así vuelve entera a esta app
						if (p.regex && literal == null) o.put("regex", true)
						reglas.put(o)
						resumen.reglas++
					}
					json(Parte.PRONUNCIACION, JSONObject().put("reglas", reglas))
				}

				// Las correcciones de estructura del Visor vuelven tal cual, para que no se pierdan en el viaje de vuelta
				if (Parte.CORRECCIONES in partes) db.correcciones(libro.id).takeIf { it.isNotBlank() }?.let { texto ->
					zip.putNextEntry(ZipEntry(Parte.CORRECCIONES.archivo!!))
					zip.write(texto.toByteArray(Charsets.UTF_8))
					zip.closeEntry()
					partesJson.put(Parte.CORRECCIONES.clave, Parte.CORRECCIONES.archivo)
					resumen.correcciones = 1
				}

				zip.putNextEntry(ZipEntry("LEEME.txt"))
				zip.write(c.getString(R.string.paq_leeme, docJson.optString("titulo"), fuente.nombre, manifiesto.optString("fecha")).toByteArray(Charsets.UTF_8))
				zip.closeEntry()
				manifiesto.put("partes", partesJson)
				zip.putNextEntry(ZipEntry("paquete.json"))
				zip.write(manifiesto.toString(1).toByteArray(Charsets.UTF_8))
				zip.closeEntry()
			}
			destino.delete()
			if (!temporal.renameTo(destino)) throw ErrorPaquete(c.getString(R.string.error_guardar_archivo))
		} catch (e: Exception) {
			temporal.delete()
			if (e is ErrorPaquete || e is kotlinx.coroutines.CancellationException) throw e
			throw ErrorPaquete(c.getString(R.string.paq_no_se_crea, e.message.orEmpty()))
		}
		destino to resumen
	}

	fun anclaJson(a: Anclas.Ancla): JSONObject {
		val o = JSONObject().put("porcentaje", a.porcentaje)
		a.lector?.let { l -> o.put("lector", JSONObject().put("bloque", l.bloque).put("caracter", l.caracter).put("bloque_fin", l.bloqueFin).put("caracter_fin", l.caracterFin)) }
		if (a.seccionRuta.isNotBlank()) o.put("seccion", JSONObject().put("ruta", a.seccionRuta).apply { if (a.seccionTitulo.isNotBlank()) put("titulo", a.seccionTitulo) })
		o.put("cita", JSONObject().put("exacto", a.exacto).put("antes", a.antes).put("despues", a.despues))
		return o
	}

	// --- Utilidades ----------------------------------------------------------------------------

	private fun copiar(e: InputStream, s: java.io.OutputStream) {
		val bloque = ByteArray(256 * 1024)
		while (true) {
			val n = e.read(bloque)
			if (n < 0) break
			s.write(bloque, 0, n)
		}
	}

	/** Copia y devuelve la huella SHA-256 de lo copiado. */
	private fun copiarConHuella(e: InputStream, s: java.io.OutputStream): String {
		val md = MessageDigest.getInstance("SHA-256")
		val bloque = ByteArray(256 * 1024)
		while (true) {
			val n = e.read(bloque)
			if (n < 0) break
			md.update(bloque, 0, n)
			s.write(bloque, 0, n)
		}
		return md.digest().joinToString("") { "%02x".format(it) }
	}

	fun huellaDe(e: InputStream): String {
		val md = MessageDigest.getInstance("SHA-256")
		val bloque = ByteArray(256 * 1024)
		while (true) {
			val n = e.read(bloque)
			if (n < 0) break
			md.update(bloque, 0, n)
		}
		return md.digest().joinToString("") { "%02x".format(it) }
	}
}
