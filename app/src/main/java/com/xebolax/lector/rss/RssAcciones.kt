package com.xebolax.lector.rss

import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.xebolax.lector.R
import com.xebolax.lector.lectura.LectorActivity
import com.xebolax.lector.ui.Accion
import com.xebolax.lector.ui.avisar
import com.xebolax.lector.ui.mensaje
import com.xebolax.lector.ui.conEspera
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Abrir un artículo y sus acciones, iguales en todas las pestañas y en el
 * lector. Los artículos se leen con el lector de la app pero NO van a la
 * biblioteca, salvo con «Guardar en la biblioteca».
 */
object RssAcciones {

	const val EXTRA_ARTICULO = "rss_articulo"
	const val EXTRA_LISTA = "rss_lista"

	/** Un cambio en la base de datos de Noticias fuera del hilo principal; después, lo que haya que hacer en pantalla. */
	fun enFondo(a: AppCompatActivity, cambio: () -> Unit, despues: () -> Unit = {}) {
		a.lifecycleScope.launch {
			withContext(Dispatchers.IO) { cambio() }
			despues()
		}
	}

	/** Abre un artículo en el lector (o en el navegador si la fuente lo pide). lista: para Siguiente y Anterior. */
	fun abrir(a: AppCompatActivity, articulo: Articulo, lista: LongArray = longArrayOf(articulo.id)) {
		val db = RssBaseDatos.obtener(a)
		val marcar = Rss.prefs(a).getBoolean("rss_marcar_al_abrir", true) && !articulo.leido
		RssTrabajo.quitarAviso(a, articulo.id)
		com.xebolax.lector.datos.Actividad.sumarLuego(a, com.xebolax.lector.datos.Actividad.NOTICIAS, elementos = 1)
		a.lifecycleScope.launch {
			val fuente = withContext(Dispatchers.IO) { db.fuente(articulo.fuente) }
			if (fuente?.enNavegador == true && articulo.enlace.isNotBlank()) {
				abrirNavegador(a, articulo.enlace)
				if (marcar) withContext(Dispatchers.IO) { db.marcarLeidos(listOf(articulo.id)) }
				return@launch
			}
			var contenido = articulo.contenido
			if (Rss.hayQueCompletar(a, articulo, fuente)) {
				val r = try {
					a.conEspera(articulo.titulo, a.getString(R.string.rss_descargando_articulo)) { Rss.completar(a, articulo) }
				} catch (e: kotlinx.coroutines.CancellationException) {
					// Se ha cerrado la pantalla: no se abre. Con Cancelar, se abre con lo que trae la fuente
					if (!isActive) throw e
					null
				}
				if (r != null && r.resultado == ArticuloCompleto.Resultado.COMPLETO) contenido = r.html
				// Solo para suscriptores: se dice, y se lee lo que trae la fuente
				else if (r != null && r.resultado == ArticuloCompleto.Resultado.SUSCRIPTORES) a.avisar(Rss.motivo(a, r), mostrar = false)
			}
			val uri = withContext(Dispatchers.IO) { Rss.archivo(a, "articulo_${articulo.id}", Rss.html(a, articulo, contenido)) }
			a.startActivity(
				Intent(a, LectorActivity::class.java)
					.putExtra(LectorActivity.EXTRA_URI, uri.toString())
					.putExtra(LectorActivity.EXTRA_TITULO, articulo.titulo)
					.putExtra(EXTRA_ARTICULO, articulo.id)
					.putExtra(EXTRA_LISTA, lista)
					.putExtra(LectorActivity.EXTRA_LEER_AL_ABRIR, Rss.prefs(a).getBoolean("rss_leer_al_abrir", false))
			)
			// Leído solo cuando de verdad se abre (no si la pantalla se cierra antes)
			if (marcar) withContext(Dispatchers.IO) { db.marcarLeidos(listOf(articulo.id)) }
		}
	}

	/** Lee seguidos en voz alta varios artículos (por ejemplo, todos los no leídos). */
	fun leerSeguidos(a: AppCompatActivity, titulo: String, lista: List<Articulo>, marcarLeidos: Boolean = true) {
		if (lista.isEmpty()) return a.avisar(a.getString(R.string.rss_nada_que_leer))
		a.lifecycleScope.launch {
			val uri = withContext(Dispatchers.IO) { Rss.archivo(a, "seguidos", Rss.htmlVarios(a, titulo, lista)) }
			// No se marcan todos al empezar: el lector marca como leídos los que se han llegado a escuchar
			a.startActivity(
				Intent(a, LectorActivity::class.java)
					.putExtra(LectorActivity.EXTRA_URI, uri.toString())
					.putExtra(LectorActivity.EXTRA_TITULO, titulo)
					.putExtra(LectorActivity.EXTRA_LEER_AL_ABRIR, true)
					.apply { if (marcarLeidos) putExtra(LectorActivity.EXTRA_SEGUIDOS, lista.map { it.id }.toLongArray()) }
			)
		}
	}

	/** Esquema de los enlaces de los titulares a su artículo: lectoruniversal-articulo:<id>. */
	const val ESQUEMA_ARTICULO = "lectoruniversal-articulo:"

	/** Lee seguidos solo los titulares (con su fuente y fecha); cada titular es un enlace a su artículo. */
	fun leerTitulares(a: AppCompatActivity, titulo: String, lista: List<Articulo>) {
		if (lista.isEmpty()) return a.avisar(a.getString(R.string.rss_nada_que_leer))
		a.lifecycleScope.launch {
			val uri = withContext(Dispatchers.IO) { Rss.archivo(a, "titulares", Rss.htmlTitulares(a, titulo, lista)) }
			a.startActivity(
				Intent(a, LectorActivity::class.java)
					.putExtra(LectorActivity.EXTRA_URI, uri.toString())
					.putExtra(LectorActivity.EXTRA_TITULO, titulo)
					.putExtra(LectorActivity.EXTRA_LEER_AL_ABRIR, true)
					.putExtra(EXTRA_LISTA, lista.map { it.id }.toLongArray())
			)
		}
	}

	/**
	 * Lee un enlace en la app: el texto de la página (como un artículo, sin
	 * menús ni publicidad), en el lector. Si la página no tiene texto que leer
	 * (un vídeo, un archivo, una web que no se deja), se abre en el navegador.
	 */
	fun leerEnlace(a: AppCompatActivity, url: String) {
		a.lifecycleScope.launch {
			val r = try {
				a.conEspera(a.getString(R.string.enlace_leer_aqui), a.getString(R.string.enlace_descargando)) { ArticuloCompleto.pagina(a, url) }
			} catch (e: kotlinx.coroutines.CancellationException) {
				// Cancelar: no se abre nada; si se cerró la pantalla, se para
				if (!isActive) throw e
				return@launch
			} catch (e: Exception) {
				null
			}
			if (r == null) {
				a.avisar(a.getString(R.string.enlace_sin_texto))
				abrirNavegador(a, url)
				return@launch
			}
			val (titulo, cuerpo) = r
			val html = buildString {
				append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>").append(escapar(titulo)).append("</title></head><body>")
				append("<h1>").append(escapar(titulo)).append("</h1>")
				append("<p>").append(escapar(runCatching { Uri.parse(url).host.orEmpty().removePrefix("www.") }.getOrDefault(""))).append("</p>")
				append(cuerpo)
				append("<p><a href=\"").append(escapar(url)).append("\">").append(escapar(a.getString(R.string.rss_enlace_original))).append("</a></p>")
				append("</body></html>")
			}
			val uri = withContext(Dispatchers.IO) { Rss.archivo(a, "enlace_" + Integer.toHexString(url.hashCode()), html) }
			a.startActivity(
				Intent(a, LectorActivity::class.java)
					.putExtra(LectorActivity.EXTRA_URI, uri.toString())
					.putExtra(LectorActivity.EXTRA_TITULO, titulo)
			)
		}
	}

	private fun escapar(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

	fun abrirNavegador(a: AppCompatActivity, url: String) {
		runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
			.onFailure { a.avisar(a.getString(R.string.no_disponible)) }
	}

	fun compartir(a: AppCompatActivity, articulo: Articulo) {
		val texto = listOf(articulo.titulo, articulo.enlace).filter { it.isNotBlank() }.joinToString("\n")
		a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, texto), a.getString(R.string.compartir)))
	}

	/** El libro de la biblioteca si el artículo ya se guardó (y sigue ahí). */
	fun enBiblioteca(a: AppCompatActivity, articulo: Articulo): Long? =
		articulo.enBiblioteca.takeIf { it > 0 && com.xebolax.lector.datos.BaseDatos.obtener(a).libro(it) != null }

	/** Guarda el artículo (completo si se puede) en la biblioteca principal; si ya estaba, lo abre. */
	fun guardarEnBiblioteca(a: AppCompatActivity, articulo: Articulo, alTerminar: () -> Unit = {}) {
		enBiblioteca(a, articulo)?.let { return com.xebolax.lector.lectura.Abiertos.abrirPantalla(a, it) }
		a.lifecycleScope.launch {
			a.conEspera(a.getString(R.string.rss_guardar_biblioteca)) {
				val fuente = withContext(Dispatchers.IO) { RssBaseDatos.obtener(a).fuente(articulo.fuente) }
				val contenido = if (Rss.hayQueCompletar(a, articulo, fuente))
					Rss.completar(a, articulo).takeIf { it.resultado == ArticuloCompleto.Resultado.COMPLETO }?.html ?: articulo.contenido
				else articulo.contenido
				withContext(Dispatchers.IO) { Rss.guardarEnBiblioteca(a, articulo, contenido) }
			}
			a.avisar(a.getString(R.string.rss_guardado_biblioteca))
			alTerminar()
		}
	}

	/** Pide otra vez el artículo completo a su web y dice cómo ha ido. */
	fun descargarCompleto(a: AppCompatActivity, articulo: Articulo, alCambiar: () -> Unit = {}) {
		a.lifecycleScope.launch {
			val r = a.conEspera(a.getString(R.string.rss_descargar_completo), a.getString(R.string.rss_descargando_articulo)) { Rss.completar(a, articulo.copy(completo = false)) }
			// El resultado en una ventana: se lee entero y el foco vuelve al artículo
			a.mensaje(a.getString(R.string.rss_descargar_completo), Rss.motivo(a, r))
			alCambiar()
		}
	}

	/** Escuchar el audio de un artículo (podcast) con el reproductor de la app, sin añadirlo a la biblioteca. */
	fun escuchar(a: AppCompatActivity, articulo: Articulo) {
		if (!articulo.esPodcast) return
		a.startActivity(
			Intent(a, com.xebolax.lector.audio.ReproductorActivity::class.java)
				.putExtra(com.xebolax.lector.audio.ReproductorActivity.EXTRA_AUDIO_URL, articulo.adjunto)
				.putExtra(com.xebolax.lector.audio.ReproductorActivity.EXTRA_AUDIO_TITULO, articulo.titulo)
				.putExtra(com.xebolax.lector.audio.ReproductorActivity.EXTRA_AUDIO_AUTOR, articulo.nombreFuente)
				.putExtra(EXTRA_ARTICULO, articulo.id)
		)
	}

	/**
	 * Acciones de un artículo (menú al mantener pulsado y acciones de TalkBack).
	 * guardado: si ya se sabe que está en la biblioteca (las listas lo calculan al cargar,
	 * para no consultar la base de datos con cada fila); null, se mira aquí.
	 */
	fun acciones(a: AppCompatActivity, articulo: Articulo, lista: () -> LongArray, guardado: Boolean? = null, alCambiar: () -> Unit = {}): List<Accion> {
		val db = RssBaseDatos.obtener(a)
		val r = mutableListOf<Accion>(
			a.getString(R.string.abrir) to { abrir(a, articulo, lista()) },
		)
		if (articulo.esPodcast) r += a.getString(R.string.rss_escuchar) to { escuchar(a, articulo) }
		r += (if (articulo.leido) a.getString(R.string.rss_marcar_no_leido) else a.getString(R.string.rss_marcar_leido)) to {
			enFondo(a, { db.marcarLeidos(listOf(articulo.id), !articulo.leido) }) {
				a.avisar(a.getString(if (articulo.leido) R.string.rss_marcado_no_leido else R.string.rss_marcado_leido))
				alCambiar()
			}
		}
		r += (if (articulo.favorito) a.getString(R.string.rss_quitar_favorito) else a.getString(R.string.rss_anadir_favorito)) to {
			enFondo(a, { db.marcarFavorito(articulo.id, !articulo.favorito) }) {
				a.avisar(a.getString(if (articulo.favorito) R.string.rss_quitado_favorito else R.string.rss_anadido_favorito))
				alCambiar()
			}
		}
		r += (if (articulo.masTarde) a.getString(R.string.rss_quitar_mas_tarde) else a.getString(R.string.rss_mas_tarde)) to {
			enFondo(a, { db.marcarMasTarde(articulo.id, !articulo.masTarde) }) {
				a.avisar(a.getString(if (articulo.masTarde) R.string.rss_quitado_mas_tarde else R.string.rss_anadido_mas_tarde))
				alCambiar()
			}
		}
		if (articulo.enlace.isNotBlank() && !articulo.esPodcast) r += a.getString(R.string.rss_descargar_completo) to { descargarCompleto(a, articulo, alCambiar) }
		if (articulo.enlace.isNotBlank()) r += a.getString(R.string.abrir_navegador) to {
			// Leerlo en la web cuenta como leído (si así está en Ajustes, Noticias)
			if (Rss.prefs(a).getBoolean("rss_marcar_al_abrir", true) && !articulo.leido) enFondo(a, { db.marcarLeidos(listOf(articulo.id)) }) { alCambiar() }
			abrirNavegador(a, articulo.enlace)
		}
		r += a.getString(R.string.compartir) to { compartir(a, articulo) }
		// Si ya está en la biblioteca, la acción es abrirlo (no volver a guardarlo)
		val yaGuardado = guardado ?: (enBiblioteca(a, articulo) != null)
		r += (if (yaGuardado) a.getString(R.string.rss_abrir_en_biblioteca) else a.getString(R.string.rss_guardar_biblioteca)) to {
			guardarEnBiblioteca(a, articulo, alCambiar)
		}
		r += a.getString(R.string.rss_a_la_papelera) to {
			enFondo(a, { db.marcarPapelera(listOf(articulo.id), true) }) {
				a.avisar(a.getString(R.string.rss_enviado_papelera))
				alCambiar()
			}
		}
		return r
	}
}
