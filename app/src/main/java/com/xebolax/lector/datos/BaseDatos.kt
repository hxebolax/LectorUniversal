package com.xebolax.lector.datos

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.xebolax.lector.modelo.Posicion
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Estado de lectura de un libro. */
object Estado {
	const val NUEVO = 0
	const val LEYENDO = 1
	const val TERMINADO = 2
	/** Lo quieres leer (aún sin empezar). */
	const val QUIERO_LEER = 3
	/** Lo dejaste sin terminar. */
	const val ABANDONADO = 4
}

data class Libro(
	val id: Long,
	val uri: String,
	val nombre: String,
	val titulo: String,
	val autor: String,
	val formato: String,
	val audio: Boolean,
	val tamano: Long,
	val carpeta: Long?,
	val anadido: Long,
	val abierto: Long,
	val posicion: Posicion?,
	val progreso: Double,
	val estado: Int,
	val favorito: Boolean,
	val idioma: String,
	val segundos: Long,
	/** Ajustes propios del libro (voz, velocidad...) en JSON. */
	val ajustes: String,
	/** Serie a la que pertenece y su número en ella (de los datos del libro o puesta a mano). */
	val serie: String = "",
	val numeroSerie: Double = 0.0,
	/** Tipo elegido a mano (TipoContenido); vacío = el que le toca por su formato. */
	val tipo: String = "",
	/** Está en Compartidos (llegó de otra app o de internet) y no en la biblioteca. */
	val compartido: Boolean = false,
	/** De dónde vino: la dirección de la página web o el texto compartido. */
	val origen: String = "",
) {
	val tituloVisible: String get() = titulo.ifBlank { nombre.substringBeforeLast('.') }
}

/** Carpeta de la biblioteca. tipo: si se creó en la pestaña de un tipo, solo se ve en ella (y en Todo). */
data class Carpeta(val id: Long, val nombre: String, val padre: Long?, val orden: Int, val tipo: String = "")

/**
 * Subrayado: un fragmento (de inicio a fin) de un párrafo, con su categoría.
 * etiquetas: las demás etiquetas (vienen de un paquete .vupaq; la primera es la categoría).
 * grupo: un pasaje resaltado que cruza párrafos se guarda en cada párrafo que toca, todos
 * con el id del primero (0 = suelto); al exportar un paquete sale como uno solo.
 */
data class Subrayado(
	val id: Long, val libro: Long, val bloque: Int, val inicio: Int, val fin: Int, val texto: String, val categoria: String, val creado: Long,
	val nota: String = "", val etiquetas: List<String> = emptyList(), val grupo: Long = 0,
) {
	/** Todas sus etiquetas, la categoría primero. */
	val todasLasEtiquetas: List<String> get() = (listOf(categoria) + etiquetas).filter { it.isNotBlank() }.distinct()
}

/** Descripción de una imagen del libro (hecha con IA aquí o en el Visor Universal de Windows). */
data class DescripcionImagen(
	val libro: Long,
	/** Ruta de la imagen dentro del libro («OEBPS/Images/mapa.jpg»), como Documento.imagenes. */
	val referencia: String,
	val texto: String,
	val prompt: String = "",
	val modelo: String = "",
	/** «AAAA-MM-DD HH:MM» (se comparan como texto para quedarse con la más reciente). */
	val fecha: String = "",
	val sha256: String = "",
	val datos: String = "",
	val datosTitulo: String = "",
	val datosUnidades: String = "",
	val datosNota: String = "",
	val datosFiabilidad: String = "",
	val datosPorQue: String = "",
)

/** Colección: un libro puede estar en varias (a diferencia de las carpetas). */
data class Coleccion(val id: Long, val nombre: String, val libros: Int)

data class Marcador(
	val id: Long,
	val libro: Long,
	val posicion: Posicion,
	val extracto: String,
	val nota: String,
	val creado: Long,
	/** Etiqueta del sitio (capítulo, página o tiempo). */
	val lugar: String,
	/** Etiquetas (vienen de un paquete .vupaq y vuelven a salir al exportarlo). */
	val etiquetas: List<String> = emptyList(),
)

data class Pronunciacion(
	val id: Long,
	val buscar: String,
	val reemplazar: String,
	val regex: Boolean,
	val mayusculas: Boolean,
	val activo: Boolean,
	/** null = para todos los libros. */
	val libro: Long?,
)

/** Orden de las listas de libros. */
enum class Orden(val sql: String) {
	RECIENTES("abierto DESC, anadido DESC"),
	TITULO("titulo COLLATE NOCASE, nombre COLLATE NOCASE"),
	AUTOR("autor COLLATE NOCASE, titulo COLLATE NOCASE"),
	ANADIDOS("anadido DESC"),
	PROGRESO("progreso DESC, abierto DESC"),
	FORMATO("formato, titulo COLLATE NOCASE"),
	TAMANO("tamano DESC"),
	/** El nombre del archivo tal cual, sin mirar los metadatos (título y autor de dentro). */
	ARCHIVO("nombre COLLATE NOCASE"),
}

/**
 * Orden natural para personas: «Capítulo 2» antes que «Capítulo 10», y sin
 * separar mayúsculas, minúsculas ni letras con tilde («Álvaro» junto a «Alba»).
 */
object OrdenNaturalTexto : Comparator<String> {
	override fun compare(a: String, b: String): Int = ClaveNatural(a).compareTo(ClaveNatural(b))
}

/**
 * La clave de orden natural de un texto, calculada una sola vez (con miles de
 * libros, trocear y cotejar en cada comparación era lento): trozos de cifras
 * (por su valor) y de letras (con la clave del cotejo, sin mirar mayúsculas ni tildes).
 */
class ClaveNatural(private val original: String) : Comparable<ClaveNatural> {
	private companion object {
		val TROZOS = Regex("\\d+|\\D+")
		val cotejo: java.text.Collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.SECONDARY }
	}

	/** Cada trozo: un String de cifras sin ceros delante, o la CollationKey de las letras. */
	private val trozos: List<Any> = TROZOS.findAll(original).map { m ->
		val t = m.value
		if (t[0].isDigit()) t.trimStart('0') else synchronized(cotejo) { cotejo.getCollationKey(t) }
	}.toList()

	override fun compareTo(other: ClaveNatural): Int {
		val x = trozos
		val y = other.trozos
		for (i in 0 until minOf(x.size, y.size)) {
			val p = x[i]
			val q = y[i]
			val r = when {
				p is String && q is String -> p.length.compareTo(q.length).takeIf { it != 0 } ?: p.compareTo(q)
				p is java.text.CollationKey && q is java.text.CollationKey -> p.compareTo(q)
				// Cifras antes que letras
				p is String -> -1
				else -> 1
			}
			if (r != 0) return r
		}
		return x.size.compareTo(y.size).takeIf { it != 0 } ?: original.compareTo(other.original)
	}
}

/**
 * Base de datos de la biblioteca: libros, carpetas (anidadas), marcadores y
 * notas, estadísticas de lectura y diccionario de pronunciación. Una sola
 * instancia para toda la app.
 */
class BaseDatos private constructor(contexto: Context) : SQLiteOpenHelper(contexto, "biblioteca.db", null, VERSION) {

	companion object {
		private const val VERSION = 4

		@Volatile
		private var instancia: BaseDatos? = null

		fun obtener(contexto: Context): BaseDatos =
			instancia ?: synchronized(this) { instancia ?: BaseDatos(contexto.applicationContext).also { instancia = it } }

		private val DIA = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
		fun hoy(): String = synchronized(DIA) { DIA.format(Date()) }
	}

	/** Se avisa a las pantallas abiertas cuando cambia la biblioteca. */
	fun interface Oyente {
		fun alCambiar()
	}

	private val oyentes = java.util.concurrent.CopyOnWriteArrayList<Oyente>()
	fun suscribir(o: Oyente) = oyentes.addIfAbsent(o)
	fun desuscribir(o: Oyente) = oyentes.remove(o)
	private fun avisar() = oyentes.forEach { runCatching { it.alCambiar() } }

	override fun onConfigure(db: SQLiteDatabase) {
		db.setForeignKeyConstraintsEnabled(true)
	}

	override fun onCreate(db: SQLiteDatabase) {
		db.execSQL(
			"""CREATE TABLE carpetas (
				id INTEGER PRIMARY KEY AUTOINCREMENT,
				nombre TEXT NOT NULL,
				padre INTEGER REFERENCES carpetas(id) ON DELETE CASCADE,
				orden INTEGER NOT NULL DEFAULT 0,
				creada INTEGER NOT NULL DEFAULT 0)"""
		)
		db.execSQL(
			"""CREATE TABLE libros (
				id INTEGER PRIMARY KEY AUTOINCREMENT,
				uri TEXT NOT NULL UNIQUE,
				nombre TEXT NOT NULL DEFAULT '',
				titulo TEXT NOT NULL DEFAULT '',
				autor TEXT NOT NULL DEFAULT '',
				formato TEXT NOT NULL DEFAULT '',
				audio INTEGER NOT NULL DEFAULT 0,
				tamano INTEGER NOT NULL DEFAULT 0,
				carpeta INTEGER REFERENCES carpetas(id) ON DELETE SET NULL,
				anadido INTEGER NOT NULL DEFAULT 0,
				abierto INTEGER NOT NULL DEFAULT 0,
				posicion TEXT,
				progreso REAL NOT NULL DEFAULT 0,
				estado INTEGER NOT NULL DEFAULT 0,
				favorito INTEGER NOT NULL DEFAULT 0,
				idioma TEXT NOT NULL DEFAULT '',
				segundos INTEGER NOT NULL DEFAULT 0,
				ajustes TEXT NOT NULL DEFAULT '')"""
		)
		db.execSQL("CREATE INDEX libros_carpeta ON libros(carpeta)")
		db.execSQL(
			"""CREATE TABLE marcadores (
				id INTEGER PRIMARY KEY AUTOINCREMENT,
				libro INTEGER NOT NULL REFERENCES libros(id) ON DELETE CASCADE,
				posicion TEXT NOT NULL,
				extracto TEXT NOT NULL DEFAULT '',
				nota TEXT NOT NULL DEFAULT '',
				lugar TEXT NOT NULL DEFAULT '',
				creado INTEGER NOT NULL DEFAULT 0)"""
		)
		db.execSQL("CREATE INDEX marcadores_libro ON marcadores(libro)")
		db.execSQL(
			"""CREATE TABLE estadisticas (
				dia TEXT NOT NULL,
				libro INTEGER NOT NULL REFERENCES libros(id) ON DELETE CASCADE,
				segundos INTEGER NOT NULL DEFAULT 0,
				caracteres INTEGER NOT NULL DEFAULT 0,
				PRIMARY KEY (dia, libro))"""
		)
		db.execSQL(
			"""CREATE TABLE pronunciacion (
				id INTEGER PRIMARY KEY AUTOINCREMENT,
				buscar TEXT NOT NULL,
				reemplazar TEXT NOT NULL DEFAULT '',
				regex INTEGER NOT NULL DEFAULT 0,
				mayusculas INTEGER NOT NULL DEFAULT 0,
				activo INTEGER NOT NULL DEFAULT 1,
				libro INTEGER REFERENCES libros(id) ON DELETE CASCADE)"""
		)
		crearSeriesYColecciones(db)
		crearTiposYCompartidos(db)
		crearPaquetes(db)
	}

	private fun tieneColumna(db: SQLiteDatabase, tabla: String, columna: String): Boolean =
		db.rawQuery("PRAGMA table_info($tabla)", null).use { c -> generateSequence { if (c.moveToNext()) c.getString(1) else null }.any { it == columna } }

	/** Versión 2: serie y número de cada libro, y colecciones (un libro puede estar en varias). */
	private fun crearSeriesYColecciones(db: SQLiteDatabase) {
		if (!tieneColumna(db, "libros", "serie")) db.execSQL("ALTER TABLE libros ADD COLUMN serie TEXT NOT NULL DEFAULT ''")
		if (!tieneColumna(db, "libros", "numero_serie")) db.execSQL("ALTER TABLE libros ADD COLUMN numero_serie REAL NOT NULL DEFAULT 0")
		db.execSQL("CREATE TABLE IF NOT EXISTS colecciones (id INTEGER PRIMARY KEY AUTOINCREMENT, nombre TEXT NOT NULL UNIQUE COLLATE NOCASE, orden INTEGER NOT NULL DEFAULT 0)")
		db.execSQL(
			"""CREATE TABLE IF NOT EXISTS subrayados (
				id INTEGER PRIMARY KEY AUTOINCREMENT,
				libro INTEGER NOT NULL REFERENCES libros(id) ON DELETE CASCADE,
				bloque INTEGER NOT NULL,
				inicio INTEGER NOT NULL,
				fin INTEGER NOT NULL,
				texto TEXT NOT NULL DEFAULT '',
				categoria TEXT NOT NULL DEFAULT '',
				creado INTEGER NOT NULL DEFAULT 0)"""
		)
		db.execSQL(
			"""CREATE TABLE IF NOT EXISTS libro_coleccion (
				libro INTEGER NOT NULL REFERENCES libros(id) ON DELETE CASCADE,
				coleccion INTEGER NOT NULL REFERENCES colecciones(id) ON DELETE CASCADE,
				PRIMARY KEY (libro, coleccion))"""
		)
	}

	/**
	 * Versión 3: el tipo de cada libro elegido a mano (libro, documento,
	 * audiolibro o página web), si está en Compartidos y de dónde vino.
	 */
	private fun crearTiposYCompartidos(db: SQLiteDatabase) {
		if (!tieneColumna(db, "libros", "tipo")) db.execSQL("ALTER TABLE libros ADD COLUMN tipo TEXT NOT NULL DEFAULT ''")
		if (!tieneColumna(db, "libros", "compartido")) db.execSQL("ALTER TABLE libros ADD COLUMN compartido INTEGER NOT NULL DEFAULT 0")
		if (!tieneColumna(db, "libros", "origen")) db.execSQL("ALTER TABLE libros ADD COLUMN origen TEXT NOT NULL DEFAULT ''")
		db.execSQL("CREATE INDEX IF NOT EXISTS libros_compartido ON libros(compartido)")
		if (!tieneColumna(db, "carpetas", "tipo")) db.execSQL("ALTER TABLE carpetas ADD COLUMN tipo TEXT NOT NULL DEFAULT ''")
	}

	/**
	 * Versión 4: paquetes .vupaq (los del Visor Universal de Windows). Descripciones
	 * de imágenes guardadas, huella de cada libro para reconocerlo, notas, etiquetas
	 * y grupo en los subrayados, etiquetas en los marcadores y las correcciones de
	 * estructura del Visor, que se guardan tal cual para devolverlas al exportar.
	 */
	private fun crearPaquetes(db: SQLiteDatabase) {
		db.execSQL(
			"""CREATE TABLE IF NOT EXISTS descripciones_imagen (
				id INTEGER PRIMARY KEY AUTOINCREMENT,
				libro INTEGER NOT NULL REFERENCES libros(id) ON DELETE CASCADE,
				referencia TEXT NOT NULL,
				sha256 TEXT,
				texto TEXT NOT NULL DEFAULT '',
				prompt TEXT NOT NULL DEFAULT '',
				modelo TEXT NOT NULL DEFAULT '',
				fecha TEXT NOT NULL DEFAULT '',
				datos TEXT NOT NULL DEFAULT '',
				datos_titulo TEXT NOT NULL DEFAULT '',
				datos_unidades TEXT NOT NULL DEFAULT '',
				datos_nota TEXT NOT NULL DEFAULT '',
				datos_fiabilidad TEXT NOT NULL DEFAULT '',
				datos_por_que TEXT NOT NULL DEFAULT '')"""
		)
		db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS descripciones_libro_referencia ON descripciones_imagen(libro, referencia)")
		if (!tieneColumna(db, "libros", "sha256")) db.execSQL("ALTER TABLE libros ADD COLUMN sha256 TEXT NOT NULL DEFAULT ''")
		if (!tieneColumna(db, "libros", "correcciones")) db.execSQL("ALTER TABLE libros ADD COLUMN correcciones TEXT NOT NULL DEFAULT ''")
		if (!tieneColumna(db, "subrayados", "nota")) db.execSQL("ALTER TABLE subrayados ADD COLUMN nota TEXT NOT NULL DEFAULT ''")
		if (!tieneColumna(db, "subrayados", "etiquetas")) db.execSQL("ALTER TABLE subrayados ADD COLUMN etiquetas TEXT NOT NULL DEFAULT ''")
		if (!tieneColumna(db, "subrayados", "grupo")) db.execSQL("ALTER TABLE subrayados ADD COLUMN grupo INTEGER NOT NULL DEFAULT 0")
		if (!tieneColumna(db, "marcadores", "etiquetas")) db.execSQL("ALTER TABLE marcadores ADD COLUMN etiquetas TEXT NOT NULL DEFAULT ''")
	}

	/** Si se instala una versión anterior de la app, la base de datos (más nueva) se deja como está, sin cerrar la app. */
	override fun onDowngrade(db: SQLiteDatabase, antes: Int, ahora: Int) = Unit

	override fun onUpgrade(db: SQLiteDatabase, anterior: Int, nueva: Int) {
		// Una migración por versión
		if (anterior < 2) crearSeriesYColecciones(db)
		if (anterior < 3) crearTiposYCompartidos(db)
		if (anterior < 4) crearPaquetes(db)
	}

	// --- Libros ------------------------------------------------------------------

	private fun Cursor.libro() = Libro(
		id = getLong(getColumnIndexOrThrow("id")),
		uri = getString(getColumnIndexOrThrow("uri")),
		nombre = getString(getColumnIndexOrThrow("nombre")),
		titulo = getString(getColumnIndexOrThrow("titulo")),
		autor = getString(getColumnIndexOrThrow("autor")),
		formato = getString(getColumnIndexOrThrow("formato")),
		audio = getInt(getColumnIndexOrThrow("audio")) != 0,
		tamano = getLong(getColumnIndexOrThrow("tamano")),
		carpeta = getColumnIndexOrThrow("carpeta").let { if (isNull(it)) null else getLong(it) },
		anadido = getLong(getColumnIndexOrThrow("anadido")),
		abierto = getLong(getColumnIndexOrThrow("abierto")),
		posicion = Posicion.leer(getString(getColumnIndexOrThrow("posicion"))),
		progreso = getDouble(getColumnIndexOrThrow("progreso")),
		estado = getInt(getColumnIndexOrThrow("estado")),
		favorito = getInt(getColumnIndexOrThrow("favorito")) != 0,
		idioma = getString(getColumnIndexOrThrow("idioma")),
		segundos = getLong(getColumnIndexOrThrow("segundos")),
		ajustes = getString(getColumnIndexOrThrow("ajustes")),
		serie = getString(getColumnIndexOrThrow("serie")),
		numeroSerie = getDouble(getColumnIndexOrThrow("numero_serie")),
		tipo = getString(getColumnIndexOrThrow("tipo")),
		compartido = getInt(getColumnIndexOrThrow("compartido")) != 0,
		origen = getString(getColumnIndexOrThrow("origen")),
	)

	/**
	 * Libros que cumplen la condición. compartidos: false = solo los de la
	 * biblioteca, true = solo los de Compartidos, null = todos.
	 */
	private fun libros(donde: String?, argumentos: Array<String>?, orden: String, limite: String? = null, compartidos: Boolean? = false): List<Libro> {
		val condicion = when (compartidos) {
			null -> donde
			else -> "compartido = ${if (compartidos) 1 else 0}" + (donde?.let { " AND ($it)" } ?: "")
		}
		val lista = readableDatabase.query("libros", null, condicion, argumentos, null, null, orden, limite).use { c ->
			val lista = ArrayList<Libro>(c.count)
			while (c.moveToNext()) lista += c.libro()
			lista
		}
		// Por título o por archivo, en orden natural (SQLite pondría «10» antes de «2» y «Á» detrás de «Z»)
		return when (orden) {
			Orden.TITULO.sql -> lista.map { it to ClaveNatural(it.tituloVisible) }.sortedBy { it.second }.map { it.first }
			Orden.ARCHIVO.sql -> lista.map { it to ClaveNatural(it.nombre) }.sortedBy { it.second }.map { it.first }
			Orden.AUTOR.sql -> lista.map { Triple(it, ClaveNatural(it.autor), ClaveNatural(it.tituloVisible)) }
				.sortedWith(compareBy({ it.second }, { it.third })).map { it.first }
			else -> lista
		}
	}

	fun libro(id: Long): Libro? = libros("id = ?", arrayOf(id.toString()), "id", compartidos = null).firstOrNull()

	fun libroPorUri(uri: String): Libro? = libros("uri = ?", arrayOf(uri), "id", compartidos = null).firstOrNull()

	/** Todos, también los de Compartidos (estadísticas). */
	fun todosConCompartidos(): List<Libro> = libros(null, null, "id", compartidos = null)

	fun todos(orden: Orden = Orden.TITULO): List<Libro> = libros(null, null, orden.sql)

	fun recientes(limite: Int = 50): List<Libro> = libros("abierto > 0", null, Orden.RECIENTES.sql, limite.toString())

	fun ultimoAbierto(): Libro? = recientes(1).firstOrNull()
	fun contarLibros(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM libros WHERE compartido = 0", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

	/** Libros de una carpeta (null = raíz de la biblioteca, sin carpeta). */
	fun deCarpeta(carpeta: Long?, orden: Orden = Orden.TITULO): List<Libro> =
		if (carpeta == null) libros("carpeta IS NULL", null, orden.sql)
		else libros("carpeta = ?", arrayOf(carpeta.toString()), orden.sql)

	fun favoritos(orden: Orden = Orden.TITULO): List<Libro> = libros("favorito = 1", null, orden.sql)

	fun porEstado(estado: Int, orden: Orden = Orden.TITULO): List<Libro> = libros("estado = ?", arrayOf(estado.toString()), orden.sql)

	fun buscarLibros(texto: String, orden: Orden = Orden.TITULO): List<Libro> {
		val patron = "%${texto.trim()}%"
		return libros("titulo LIKE ? OR autor LIKE ? OR nombre LIKE ?", arrayOf(patron, patron, patron), orden.sql)
	}

	/** Añade un libro (o devuelve el que ya había con esa dirección). */
	fun anadirLibro(uri: String, nombre: String, titulo: String, autor: String, formato: String, audio: Boolean, tamano: Long, carpeta: Long?): Long {
		libroPorUri(uri)?.let { return it.id }
		val v = ContentValues().apply {
			put("uri", uri)
			put("nombre", nombre)
			put("titulo", titulo)
			put("autor", autor)
			put("formato", formato)
			put("audio", if (audio) 1 else 0)
			put("tamano", tamano)
			if (carpeta != null) put("carpeta", carpeta) else putNull("carpeta")
			put("anadido", System.currentTimeMillis())
		}
		val id = writableDatabase.insert("libros", null, v)
		avisar()
		return id
	}

	private fun actualizar(id: Long, v: ContentValues, avisando: Boolean = true) {
		writableDatabase.update("libros", v, "id = ?", arrayOf(id.toString()))
		if (avisando) avisar()
	}

	/** Título, autor e idioma reales (al abrirlo por primera vez). */
	fun actualizarDatos(id: Long, titulo: String, autor: String, idioma: String, formato: String, audio: Boolean) =
		actualizar(id, ContentValues().apply {
			if (titulo.isNotBlank()) put("titulo", titulo)
			if (autor.isNotBlank()) put("autor", autor)
			put("idioma", idioma)
			put("formato", formato)
			put("audio", if (audio) 1 else 0)
		})

	/** Guarda la posición y el progreso; pasa a "leyendo" o "terminado" solo. */
	fun guardarPosicion(id: Long, posicion: Posicion, progreso: Double) {
		val libro = libro(id) ?: return
		val estado = when {
			progreso >= 99.5 -> Estado.TERMINADO
			libro.estado == Estado.TERMINADO && progreso >= 95 -> Estado.TERMINADO
			else -> Estado.LEYENDO
		}
		actualizar(id, ContentValues().apply {
			put("posicion", posicion.toString())
			put("progreso", progreso)
			put("estado", estado)
			put("abierto", System.currentTimeMillis())
		}, avisando = libro.estado != estado)
	}

	/** Posición que viene de otro dispositivo (más reciente que la de aquí). */
	fun aplicarSincronizacion(id: Long, posicion: Posicion, progreso: Double, estado: Int, cuando: Long) = actualizar(id, ContentValues().apply {
		put("posicion", posicion.toString())
		put("progreso", progreso)
		put("estado", estado)
		put("abierto", cuando)
	})

	/** Quita un libro de la lista Leyendo (conserva su posición). */
	fun quitarDeRecientes(id: Long) = actualizar(id, ContentValues().apply { put("abierto", 0) })

	/** Vacía la lista Leyendo (privacidad: no se ve qué se ha leído). */
	fun vaciarRecientes() {
		writableDatabase.update("libros", ContentValues().apply { put("abierto", 0) }, null, null)
		avisar()
	}

	fun marcarAbierto(id: Long) = actualizar(id, ContentValues().apply { put("abierto", System.currentTimeMillis()) })

	fun cambiarEstado(id: Long, estado: Int) = actualizar(id, ContentValues().apply {
		put("estado", estado)
		if (estado == Estado.NUEVO) {
			putNull("posicion")
			put("progreso", 0.0)
		}
		// Terminado ahora: el borrado automático de leídos cuenta desde aquí
		if (estado == Estado.TERMINADO) put("abierto", System.currentTimeMillis())
	})

	/** Marcar como no leído sin perder por dónde iba (Compartidos). */
	fun marcarNoLeido(id: Long) = actualizar(id, ContentValues().apply { put("estado", Estado.LEYENDO) })

	// --- Subrayados -------------------------------------------------------------------

	fun subrayados(libro: Long): List<Subrayado> = readableDatabase.rawQuery(
		"SELECT id, libro, bloque, inicio, fin, texto, categoria, creado, nota, etiquetas, grupo FROM subrayados WHERE libro = ? ORDER BY bloque, inicio", arrayOf(libro.toString()),
	).use { c ->
		generateSequence {
			if (c.moveToNext()) Subrayado(
				c.getLong(0), c.getLong(1), c.getInt(2), c.getInt(3), c.getInt(4), c.getString(5), c.getString(6), c.getLong(7),
				c.getString(8).orEmpty(), leerEtiquetas(c.getString(9)), c.getLong(10),
			) else null
		}.toList()
	}

	fun anadirSubrayado(
		libro: Long, bloque: Int, inicio: Int, fin: Int, texto: String, categoria: String,
		nota: String = "", etiquetas: List<String> = emptyList(), grupo: Long = 0, avisando: Boolean = true,
	): Long {
		val id = writableDatabase.insert("subrayados", null, ContentValues().apply {
			put("libro", libro)
			put("bloque", bloque)
			put("inicio", inicio)
			put("fin", fin)
			put("texto", texto)
			put("categoria", categoria)
			put("creado", System.currentTimeMillis())
			put("nota", nota)
			put("etiquetas", escribirEtiquetas(etiquetas))
			put("grupo", grupo)
		})
		if (avisando) avisar()
		return id
	}

	/** El grupo de un subrayado (0 si va suelto). */
	private fun grupoDe(id: Long): Long =
		readableDatabase.rawQuery("SELECT grupo FROM subrayados WHERE id = ?", arrayOf(id.toString())).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }

	/** Pone el grupo a un trozo ya guardado (el primero de un resaltado que cruza párrafos). */
	fun ponerGrupoSubrayado(id: Long, grupo: Long) {
		writableDatabase.update("subrayados", ContentValues().apply { put("grupo", grupo) }, "id = ?", arrayOf(id.toString()))
	}

	/** Borra el subrayado y, si cruzaba párrafos, sus otros trozos. */
	fun borrarSubrayado(id: Long) {
		val grupo = grupoDe(id)
		if (grupo > 0) writableDatabase.delete("subrayados", "grupo = ? OR id = ?", arrayOf(grupo.toString(), id.toString()))
		else writableDatabase.delete("subrayados", "id = ?", arrayOf(id.toString()))
		avisar()
	}

	fun categoriaSubrayado(id: Long, categoria: String) {
		val grupo = grupoDe(id)
		val v = ContentValues().apply { put("categoria", categoria) }
		if (grupo > 0) writableDatabase.update("subrayados", v, "grupo = ? OR id = ?", arrayOf(grupo.toString(), id.toString()))
		else writableDatabase.update("subrayados", v, "id = ?", arrayOf(id.toString()))
		avisar()
	}

	private fun leerEtiquetas(texto: String?): List<String> =
		if (texto.isNullOrBlank()) emptyList()
		else runCatching { JSONArray(texto).let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } }.getOrDefault(emptyList())

	private fun escribirEtiquetas(lista: List<String>): String =
		lista.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { JSONArray(it).toString() }.orEmpty()

	// --- Descripciones de imágenes y paquetes -------------------------------------------

	private fun Cursor.descripcion() = DescripcionImagen(
		libro = getLong(getColumnIndexOrThrow("libro")),
		referencia = getString(getColumnIndexOrThrow("referencia")),
		texto = getString(getColumnIndexOrThrow("texto")),
		prompt = getString(getColumnIndexOrThrow("prompt")),
		modelo = getString(getColumnIndexOrThrow("modelo")),
		fecha = getString(getColumnIndexOrThrow("fecha")),
		sha256 = getColumnIndexOrThrow("sha256").let { if (isNull(it)) "" else getString(it) },
		datos = getString(getColumnIndexOrThrow("datos")),
		datosTitulo = getString(getColumnIndexOrThrow("datos_titulo")),
		datosUnidades = getString(getColumnIndexOrThrow("datos_unidades")),
		datosNota = getString(getColumnIndexOrThrow("datos_nota")),
		datosFiabilidad = getString(getColumnIndexOrThrow("datos_fiabilidad")),
		datosPorQue = getString(getColumnIndexOrThrow("datos_por_que")),
	)

	/** Las descripciones guardadas de las imágenes de un libro (por referencia). */
	fun descripciones(libro: Long): Map<String, DescripcionImagen> =
		readableDatabase.query("descripciones_imagen", null, "libro = ?", arrayOf(libro.toString()), null, null, "referencia")
			.use { c -> generateSequence { if (c.moveToNext()) c.descripcion() else null }.toList() }.associateBy { it.referencia }

	fun descripcion(libro: Long, referencia: String): DescripcionImagen? =
		readableDatabase.query("descripciones_imagen", null, "libro = ? AND referencia = ?", arrayOf(libro.toString(), referencia), null, null, null)
			.use { c -> if (c.moveToFirst()) c.descripcion() else null }

	/** Guarda (o sustituye) la descripción de una imagen. */
	fun guardarDescripcion(d: DescripcionImagen, avisando: Boolean = true) {
		writableDatabase.insertWithOnConflict("descripciones_imagen", null, ContentValues().apply {
			put("libro", d.libro)
			put("referencia", d.referencia)
			if (d.sha256.isNotBlank()) put("sha256", d.sha256) else putNull("sha256")
			put("texto", d.texto)
			put("prompt", d.prompt)
			put("modelo", d.modelo)
			put("fecha", d.fecha)
			put("datos", d.datos)
			put("datos_titulo", d.datosTitulo)
			put("datos_unidades", d.datosUnidades)
			put("datos_nota", d.datosNota)
			put("datos_fiabilidad", d.datosFiabilidad)
			put("datos_por_que", d.datosPorQue)
		}, SQLiteDatabase.CONFLICT_REPLACE)
		if (avisando) avisar()
	}

	fun borrarDescripcion(libro: Long, referencia: String) {
		writableDatabase.delete("descripciones_imagen", "libro = ? AND referencia = ?", arrayOf(libro.toString(), referencia))
		avisar()
	}

	/** Huella SHA-256 del archivo de un libro (vacía si aún no se ha calculado). */
	fun huella(libro: Long): String =
		readableDatabase.rawQuery("SELECT sha256 FROM libros WHERE id = ?", arrayOf(libro.toString())).use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() else "" }

	fun guardarHuella(libro: Long, sha256: String) = actualizar(libro, ContentValues().apply { put("sha256", sha256) }, avisando = false)

	/** El libro (también de Compartidos) con esa huella, y si no hay, los que aún no la tienen calculada y miden eso. */
	fun candidatosPorHuella(sha256: String, tamano: Long): Pair<Libro?, List<Libro>> {
		val exacto = if (sha256.isBlank()) null else libros("sha256 = ?", arrayOf(sha256), "id", compartidos = null).firstOrNull()
		val porTamano = if (exacto != null || tamano <= 0) emptyList()
		// También los que no saben su tamaño (algunos proveedores no lo dicen): si no, el libro quedaría repetido
		else libros("sha256 = '' AND (tamano = ? OR tamano <= 0) AND audio = 0 AND formato != 'CARPETA'", arrayOf(tamano.toString()), "id", compartidos = null)
		return exacto to porTamano
	}

	/** Libros con ese nombre de archivo (para un paquete sin documento cuya huella no coincide con ninguno). */
	fun porNombre(nombre: String): List<Libro> = libros("nombre = ?", arrayOf(nombre), "id", compartidos = null)

	/** El «correcciones.json» del Visor que llegó con un paquete (se devuelve tal cual al exportar). */
	fun correcciones(libro: Long): String =
		readableDatabase.rawQuery("SELECT correcciones FROM libros WHERE id = ?", arrayOf(libro.toString())).use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() else "" }

	fun guardarCorrecciones(libro: Long, json: String) = actualizar(libro, ContentValues().apply { put("correcciones", json) }, avisando = false)

	/** Tiempo leído que trae un paquete: solo si el libro no tenía ninguno. */
	fun ponerSegundosSiNoHay(libro: Long, segundos: Long) {
		if (segundos <= 0) return
		writableDatabase.execSQL("UPDATE libros SET segundos = ? WHERE id = ? AND segundos = 0", arrayOf<Any>(segundos, libro))
	}

	/** Avisa a las pantallas tras un lote de cambios hechos sin avisar (importar un paquete). */
	fun avisarCambios() = avisar()

	// --- Series, autores y colecciones ----------------------------------------------

	fun ponerSerie(id: Long, serie: String, numero: Double) = actualizar(id, ContentValues().apply {
		put("serie", serie.trim())
		put("numero_serie", numero)
	})

	/** Nombre y número de serie a partir de «Episodios Nacionales, 3» (como lo dan FB2 y EPUB). */
	fun ponerSerieDeTexto(id: Long, texto: String) {
		val t = texto.trim()
		if (t.isEmpty()) return
		val m = Regex("""^(.*?)[,\s#]+(\d+(?:[.,]\d+)?)$""").find(t)
		if (m != null) ponerSerie(id, m.groupValues[1].trim(), m.groupValues[2].replace(',', '.').toDoubleOrNull() ?: 0.0)
		else ponerSerie(id, t, 0.0)
	}

	/** Autores con cuántos libros tiene cada uno (por nombre). */
	fun autores(): List<Pair<String, Int>> = readableDatabase.rawQuery(
		"SELECT autor, COUNT(*) FROM libros WHERE compartido = 0 AND autor != '' GROUP BY autor COLLATE NOCASE ORDER BY autor COLLATE NOCASE", null,
	).use { c -> generateSequence { if (c.moveToNext()) c.getString(0) to c.getInt(1) else null }.toList() }

	fun deAutor(autor: String, orden: Orden = Orden.TITULO): List<Libro> = libros("autor = ? COLLATE NOCASE", arrayOf(autor), orden.sql)

	fun series(): List<Pair<String, Int>> = readableDatabase.rawQuery(
		"SELECT serie, COUNT(*) FROM libros WHERE compartido = 0 AND serie != '' GROUP BY serie COLLATE NOCASE ORDER BY serie COLLATE NOCASE", null,
	).use { c -> generateSequence { if (c.moveToNext()) c.getString(0) to c.getInt(1) else null }.toList() }

	/** Los libros de una serie, por su número. */
	fun deSerie(serie: String): List<Libro> = libros("serie = ? COLLATE NOCASE", arrayOf(serie), "numero_serie, titulo COLLATE NOCASE")

	fun colecciones(): List<Coleccion> = readableDatabase.rawQuery(
		"SELECT c.id, c.nombre, (SELECT COUNT(*) FROM libro_coleccion lc WHERE lc.coleccion = c.id) FROM colecciones c ORDER BY c.orden, c.nombre COLLATE NOCASE", null,
	).use { c -> generateSequence { if (c.moveToNext()) Coleccion(c.getLong(0), c.getString(1), c.getInt(2)) else null }.toList() }

	/** Crea la colección (o devuelve la que ya se llama así). */
	fun crearColeccion(nombre: String): Long {
		val n = nombre.trim()
		colecciones().firstOrNull { it.nombre.equals(n, ignoreCase = true) }?.let { return it.id }
		val id = writableDatabase.insert("colecciones", null, ContentValues().apply {
			put("nombre", n)
			put("orden", (colecciones().size + 1))
		})
		avisar()
		return id
	}

	/** Devuelve false si ya hay otra colección con ese nombre (no se cambia). */
	fun renombrarColeccion(id: Long, nombre: String): Boolean {
		val n = nombre.trim()
		if (colecciones().any { it.id != id && it.nombre.equals(n, ignoreCase = true) }) return false
		val r = writableDatabase.updateWithOnConflict("colecciones", ContentValues().apply { put("nombre", n) }, "id = ?", arrayOf(id.toString()), android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
		avisar()
		return r > 0
	}

	/** Borra la colección; los libros se quedan en la biblioteca. */
	fun borrarColeccion(id: Long) {
		writableDatabase.delete("colecciones", "id = ?", arrayOf(id.toString()))
		avisar()
	}

	fun coleccionesDe(libro: Long): Set<Long> = readableDatabase.rawQuery("SELECT coleccion FROM libro_coleccion WHERE libro = ?", arrayOf(libro.toString())).use { c ->
		generateSequence { if (c.moveToNext()) c.getLong(0) else null }.toSet()
	}

	fun ponerEnColeccion(libro: Long, coleccion: Long, dentro: Boolean) {
		if (dentro) writableDatabase.insertWithOnConflict("libro_coleccion", null, ContentValues().apply {
			put("libro", libro)
			put("coleccion", coleccion)
		}, SQLiteDatabase.CONFLICT_IGNORE)
		else writableDatabase.delete("libro_coleccion", "libro = ? AND coleccion = ?", arrayOf(libro.toString(), coleccion.toString()))
		avisar()
	}

	fun deColeccion(coleccion: Long, orden: Orden = Orden.TITULO): List<Libro> =
		libros("id IN (SELECT libro FROM libro_coleccion WHERE coleccion = ?)", arrayOf(coleccion.toString()), orden.sql)

	/** Nombres de las colecciones de un libro (para decirlas en su fila). */
	fun nombresColecciones(libro: Long): List<String> = readableDatabase.rawQuery(
		"SELECT c.nombre FROM colecciones c JOIN libro_coleccion lc ON lc.coleccion = c.id WHERE lc.libro = ? ORDER BY c.orden, c.nombre", arrayOf(libro.toString()),
	).use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList() }

	fun cambiarFavorito(id: Long, favorito: Boolean) = actualizar(id, ContentValues().apply { put("favorito", if (favorito) 1 else 0) })

	fun renombrar(id: Long, titulo: String, autor: String) = actualizar(id, ContentValues().apply {
		put("titulo", titulo)
		put("autor", autor)
	})

	/** Mueve un libro a una carpeta. Si la carpeta es de un tipo (Documentos, Apuntes…), el libro pasa a ser de ese tipo. */
	fun moverLibro(id: Long, carpeta: Long?) {
		val tipoCarpeta = carpeta?.let { carpeta(it)?.tipo }.orEmpty()
		val libro = if (tipoCarpeta.isNotEmpty()) libro(id) else null
		actualizar(id, ContentValues().apply {
			if (carpeta != null) put("carpeta", carpeta) else putNull("carpeta")
			if (libro != null && libro.claveTipo != tipoCarpeta) put("tipo", tipoCarpeta)
		})
	}

	fun guardarAjustesLibro(id: Long, ajustes: JSONObject) =
		actualizar(id, ContentValues().apply { put("ajustes", ajustes.toString()) }, avisando = false)

	fun cambiarUri(id: Long, uri: String) = actualizar(id, ContentValues().apply { put("uri", uri) })

	/** Un enlace pendiente de descargar que resultó ser un documento: la misma fila pasa a ser ese archivo. */
	fun sustituirArchivo(id: Long, uri: String, nombre: String, formato: String, audio: Boolean, tamano: Long) = actualizar(id, ContentValues().apply {
		put("uri", uri)
		put("nombre", nombre)
		put("formato", formato)
		put("audio", if (audio) 1 else 0)
		put("tamano", tamano)
	})

	/** Tipo elegido a mano (clave de Tipos; vacía = el que le toca por su formato). */
	fun cambiarTipo(id: Long, tipo: String) = actualizar(id, ContentValues().apply { put("tipo", tipo) })

	/** Cambia el tipo de varios a la vez (un solo aviso a las pantallas). */
	fun cambiarTipo(ids: Collection<Long>, tipo: String) {
		if (ids.isEmpty()) return
		val db = writableDatabase
		db.beginTransaction()
		try {
			val v = ContentValues().apply { put("tipo", tipo) }
			for (id in ids) db.update("libros", v, "id = ?", arrayOf(id.toString()))
			db.setTransactionSuccessful()
		} finally {
			db.endTransaction()
		}
		avisar()
	}

	/** Tipo de una carpeta (vacío = de cualquier tipo). */
	fun cambiarTipoCarpeta(id: Long, tipo: String) {
		writableDatabase.update("carpetas", ContentValues().apply { put("tipo", tipo) }, "id = ?", arrayOf(id.toString()))
		avisar()
	}

	/** Se borró un tipo propio: sus libros y carpetas vuelven a ser de cualquier tipo. */
	fun olvidarTipo(clave: String) {
		writableDatabase.update("libros", ContentValues().apply { put("tipo", "") }, "tipo = ?", arrayOf(clave))
		writableDatabase.update("carpetas", ContentValues().apply { put("tipo", "") }, "tipo = ?", arrayOf(clave))
		avisar()
	}

	// --- Compartidos -----------------------------------------------------------------

	/** Lo que hay en Compartidos, lo último primero. */
	fun compartidos(): List<Libro> = libros(null, null, "anadido DESC", compartidos = true)

	fun contarCompartidos(soloPendientes: Boolean = false): Int = readableDatabase.rawQuery(
		"SELECT COUNT(*) FROM libros WHERE compartido = 1" + if (soloPendientes) " AND estado != ${Estado.TERMINADO}" else "", null,
	).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

	/** Guarda en Compartidos algo que llegó de otra app o de internet (o devuelve lo que ya había con esa dirección). */
	fun anadirCompartido(uri: String, nombre: String, titulo: String, formato: String, audio: Boolean, tamano: Long, origen: String, tipo: String = ""): Long {
		libroPorUri(uri)?.let { return it.id }
		val v = ContentValues().apply {
			put("uri", uri)
			put("nombre", nombre)
			put("titulo", titulo)
			put("autor", "")
			put("formato", formato)
			put("audio", if (audio) 1 else 0)
			put("tamano", tamano)
			putNull("carpeta")
			put("anadido", System.currentTimeMillis())
			put("compartido", 1)
			put("origen", origen)
			put("tipo", tipo)
		}
		val id = writableDatabase.insert("libros", null, v)
		avisar()
		return id
	}

	/** Lo pasa de Compartidos a la biblioteca, con su tipo y en esa carpeta. */
	fun moverABiblioteca(id: Long, tipo: String, carpeta: Long?) = actualizar(id, ContentValues().apply {
		put("compartido", 0)
		put("tipo", tipo)
		if (carpeta != null) put("carpeta", carpeta) else putNull("carpeta")
		put("anadido", System.currentTimeMillis())
	})

	/** Lo pasa a Compartidos (desde la biblioteca o recién añadido), con la dirección de la que vino si se sabe. */
	fun moverACompartidos(id: Long, origen: String? = null) = actualizar(id, ContentValues().apply {
		put("compartido", 1)
		putNull("carpeta")
		if (origen != null) put("origen", origen)
	})

	/** Compartidos terminados hace más de esos días (para borrarlos solos). */
	/** Para el borrado automático: nunca los favoritos ni lo que tiene marcadores, notas o subrayados. */
	fun compartidosLeidosAntesDe(limite: Long): List<Libro> =
		libros("estado = ${Estado.TERMINADO} AND favorito = 0 AND (CASE WHEN abierto > 0 THEN abierto ELSE anadido END) < ? " +
			"AND id NOT IN (SELECT libro FROM marcadores) AND id NOT IN (SELECT libro FROM subrayados)", arrayOf(limite.toString()), "id", compartidos = true)

	/** Lo guardado desde esa dirección (en Compartidos o en la biblioteca), para avisar de que ya estaba. */
	fun porOrigen(origen: String): Libro? = libros("origen = ?", arrayOf(origen), "id", compartidos = null).firstOrNull()

	fun quitarLibro(id: Long) {
		writableDatabase.delete("libros", "id = ?", arrayOf(id.toString()))
		avisar()
	}

	// --- Carpetas ----------------------------------------------------------------

	private fun Cursor.carpeta() = Carpeta(
		getLong(0), getString(1), if (isNull(2)) null else getLong(2), getInt(3), getString(4) ?: "",
	)

	fun carpetas(padre: Long?): List<Carpeta> {
		val (donde, args) = if (padre == null) "padre IS NULL" to null else "padre = ?" to arrayOf(padre.toString())
		return readableDatabase.query("carpetas", arrayOf("id", "nombre", "padre", "orden", "tipo"), donde, args, null, null, "orden, nombre COLLATE NOCASE")
			.use { c -> generateSequence { if (c.moveToNext()) c.carpeta() else null }.toList() }
	}

	fun todasLasCarpetas(): List<Carpeta> =
		readableDatabase.query("carpetas", arrayOf("id", "nombre", "padre", "orden", "tipo"), null, null, null, null, "nombre COLLATE NOCASE")
			.use { c -> generateSequence { if (c.moveToNext()) c.carpeta() else null }.toList() }

	fun carpeta(id: Long): Carpeta? = todasLasCarpetas().firstOrNull { it.id == id }

	/** "Estudios › Historia": ruta de una carpeta para mostrarla. */
	fun rutaCarpeta(id: Long?): String {
		if (id == null) return ""
		val todas = todasLasCarpetas().associateBy { it.id }
		val nombres = ArrayList<String>()
		var actual = todas[id]
		var vueltas = 0
		while (actual != null && vueltas++ < 30) {
			nombres.add(0, actual.nombre)
			actual = actual.padre?.let { todas[it] }
		}
		return nombres.joinToString(" › ")
	}

	fun crearCarpeta(nombre: String, padre: Long?, tipo: String = ""): Long {
		val id = writableDatabase.insert("carpetas", null, ContentValues().apply {
			put("nombre", nombre.trim())
			put("tipo", tipo)
			if (padre != null) put("padre", padre) else putNull("padre")
			put("creada", System.currentTimeMillis())
		})
		avisar()
		return id
	}

	fun renombrarCarpeta(id: Long, nombre: String) {
		writableDatabase.update("carpetas", ContentValues().apply { put("nombre", nombre.trim()) }, "id = ?", arrayOf(id.toString()))
		avisar()
	}

	/** Mueve una carpeta dentro de otra (nunca dentro de sí misma o de sus subcarpetas). */
	fun moverCarpeta(id: Long, padre: Long?): Boolean {
		var actual = padre
		val todas = todasLasCarpetas().associateBy { it.id }
		while (actual != null) {
			if (actual == id) return false
			actual = todas[actual]?.padre
		}
		writableDatabase.update("carpetas", ContentValues().apply {
			if (padre != null) put("padre", padre) else putNull("padre")
		}, "id = ?", arrayOf(id.toString()))
		avisar()
		return true
	}

	/** Borra la carpeta y sus subcarpetas; los libros pasan a la carpeta padre. */
	fun borrarCarpeta(id: Long) {
		val padre = carpeta(id)?.padre
		val db = writableDatabase
		db.beginTransaction()
		try {
			fun subcarpetas(c: Long): List<Long> = carpetas(c).flatMap { listOf(it.id) + subcarpetas(it.id) }
			for (c in listOf(id) + subcarpetas(id)) {
				db.update("libros", ContentValues().apply {
					if (padre != null) put("carpeta", padre) else putNull("carpeta")
				}, "carpeta = ?", arrayOf(c.toString()))
			}
			db.delete("carpetas", "id = ?", arrayOf(id.toString()))
			db.setTransactionSuccessful()
		} finally {
			db.endTransaction()
		}
		avisar()
	}

	/** Número de libros de una carpeta, contando sus subcarpetas. */
	fun contarEnCarpeta(id: Long): Int {
		fun ids(c: Long): List<Long> = listOf(c) + carpetas(c).flatMap { ids(it.id) }
		val lista = ids(id).joinToString(",")
		return readableDatabase.rawQuery("SELECT COUNT(*) FROM libros WHERE compartido = 0 AND carpeta IN ($lista)", null).use { c ->
			if (c.moveToFirst()) c.getInt(0) else 0
		}
	}

	// --- Marcadores y notas ----------------------------------------------------------

	private fun Cursor.marcador() = Marcador(
		id = getLong(getColumnIndexOrThrow("id")),
		libro = getLong(getColumnIndexOrThrow("libro")),
		posicion = Posicion.leer(getString(getColumnIndexOrThrow("posicion"))) ?: Posicion.INICIO,
		extracto = getString(getColumnIndexOrThrow("extracto")),
		nota = getString(getColumnIndexOrThrow("nota")),
		creado = getLong(getColumnIndexOrThrow("creado")),
		lugar = getString(getColumnIndexOrThrow("lugar")),
		etiquetas = getColumnIndex("etiquetas").let { if (it < 0) emptyList() else leerEtiquetas(getString(it)) },
	)

	fun marcadores(libro: Long): List<Marcador> =
		readableDatabase.query("marcadores", null, "libro = ?", arrayOf(libro.toString()), null, null, "id")
			.use { c -> generateSequence { if (c.moveToNext()) c.marcador() else null }.toList() }
			.sortedWith(compareBy({ it.posicion.a }, { it.posicion.b }))

	fun todosLosMarcadores(): List<Marcador> =
		readableDatabase.query("marcadores", null, null, null, null, null, "creado DESC")
			.use { c -> generateSequence { if (c.moveToNext()) c.marcador() else null }.toList() }

	fun anadirMarcador(libro: Long, posicion: Posicion, extracto: String, nota: String, lugar: String, etiquetas: List<String> = emptyList(), avisando: Boolean = true): Long {
		val id = writableDatabase.insert("marcadores", null, ContentValues().apply {
			put("libro", libro)
			put("posicion", posicion.toString())
			put("extracto", extracto.take(300))
			put("nota", nota)
			put("lugar", lugar)
			put("creado", System.currentTimeMillis())
			put("etiquetas", escribirEtiquetas(etiquetas))
		})
		if (avisando) avisar()
		return id
	}

	/** Marcador que viene de otro dispositivo (conserva su fecha de creación). */
	fun anadirMarcadorSincronizado(libro: Long, posicion: Posicion, extracto: String, nota: String, lugar: String, creado: Long) {
		writableDatabase.insert("marcadores", null, ContentValues().apply {
			put("libro", libro)
			put("posicion", posicion.toString())
			put("extracto", extracto.take(300))
			put("nota", nota)
			put("lugar", lugar)
			put("creado", creado)
		})
		avisar()
	}

	fun editarNota(id: Long, nota: String) {
		writableDatabase.update("marcadores", ContentValues().apply { put("nota", nota) }, "id = ?", arrayOf(id.toString()))
		avisar()
	}

	fun borrarMarcador(id: Long) {
		writableDatabase.delete("marcadores", "id = ?", arrayOf(id.toString()))
		avisar()
	}

	// --- Estadísticas ------------------------------------------------------------------

	/** Suma tiempo (y caracteres avanzados) de lectura de hoy a un libro. */
	fun sumarLectura(libro: Long, segundos: Long, caracteres: Long) {
		if (segundos <= 0 && caracteres <= 0) return
		val db = writableDatabase
		// Sin UPSERT: el SQLite de Android 7 no lo tiene
		val actualizadas = db.compileStatement(
			"UPDATE estadisticas SET segundos = segundos + ?, caracteres = caracteres + ? WHERE dia = ? AND libro = ?",
		).use { s ->
			s.bindLong(1, segundos)
			s.bindLong(2, caracteres.coerceAtLeast(0))
			s.bindString(3, hoy())
			s.bindLong(4, libro)
			s.executeUpdateDelete()
		}
		if (actualizadas == 0) db.insert("estadisticas", null, ContentValues().apply {
			put("dia", hoy())
			put("libro", libro)
			put("segundos", segundos)
			put("caracteres", caracteres.coerceAtLeast(0))
		})
		db.execSQL("UPDATE libros SET segundos = segundos + ? WHERE id = ?", arrayOf<Any>(segundos, libro))
	}

	/** (segundos, caracteres) desde un día (incluido) hasta hoy; libro null = todos. */
	fun lecturaDesde(dia: String, libro: Long? = null): Pair<Long, Long> {
		val (donde, args) = if (libro == null) "dia >= ?" to arrayOf(dia) else "dia >= ? AND libro = ?" to arrayOf(dia, libro.toString())
		return readableDatabase.rawQuery("SELECT SUM(segundos), SUM(caracteres) FROM estadisticas WHERE $donde", args).use { c ->
			if (c.moveToFirst()) c.getLong(0) to c.getLong(1) else 0L to 0L
		}
	}

	/** Días distintos con lectura (para la racha). */
	fun diasConLectura(): List<String> =
		readableDatabase.rawQuery("SELECT DISTINCT dia FROM estadisticas WHERE segundos >= 60 ORDER BY dia DESC", null).use { c ->
			generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList()
		}

	// --- Pronunciación -------------------------------------------------------------------

	fun pronunciaciones(libro: Long? = null, soloActivas: Boolean = false): List<Pronunciacion> {
		val condiciones = mutableListOf<String>()
		if (libro != null) condiciones += "(libro IS NULL OR libro = $libro)" else condiciones += "libro IS NULL"
		if (soloActivas) condiciones += "activo = 1"
		return readableDatabase.query("pronunciacion", null, condiciones.joinToString(" AND "), null, null, null, "id").use { c ->
			generateSequence {
				if (!c.moveToNext()) null else Pronunciacion(
					c.getLong(c.getColumnIndexOrThrow("id")),
					c.getString(c.getColumnIndexOrThrow("buscar")),
					c.getString(c.getColumnIndexOrThrow("reemplazar")),
					c.getInt(c.getColumnIndexOrThrow("regex")) != 0,
					c.getInt(c.getColumnIndexOrThrow("mayusculas")) != 0,
					c.getInt(c.getColumnIndexOrThrow("activo")) != 0,
					c.getColumnIndexOrThrow("libro").let { if (c.isNull(it)) null else c.getLong(it) },
				)
			}.toList()
		}
	}

	fun guardarPronunciacion(p: Pronunciacion): Long {
		val v = ContentValues().apply {
			put("buscar", p.buscar)
			put("reemplazar", p.reemplazar)
			put("regex", if (p.regex) 1 else 0)
			put("mayusculas", if (p.mayusculas) 1 else 0)
			put("activo", if (p.activo) 1 else 0)
			if (p.libro != null) put("libro", p.libro) else putNull("libro")
		}
		val db = writableDatabase
		return if (p.id > 0) {
			db.update("pronunciacion", v, "id = ?", arrayOf(p.id.toString()))
			p.id
		} else db.insert("pronunciacion", null, v)
	}

	fun borrarPronunciacion(id: Long) {
		writableDatabase.delete("pronunciacion", "id = ?", arrayOf(id.toString()))
	}

	// --- Copia de seguridad ------------------------------------------------------------------

	/** Toda la biblioteca en JSON (libros, carpetas, marcadores, subrayados, colecciones, pronunciación, estadísticas). */
	fun exportar(): JSONObject {
		val db = readableDatabase
		fun tabla(nombre: String): JSONArray = db.query(nombre, null, null, null, null, null, null).use { c ->
			val filas = JSONArray()
			while (c.moveToNext()) {
				val o = JSONObject()
				for (i in 0 until c.columnCount) {
					when (c.getType(i)) {
						Cursor.FIELD_TYPE_NULL -> o.put(c.getColumnName(i), JSONObject.NULL)
						Cursor.FIELD_TYPE_INTEGER -> o.put(c.getColumnName(i), c.getLong(i))
						Cursor.FIELD_TYPE_FLOAT -> o.put(c.getColumnName(i), c.getDouble(i))
						else -> o.put(c.getColumnName(i), c.getString(i))
					}
				}
				filas.put(o)
			}
			filas
		}
		return JSONObject().apply {
			put("version", VERSION)
			for (t in TABLAS_COPIA) put(t, tabla(t))
		}
	}

	/** Las tablas de la copia, en el orden en que se restauran (primero aquello de lo que dependen las demás). */
	private val TABLAS_COPIA = listOf("carpetas", "libros", "colecciones", "libro_coleccion", "subrayados", "marcadores", "estadisticas", "pronunciacion", "descripciones_imagen")

	/** Restaura una copia (sustituye la biblioteca actual). Una copia antigua sin subrayados ni colecciones los deja vacíos. */
	fun importar(copia: JSONObject) {
		val db = writableDatabase
		db.setForeignKeyConstraintsEnabled(false)
		db.beginTransaction()
		try {
			// Todo lo que cuelga de los libros también: si no, quedarían subrayados y colecciones de libros que ya no son esos
			for (t in TABLAS_COPIA.reversed()) db.delete(t, null, null)
			for (t in TABLAS_COPIA) {
				val filas = copia.optJSONArray(t) ?: continue
				for (i in 0 until filas.length()) {
					val o = filas.getJSONObject(i)
					val v = ContentValues()
					for (clave in o.keys()) {
						when (val valor = o.get(clave)) {
							JSONObject.NULL -> v.putNull(clave)
							is Int -> v.put(clave, valor)
							is Long -> v.put(clave, valor)
							is Double -> v.put(clave, valor)
							is Boolean -> v.put(clave, if (valor) 1 else 0)
							else -> v.put(clave, valor.toString())
						}
					}
					db.insertWithOnConflict(t, null, v, SQLiteDatabase.CONFLICT_REPLACE)
				}
			}
			db.setTransactionSuccessful()
		} finally {
			db.endTransaction()
			db.setForeignKeyConstraintsEnabled(true)
		}
		avisar()
	}
}
