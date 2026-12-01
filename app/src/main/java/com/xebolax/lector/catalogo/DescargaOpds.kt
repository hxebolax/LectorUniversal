package com.xebolax.lector.catalogo

import android.content.Context
import android.net.Uri
import com.xebolax.lector.R
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.formatos.Formato
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File

/**
 * Descargar un libro de un catálogo OPDS a la biblioteca.
 *
 * - Descarga libre o normal: el archivo, con su extensión por el tipo, el
 *   nombre que da el servidor o su contenido.
 * - Préstamo y adquisiciones que devuelven otra ficha OPDS (Palace, bibliotecas
 *   con préstamo): se sigue la ficha hasta el archivo.
 * - Con DRM (ACSM de Adobe, LCP…): no se descarga; se explica por qué.
 * - A través de una web (adquisición indirecta en HTML, compra): ConLaWeb.
 * - Cómics por streaming (OPDS-PSE): se bajan las páginas en un CBZ.
 * - Internet Archive: su enlace del catálogo no siempre es el archivo; se
 *   elige el mejor de su lista de archivos.
 */
object DescargaOpds {

	class ConDrm(val tipos: List<String>) : Exception("DRM")
	class ConLaWeb(val url: String) : Exception("web")
	class SinArchivo : Exception("sin archivo")

	private fun carpeta(c: Context) = File(c.filesDir, "biblioteca/descargas").apply { mkdirs() }

	/** Nombre del archivo de un libro del catálogo: título y una huella de título y autor (dos libros con el mismo título no se pisan). */
	fun nombreBase(e: Opds.Entrada): String {
		val titulo = e.titulo.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(70).ifBlank { "libro" }
		return titulo + " " + com.xebolax.lector.formatos.Fuente.hash(e.titulo + "\u0000" + e.autor).take(6)
	}

	/** El libro ya descargado de un catálogo (está en la biblioteca), o null. Fuera del hilo principal. */
	fun yaDescargado(c: Context, e: Opds.Entrada): Long? {
		val base = nombreBase(e)
		val db = BaseDatos.obtener(c)
		return carpeta(c).listFiles().orEmpty()
			.filter { it.name.startsWith("$base.") && !it.name.endsWith(".parte") }
			.firstNotNullOfOrNull { db.libroPorUri(Uri.fromFile(it).toString())?.id }
	}

	/**
	 * Descarga el libro y lo añade a la biblioteca. Devuelve su id. avance:
	 * lo que va diciendo la ventana de espera.
	 */
	suspend fun descargar(c: Context, e: Opds.Entrada, enlace: Opds.Enlace, sesion: ClienteOpds.Sesion?, avance: (String) -> Unit = {}): Long {
		val archivo = conseguir(c, e, enlace, sesion, avance, 0)
		kotlin.coroutines.coroutineContext.ensureActive()
		val formato = Formato.deExtension(archivo.extension).takeIf { it != Formato.DESCONOCIDO } ?: Formato.EPUB
		return BaseDatos.obtener(c).anadirLibro(
			Uri.fromFile(archivo).toString(), archivo.name, e.titulo, e.autor, formato.name, formato.audio, archivo.length(), null,
		)
	}

	private suspend fun conseguir(c: Context, e: Opds.Entrada, enlace: Opds.Enlace, sesion: ClienteOpds.Sesion?, avance: (String) -> Unit, nivel: Int): File {
		if (enlace.conDrm) throw ConDrm((listOf(enlace.tipo) + enlace.todosLosTipos).filter { Opds.esDrm(it) })
		// Comprar, o una adquisición que pasa por una página web
		if (enlace.adquisicion == Opds.Adquisicion.COMPRA || enlace.indirectos.firstOrNull()?.contains("html") == true || Opds.esEnLinea(enlace.tipo) ||
			(enlace.tipo.contains("html") && enlace.adquisicion != Opds.Adquisicion.LIBRE)) throw ConLaWeb(enlace.url)
		val dir = carpeta(c)
		val base = nombreBase(e)
		val temporal = File(dir, "$base.parte")
		try {
			// Internet Archive: el archivo real se busca en su lista de archivos
			val real = archivoInternetArchive(enlace) ?: enlace
			val bajado = ClienteOpds.archivo(real.url, temporal, sesion) { hecho, total ->
				avance(if (total > 0) c.getString(R.string.opds_descargando_por_ciento, e.titulo, (hecho * 100 / total).toInt(), com.xebolax.lector.ui.tamanoLegible(total))
					else c.getString(R.string.opds_descargando_tamano, e.titulo, com.xebolax.lector.ui.tamanoLegible(hecho)))
			}
			val cabecera = temporal.inputStream().use { val b = ByteArray(16); val n = it.read(b); b.copyOf(maxOf(n, 0)) }
			// Lo que llegó es otra ficha OPDS (préstamo, préstamo ya listo…): se sigue hasta el archivo
			val pareceOpds = bajado.tipo.contains("opds") || bajado.tipo.contains("atom") || (bajado.tipo.contains("json") && !bajado.tipo.contains("lcp") && !bajado.tipo.contains("bearer-token")) ||
				(bajado.tipo.contains("xml") && String(cabecera).trimStart().startsWith("<"))
			if (pareceOpds && nivel < 3) {
				val texto = temporal.readText()
				val pagina = runCatching { Opds.leer(texto, bajado.url) }.getOrNull()
				val ficha = pagina?.entradas?.firstOrNull { it.esLibro }
				if (ficha != null) {
					val siguiente = Opds.mejorDescarga(ficha)
						?: ficha.adquisiciones.firstOrNull { it.adquisicion == Opds.Adquisicion.LIBRE || it.adquisicion == Opds.Adquisicion.DESCARGA }
						?: throw SinArchivo()
					temporal.delete()
					return conseguir(c, e, siguiente, sesion, avance, nivel + 1)
				}
			}
			if (Opds.esDrm(bajado.tipo)) throw ConDrm(listOf(bajado.tipo))
			// Token de Palace: {"access_token": …, "location": …}: el archivo está en location, pedido con ese token
			if (bajado.tipo.contains("bearer-token") && nivel < 3) {
				val o = org.json.JSONObject(temporal.readText())
				val token = o.optString("access_token")
				val donde = o.optString("location")
				temporal.delete()
				if (token.isBlank() || donde.isBlank()) throw SinArchivo()
				val siguiente = Opds.Enlace(donde, enlace.indirectos.firstOrNull() ?: "", Opds.ADQUISICION, indirectos = enlace.indirectos.drop(1))
				return conseguir(c, e, siguiente, ClienteOpds.Sesion(donde, token = token), avance, nivel + 1)
			}
			// La extensión: por el tipo anunciado, por lo que dice el servidor, por su nombre o por el contenido
			val porContenido = NombreDescarga.extensionDeContenido(cabecera)
			var ext = Opds.extension(real.tipoFinal, "").ifBlank { Opds.extension(bajado.tipo.substringBefore(';'), "") }
			val delNombre = bajado.nombre?.substringAfterLast('.', "")?.lowercase().orEmpty()
			if (ext.isBlank() || ext == "zip" || Formato.deExtension(ext) == Formato.DESCONOCIDO) {
				ext = delNombre.takeIf { Formato.deExtension(it) != Formato.DESCONOCIDO }
					?: Opds.extension("", real.url).takeIf { Formato.deExtension(it) != Formato.DESCONOCIDO }
					?: porContenido.ifBlank { ext.ifBlank { "epub" } }
			}
			// Un «EPUB» que no es un ZIP, o un PDF que no empieza por %PDF: era una página de error
			if ((ext == "epub" && porContenido != "zip") || (ext == "pdf" && porContenido != "pdf")) {
				val inicio = String(cabecera).trimStart()
				if (inicio.startsWith("<") || inicio.startsWith("{")) throw SinArchivo()
			}
			val destino = File(dir, "$base.$ext")
			destino.delete()
			if (!temporal.renameTo(destino)) throw java.io.IOException(c.getString(R.string.error_guardar_archivo))
			return destino
		} catch (ex: CancellationException) {
			throw ex
		} finally {
			temporal.delete()
		}
	}

	/**
	 * Cómic por streaming (OPDS-PSE): se bajan sus páginas y se guardan en un
	 * CBZ, que se lee como los demás cómics. Devuelve el id del libro.
	 */
	suspend fun descargarPaginas(c: Context, e: Opds.Entrada, pse: Opds.Enlace, sesion: ClienteOpds.Sesion?, avance: (String) -> Unit): Long {
		val total = pse.cuenta.takeIf { it > 0 } ?: throw SinArchivo()
		val dir = carpeta(c)
		val base = nombreBase(e)
		val temporal = File(dir, "$base.parte")
		val destino = File(dir, "$base.cbz")
		try {
			java.util.zip.ZipOutputStream(temporal.outputStream().buffered()).use { zip ->
				val pagina = File(dir, "$base.pagina")
				try {
					for (i in 0 until total) {
						kotlin.coroutines.coroutineContext.ensureActive()
						avance(c.getString(R.string.opds_pagina_de, i + 1, total))
						val url = pse.url.replace("{pageNumber}", i.toString()).replace("{maxWidth}", "2000")
						val r = ClienteOpds.archivo(url, pagina, sesion)
						val ext = when {
							r.tipo.contains("png") -> "png"
							r.tipo.contains("webp") -> "webp"
							r.tipo.contains("gif") -> "gif"
							else -> "jpg"
						}
						zip.putNextEntry(java.util.zip.ZipEntry("%04d.%s".format(i + 1, ext)))
						pagina.inputStream().use { it.copyTo(zip) }
						zip.closeEntry()
					}
				} finally {
					pagina.delete()
				}
			}
			destino.delete()
			if (!temporal.renameTo(destino)) throw java.io.IOException(c.getString(R.string.error_guardar_archivo))
		} finally {
			temporal.delete()
		}
		return BaseDatos.obtener(c).anadirLibro(Uri.fromFile(destino).toString(), destino.name, e.titulo, e.autor, Formato.COMIC.name, false, destino.length(), null)
	}

	/**
	 * Internet Archive: su enlace de descarga del catálogo (…/opds/book/<id>?glob_pattern=…) no siempre
	 * lleva a un archivo; se mira la lista de archivos del libro y se elige el mejor para leer:
	 * EPUB, PDF con texto, el texto reconocido (_djvu.txt) o el PDF de imágenes. null si no es de Internet Archive.
	 */
	fun archivoInternetArchive(d: Opds.Enlace): Opds.Enlace? {
		val id = Regex("""archive\.org/services/opds/book/([^?/]+)""").find(d.url)?.groupValues?.get(1) ?: return null
		val json = org.json.JSONObject(ClienteOpds.texto("https://archive.org/metadata/$id/files", null).texto)
		val archivos = json.optJSONArray("result") ?: throw SinArchivo()
		val lista = (0 until archivos.length()).mapNotNull { archivos.optJSONObject(it) }
		fun primero(prueba: (String, String) -> Boolean) = lista.firstOrNull { prueba(it.optString("name").lowercase(), it.optString("format")) }
		val elegido = primero { n, _ -> n.endsWith(".epub") }
			?: primero { n, f -> n.endsWith(".pdf") && f.contains("Text PDF") }
			?: primero { n, _ -> n.endsWith("_djvu.txt") }
			?: primero { n, _ -> n.endsWith(".pdf") }
			?: throw SinArchivo()
		val nombre = elegido.optString("name")
		val tipo = when {
			nombre.endsWith(".epub", true) -> "application/epub+zip"
			nombre.endsWith(".pdf", true) -> "application/pdf"
			else -> "text/plain"
		}
		return Opds.Enlace("https://archive.org/download/$id/" + java.net.URLEncoder.encode(nombre, "UTF-8").replace("+", "%20"), tipo, d.rel, d.titulo)
	}
}
