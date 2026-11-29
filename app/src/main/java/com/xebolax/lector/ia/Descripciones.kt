package com.xebolax.lector.ia

import android.content.Context
import android.net.Uri
import com.xebolax.lector.R
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.datos.DescripcionImagen
import com.xebolax.lector.datos.Libro
import com.xebolax.lector.datos.Preferencias
import com.xebolax.lector.formatos.SIN_DESCRIPCION
import com.xebolax.lector.lectura.ImagenLibro
import com.xebolax.lector.modelo.Documento
import com.xebolax.lector.paquete.Anclas
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Descripciones de las imágenes de un libro guardadas en la biblioteca: las
 * hechas con IA en el móvil (una a una o todas de una vez) y las que llegan
 * del Visor Universal de Windows en un paquete .vupaq. Así una imagen se
 * describe una sola vez: al volver a ella se lee la guardada, sin volver a
 * llamar a la IA (ni gastar cuota).
 *
 * Cada imagen se reconoce por su ruta dentro del libro (Documento.imagenes),
 * la misma clave que usa el Visor de Windows.
 */
object Descripciones {

	/** «AAAA-MM-DD HH:MM», como el Visor (así se comparan las fechas como texto). */
	fun ahora(): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date())

	/** ¿Se puede guardar la descripción de esta imagen? (una imagen incrustada «data:» no tiene ruta que sirva de clave). */
	fun guardable(referencia: String) = referencia.isNotBlank() && !referencia.startsWith("data:")

	/** Bloque → descripción guardada, para mostrarla bajo la imagen y leerla. */
	fun porBloque(c: Context, libro: Long, doc: Documento): Map<Int, DescripcionImagen> {
		if (libro <= 0 || doc.imagenes.isEmpty()) return emptyMap()
		val guardadas = BaseDatos.obtener(c).descripciones(libro)
		if (guardadas.isEmpty()) return emptyMap()
		val normalizadas = guardadas.values.associateBy { Anclas.normalizarRuta(it.referencia) }
		val r = HashMap<Int, DescripcionImagen>()
		for ((bloque, ref) in doc.imagenes) {
			(guardadas[ref] ?: normalizadas[Anclas.normalizarRuta(ref)])?.let { r[bloque] = it }
		}
		return r
	}

	/** Lo que se añade al párrafo de la imagen (en pantalla y en voz alta). */
	fun textoAnadido(c: Context, d: DescripcionImagen): String = c.getString(R.string.desc_bloque, d.texto)

	/** ¿La voz lee las descripciones guardadas al pasar por una imagen? */
	fun seLeen(c: Context) = Preferencias(c).leerDescripciones

	/** Las rutas (normalizadas) de las imágenes del libro que ya tienen descripción guardada. */
	fun yaDescritas(c: Context, libro: Long): Set<String> =
		BaseDatos.obtener(c).descripciones(libro).keys.map { Anclas.normalizarRuta(it) }.toSet()

	/** ¿Está ya descrita? (comparando rutas normalizadas: las del Visor de Windows pueden venir escritas de otra forma) */
	fun descrita(ya: Set<String>, referencia: String) = Anclas.normalizarRuta(referencia) in ya

	/** Las imágenes distintas del libro, en orden de aparición: (ruta, primer bloque en que sale). */
	fun imagenesDelLibro(doc: Documento): List<Pair<String, Int>> {
		val vistas = LinkedHashMap<String, Int>()
		for ((bloque, ref) in doc.imagenes.entries.sortedBy { it.key }) {
			if (guardable(ref)) vistas.putIfAbsent(ref, bloque)
		}
		return vistas.map { it.key to it.value }
	}

	/** ¿Trae el libro su propio texto para esa imagen? (texto alternativo o pie de figura). */
	fun tieneTextoPropio(doc: Documento, bloque: Int): Boolean =
		doc.bloques.getOrNull(bloque)?.texto?.let { it.isNotBlank() && !it.contains(SIN_DESCRIPCION) } == true

	/** Con qué IA se hace: «Gemini (gemini-flash-latest)», «Gemma 4 E2B en el móvil»… (se guarda con la descripción). */
	suspend fun modelo(c: Context): String {
		val proveedor = AsistenteIA.elegir(c) ?: return ""
		val p = Preferencias(c)
		val nombre = AsistenteIA.nombre(c, proveedor)
		return when (proveedor) {
			AsistenteIA.Proveedor.GEMINI -> "$nombre (${p.iaModeloGemini})"
			AsistenteIA.Proveedor.OPENAI -> "$nombre (${p.iaModeloOpenai})"
			AsistenteIA.Proveedor.CLAUDE -> "$nombre (${p.iaModeloClaude})"
			else -> nombre
		}
	}

	/** ¿La IA elegida va por internet? (cada imagen es una petición a tu cuenta). */
	suspend fun esEnLinea(c: Context): Boolean = when (AsistenteIA.elegir(c)) {
		AsistenteIA.Proveedor.GEMINI, AsistenteIA.Proveedor.OPENAI, AsistenteIA.Proveedor.CLAUDE -> true
		else -> false
	}

	/** Lo que se pide a la IA para una imagen, con el texto que la acompaña en el libro. */
	fun pregunta(c: Context, doc: Documento?, bloque: Int): String =
		c.getString(R.string.ia_pedir_descripcion, doc?.bloques?.getOrNull(bloque)?.texto?.replace(SIN_DESCRIPCION, "")?.trim().orEmpty().take(300))

	/**
	 * Describe una imagen con la IA elegida y devuelve la descripción lista para
	 * guardar. Lanza AsistenteIA.ErrorIA si no se puede (sin conexión, cuota…).
	 */
	suspend fun describir(c: Context, libro: Libro, doc: Documento?, bloque: Int, referencia: String, alAvisar: (String) -> Unit = {}): DescripcionImagen {
		val archivo = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ImagenLibro.preparar(c, Uri.parse(libro.uri), libro.nombre, referencia) }
			?: throw AsistenteIA.ErrorIA(c.getString(R.string.imagen_no_disponible))
		val texto = AsistenteIA.preguntar(c, listOf(AsistenteIA.Mensaje(true, pregunta(c, doc, bloque))), archivo, alAvisar)
		return nueva(c, libro.id, referencia, texto, modelo(c))
	}

	fun nueva(c: Context, libro: Long, referencia: String, texto: String, modelo: String = ""): DescripcionImagen =
		DescripcionImagen(libro = libro, referencia = referencia, texto = texto.trim(), prompt = c.getString(R.string.desc_prompt_general), modelo = modelo, fecha = ahora())
}
