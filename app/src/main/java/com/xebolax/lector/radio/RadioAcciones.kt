package com.xebolax.lector.radio

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.xebolax.lector.R
import com.xebolax.lector.audio.ControlAudio
import com.xebolax.lector.ui.Accion
import com.xebolax.lector.ui.avisar
import com.xebolax.lector.ui.conEspera
import com.xebolax.lector.ui.copiar
import com.xebolax.lector.ui.elegir
import com.xebolax.lector.ui.mensaje
import com.xebolax.lector.ui.pedirTexto
import kotlinx.coroutines.launch

/**
 * Lo que se puede hacer con una emisora, una canción o una grabación. Lo
 * usan las listas de la Radio (menú y acciones de TalkBack) y el reproductor,
 * para que todo se llame y funcione igual en todas partes.
 */
object RadioAcciones {

	/**
	 * Acciones de una emisora. Los textos cambian según el estado («Quitar de
	 * favoritas» si ya lo es, «Detener la grabación» si se está grabando…).
	 * extra: las propias de la lista (mover a carpeta, orden, quitar del historial).
	 * esFavorita: si quien llama ya lo sabe (las listas, al dibujar cada fila); null = se consulta.
	 */
	fun deEmisora(a: AppCompatActivity, e: Emisora, lista: List<Emisora> = emptyList(), extra: List<Accion> = emptyList(), conEscuchar: Boolean = true, esFavorita: Boolean? = null): List<Accion> {
		val favorita = esFavorita ?: RadioBaseDatos.obtener(a).esFavorita(e.uuid)
		val r = mutableListOf<Accion>()
		if (conEscuchar) r += if (Radio.actual?.uuid == e.uuid) a.getString(R.string.radio_ir_reproductor) to { abrirReproductor(a) }
		else a.getString(R.string.radio_escuchar) to { Radio.escuchar(a, e, lista) }
		r += if (favorita) a.getString(R.string.radio_quitar_favorita) to { alternarFavorita(a, e) }
		else a.getString(R.string.radio_anadir_favorita) to { alternarFavorita(a, e) }
		r += extra
		r += if (ServicioGrabacion.grabandoEsta(e)) a.getString(R.string.radio_detener_grabacion) to {
			ServicioGrabacion.parar(a)
			a.avisar(a.getString(R.string.radio_grabacion_guardada))
		} else a.getString(R.string.radio_grabar) to { grabar(a, e) }
		r += a.getString(R.string.radio_despertar_con) to { (a as? RadioActivity)?.irA(RadioListaFragment.Modo.PROGRAMAR) { it.editarProgramacion(null, Programacion.DESPERTADOR, e) } ?: programarDesdeFuera(a, e) }
		r += a.getString(R.string.radio_canciones_emisora) to { canciones(a, e) }
		if (!e.propia) r += a.getString(R.string.radio_votar) to { votar(a, e) }
		r += a.getString(R.string.radio_info) to { informacion(a, e) }
		if (e.web.isNotBlank()) r += a.getString(R.string.abrir_navegador) to {
			runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.web))) }.onFailure { a.avisar(a.getString(R.string.no_disponible)) }
		}
		r += a.getString(R.string.compartir) to { Radio.compartir(a, Radio.textoCompartir(e)) }
		r += a.getString(R.string.radio_copiar_direccion) to { a.copiar(e.url) }
		r += a.getString(R.string.radio_acceso_directo) to {
			if (!Radio.accesoDirecto(a, e)) a.mensaje(a.getString(R.string.radio_acceso_directo), a.getString(R.string.radio_sin_accesos))
		}
		// Fuera de la Radio (reproductor, Portada) se abre la Radio con la ventana de editarla
		if (e.propia && favorita) r += a.getString(R.string.radio_editar) to {
			(a as? RadioActivity)?.anadirAMano(editar = e) ?: a.startActivity(Intent(a, RadioActivity::class.java)
				.setAction(RadioActivity.ACCION_EDITAR).putExtra(RadioActivity.EXTRA_EMISORA, e.json().toString()))
		}
		return r
	}

	fun abrirReproductor(a: AppCompatActivity) = a.startActivity(Intent(a, RadioReproductorActivity::class.java))

	fun alternarFavorita(a: AppCompatActivity, e: Emisora) {
		val ahora = Radio.alternarFavorita(a, e)
		a.avisar(a.getString(if (ahora) R.string.radio_anadida_favoritas else R.string.radio_quitada_favoritas, e.nombre))
	}

	/** Despertador pedido desde fuera de la sección (el reproductor): se abre Radio en Programar. */
	private fun programarDesdeFuera(a: AppCompatActivity, e: Emisora) {
		a.startActivity(Intent(a, RadioActivity::class.java).setAction(RadioActivity.ACCION_PROGRAMAR).putExtra(RadioActivity.EXTRA_EMISORA, e.json().toString()))
	}

	/** Grabar: hasta pararla o unos minutos. Se graba aparte, aunque se escuche otra cosa. */
	fun grabar(a: AppCompatActivity, e: Emisora) {
		val minutos = listOf(0, 5, 10, 15, 30, 60, 90, 120, 180)
		val nombres = minutos.map { if (it == 0) a.getString(R.string.radio_hasta_parar) else a.resources.getQuantityString(R.plurals.minutos_n, it, it) }
		fun empezar(m: Int) {
			val otra = ServicioGrabacion.grabando
			ServicioGrabacion.grabar(a, e, m)
			a.avisar(if (otra != null) a.getString(R.string.radio_grabacion_cambiada, otra.nombre, e.nombre) else a.getString(R.string.radio_grabando_x, e.nombre))
		}
		a.elegir(a.getString(R.string.radio_grabar_x, e.nombre), nombres.mapIndexed { i, n -> n to { empezar(minutos[i]) } } +
			(a.getString(R.string.radio_otra_duracion) to { pedirMinutos(a, a.getString(R.string.radio_grabar_x, e.nombre)) { empezar(it) } }))
	}

	/** Pide unos minutos cualesquiera (de 1 a 1440) con el teclado numérico. */
	fun pedirMinutos(a: AppCompatActivity, titulo: String, inicial: Int? = null, alElegir: (Int) -> Unit) {
		a.pedirTexto(titulo, a.getString(R.string.radio_minutos_pista), inicial?.toString().orEmpty(), teclado = com.xebolax.lector.ui.Teclado.NUMERO) { t ->
			val m = t.trim().replace(',', '.').toDoubleOrNull()?.toInt()
			if (m == null || m !in 1..1440) a.mensaje(titulo, a.getString(R.string.radio_minutos_no_valen))
			else alElegir(m)
		}
	}

	/** Una copia de la grabación donde se elija (Descargas, la tarjeta…), fuera de la carpeta de la app. */
	fun guardarCopia(a: AppCompatActivity, f: java.io.File, destino: Uri) {
		if (!f.exists()) return a.mensaje(a.getString(R.string.radio_grabaciones), a.getString(R.string.radio_grabacion_no_esta))
		a.lifecycleScope.launch {
			val ok = try {
				a.conEspera(a.getString(R.string.radio_guardar_copia), a.getString(R.string.radio_guardando_copia)) {
					kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
						a.contentResolver.openOutputStream(destino, "wt")?.use { s -> f.inputStream().use { it.copyTo(s, 256 * 1024) } } != null
					}
				}
			} catch (x: kotlinx.coroutines.CancellationException) {
				throw x
			} catch (x: Exception) {
				false
			}
			if (ok) a.avisar(a.getString(R.string.radio_copia_guardada), mostrar = true)
			else a.mensaje(a.getString(R.string.radio_guardar_copia), a.getString(R.string.error_exportar))
		}
	}

	/** Las canciones que han sonado en esta emisora (las que ella dice); al elegir una, sus acciones. */
	fun canciones(a: AppCompatActivity, e: Emisora) {
		val lista = RadioBaseDatos.obtener(a).canciones(e.uuid)
		if (lista.isEmpty()) return a.mensaje(a.getString(R.string.radio_canciones_emisora), a.getString(R.string.radio_sin_canciones_emisora))
		a.elegir(a.getString(R.string.radio_canciones_de, e.nombre), lista.map { c ->
			"${c.titulo}, ${cuando(c.fecha)}" to { a.elegir(c.titulo, deCancion(a, c.titulo)) }
		})
	}

	fun cuando(ms: Long): String = DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

	/** Acciones de una canción: buscarla, copiarla y compartirla. */
	fun deCancion(a: AppCompatActivity, titulo: String): List<Accion> = listOf(
		a.getString(R.string.radio_buscar_cancion) to { Radio.buscarCancion(a, titulo) },
		a.getString(R.string.radio_copiar_cancion) to { a.copiar(titulo) },
		a.getString(R.string.radio_compartir_cancion) to { Radio.compartir(a, titulo) },
	)

	fun votar(a: AppCompatActivity, e: Emisora) {
		a.lifecycleScope.launch {
			val r = runCatching { a.conEspera(a.getString(R.string.radio_votar), a.getString(R.string.radio_votando)) { RadioBrowser.votar(e.uuid) } }
				.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
			when {
				r.isFailure -> a.mensaje(a.getString(R.string.radio_votar), a.getString(R.string.radio_sin_directorio))
				r.getOrNull() == null -> a.avisar(a.getString(R.string.radio_votada, e.nombre))
				else -> a.mensaje(a.getString(R.string.radio_votar), a.getString(R.string.radio_voto_rechazado))
			}
		}
	}

	fun informacion(a: AppCompatActivity, e: Emisora) {
		val db = RadioBaseDatos.obtener(a)
		val escuchada = db.historial().firstOrNull { it.emisora.uuid == e.uuid }
		val lineas = listOfNotNull(
			e.paisLegible().takeIf { it.isNotBlank() }?.let { p -> a.getString(R.string.radio_info_pais, listOf(p, e.region).filter { it.isNotBlank() }.joinToString(", ")) },
			e.idioma.takeIf { it.isNotBlank() }?.let { a.getString(R.string.radio_info_idioma, it) },
			e.etiquetas.takeIf { it.isNotBlank() }?.let { a.getString(R.string.radio_info_generos, e.generos(10)) },
			e.calidad().takeIf { it.isNotBlank() }?.let { a.getString(R.string.radio_info_calidad, it) + if (e.hls) " (HLS)" else "" },
			if (!e.propia) a.getString(R.string.radio_info_votos, e.votos, e.clics) else a.getString(R.string.radio_info_propia),
			a.getString(R.string.radio_no_funciona).takeIf { !e.funciona },
			escuchada?.let { a.getString(R.string.radio_info_escuchada, it.veces, cuando(it.ultima), com.xebolax.lector.ui.tiempoCorto(it.segundos * 1000)) },
			e.web.takeIf { it.isNotBlank() }?.let { a.getString(R.string.radio_info_web, it) },
			a.getString(R.string.radio_info_direccion, e.url),
		)
		MaterialAlertDialogBuilder(a)
			.setTitle(e.nombre)
			.setMessage(lineas.joinToString("\n\n"))
			.setPositiveButton(R.string.aceptar, null)
			.show()
	}

	// --- Grabaciones ------------------------------------------------------------------------------

	fun escucharGrabacion(a: AppCompatActivity, g: Grabacion) {
		val f = java.io.File(g.archivo)
		if (!f.exists()) return a.mensaje(a.getString(R.string.radio_grabaciones), a.getString(R.string.radio_grabacion_no_esta))
		ControlAudio.externoPendiente = ControlAudio.Externo(
			// Tramo propio (antes caía dentro del de las emisoras); ver Emisora.idAudio
			id = -(5L shl 32) - g.id,
			titulo = f.nameWithoutExtension,
			autor = g.emisora,
			url = Uri.fromFile(f).toString(),
			posicionMs = 0,
			seccion = com.xebolax.lector.datos.Actividad.RADIO,
		)
		a.startActivity(Intent(a, com.xebolax.lector.audio.ReproductorActivity::class.java).putExtra(com.xebolax.lector.audio.ReproductorActivity.EXTRA_EXTERNO, true))
	}

	fun compartirGrabacion(a: AppCompatActivity, g: Grabacion) {
		val f = java.io.File(g.archivo)
		if (!f.exists()) return a.mensaje(a.getString(R.string.radio_grabaciones), a.getString(R.string.radio_grabacion_no_esta))
		val uri = androidx.core.content.FileProvider.getUriForFile(a, a.packageName + ".archivos", f)
		a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/*").putExtra(Intent.EXTRA_STREAM, uri)
			.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), a.getString(R.string.compartir)))
	}

	fun guardarEnBiblioteca(a: AppCompatActivity, g: Grabacion) {
		val f = java.io.File(g.archivo)
		if (!f.exists()) return a.mensaje(a.getString(R.string.radio_grabaciones), a.getString(R.string.radio_grabacion_no_esta))
		a.lifecycleScope.launch {
			// Copiar un audio largo a la biblioteca tarda: con espera y Cancelar
			val r = try {
				a.conEspera(a.getString(R.string.radio_guardar_biblioteca), a.getString(R.string.audio_guardando_biblioteca)) {
					com.xebolax.lector.biblioteca.Importador.anadirArchivos(a, listOf(Uri.fromFile(f)), null)
				}
			} catch (x: kotlinx.coroutines.CancellationException) {
				throw x
			} catch (x: Exception) {
				return@launch a.mensaje(a.getString(R.string.radio_guardar_biblioteca), a.getString(R.string.error_importar))
			}
			a.avisar(a.getString(if (r.anadidos.isNotEmpty()) R.string.radio_grabacion_en_biblioteca else R.string.radio_grabacion_ya_en_biblioteca))
		}
	}
}
