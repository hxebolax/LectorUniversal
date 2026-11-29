package com.xebolax.lector.paquete

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.xebolax.lector.R
import com.xebolax.lector.biblioteca.Importador
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.databinding.ActivitySimpleBinding
import com.xebolax.lector.lectura.Abiertos
import com.xebolax.lector.ui.Avance
import com.xebolax.lector.ui.Sonidos
import com.xebolax.lector.ui.avisar
import com.xebolax.lector.ui.conEspera
import com.xebolax.lector.ui.configurarBarra
import com.xebolax.lector.ui.dp
import com.xebolax.lector.ui.encabezado
import com.xebolax.lector.ui.mensaje
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Importar o exportar un paquete .vupaq (un libro con todo lo hecho en él,
 * el mismo formato que el Visor Universal de Windows).
 *
 * Importar: un resumen del paquete (un dato por línea), una casilla por cada
 * parte que trae (todas marcadas, con lo que lleva cada una) y «Llevar a donde
 * iba el paquete». Exportar: las mismas casillas con lo que tiene el libro, y
 * Guardar o Compartir (que es como se manda al ordenador).
 *
 * Todo lo lento va en la ventana de espera con Cancelar, contando por dónde va.
 */
class PaqueteActivity : AppCompatActivity() {

	companion object {
		private const val EXTRA_LIBRO = "libro"

		/** Abre el importador con un paquete que llegó de otra app o que se eligió. */
		fun importar(c: Context, uri: Uri) {
			c.startActivity(
				Intent(c, PaqueteActivity::class.java).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
					.apply { if (c !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
			)
		}

		/** Exportar un libro de la biblioteca. */
		fun exportar(c: Context, idLibro: Long) {
			c.startActivity(Intent(c, PaqueteActivity::class.java).putExtra(EXTRA_LIBRO, idLibro))
		}
	}

	private lateinit var b: ActivitySimpleBinding
	private var abierto: Paquete.Abierto? = null
	private val casillas = LinkedHashMap<Paquete.Parte, MaterialCheckBox>()
	private var llevar: MaterialCheckBox? = null
	private var archivoExportado: File? = null

	/** El paquete no trae el documento y el libro no está: se elige y se vuelve a importar con él. */
	private val elegirLibro = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
		if (uri == null) avisar(getString(R.string.paq_sin_libro_elegido))
		else lifecycleScope.launch {
			val id = try {
				Importador.anadirExterno(this@PaqueteActivity, uri)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				null
			}
			when {
				id == null -> mensaje(getString(R.string.paq_importar), getString(R.string.error_leer_archivo))
				// La pantalla se rehízo mientras se elegía (Android la cerró): se importa en cuanto vuelva a estar abierto el paquete
				abierto == null -> libroPendiente = id
				else -> hacerImportacion(id)
			}
		}
	}

	/** Libro elegido mientras el paquete se volvía a abrir (tras rehacerse la pantalla). */
	private var libroPendiente: Long? = null

	private val guardarComo = registerForActivityResult(ActivityResultContracts.CreateDocument(Paquete.MIME)) { uri ->
		val origen = archivoExportado?.takeIf { it.isFile }
		if (uri != null && origen == null) mensaje(getString(R.string.paq_exportar), getString(R.string.paq_vuelve_a_exportar))
		if (uri != null && origen != null) lifecycleScope.launch {
			val ok = runCatching {
				conEspera(getString(R.string.paq_exportar), getString(R.string.paq_guardando)) {
					withContext(Dispatchers.IO) {
						contentResolver.openOutputStream(uri, "wt")?.use { s -> origen.inputStream().use { it.copyTo(s, 256 * 1024) } } ?: error("")
					}
				}
			}.onFailure { if (it is CancellationException) throw it }.isSuccess
			if (ok) {
				// Ya está guardado donde se eligió: la copia de la caché (con el libro entero) sobra
				origen.delete()
				Sonidos.sonar(this@PaqueteActivity, Sonidos.Tipo.LISTO)
				mensaje(getString(R.string.paq_exportar), getString(R.string.paq_guardado)) { finish() }
			} else mensaje(getString(R.string.paq_exportar), getString(R.string.error_exportar))
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		b = ActivitySimpleBinding.inflate(layoutInflater)
		setContentView(b.root)
		archivoExportado = savedInstanceState?.getString("exportado")?.let { File(it) }
		guardado = savedInstanceState
		libroPendiente = savedInstanceState?.getLong("pendiente", -1L)?.takeIf { it > 0 }
		val idLibro = intent.getLongExtra(EXTRA_LIBRO, -1)
		if (idLibro > 0) {
			configurarBarra(b.barra, getString(R.string.paq_exportar))
			prepararExportar(idLibro)
		} else {
			configurarBarra(b.barra, getString(R.string.paq_importar))
			val uri = intent.data ?: return finish()
			prepararImportar(uri)
		}
	}

	override fun onSaveInstanceState(estado: Bundle) {
		super.onSaveInstanceState(estado)
		archivoExportado?.let { estado.putString("exportado", it.path) }
		// Lo elegido en las casillas (si Android cierra la pantalla mientras se elige el libro)
		if (casillas.isNotEmpty()) estado.putStringArrayList("partes", ArrayList(elegidas().map { it.name }))
		llevar?.let { estado.putBoolean("llevar", it.isChecked) }
		libroPendiente?.let { estado.putLong("pendiente", it) }
	}

	/** Lo que había marcado antes de rehacerse la pantalla. */
	private var guardado: Bundle? = null

	override fun onDestroy() {
		abierto?.let { a ->
			a.close()
			a.archivo.delete()
		}
		super.onDestroy()
	}

	// --- Piezas de la pantalla ---------------------------------------------------------------

	private fun texto(t: String, encabezado: Boolean = false): TextView = TextView(this).apply {
		text = t
		setTextAppearance(if (encabezado) com.google.android.material.R.style.TextAppearance_Material3_TitleLarge else com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
		setPadding(0, dp(this@PaqueteActivity, if (encabezado) 8 else 4), 0, dp(this@PaqueteActivity, 8))
		isFocusable = true
		if (encabezado) encabezado()
		b.contenido.addView(this)
	}

	private fun casilla(t: String, marcada: Boolean = true): MaterialCheckBox = MaterialCheckBox(this).apply {
		text = t
		isChecked = marcada
		minimumHeight = dp(this@PaqueteActivity, 48)
		setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
		b.contenido.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
	}

	private fun boton(t: String, alPulsar: () -> Unit): MaterialButton = MaterialButton(this).apply {
		text = t
		minimumHeight = dp(this@PaqueteActivity, 48)
		setOnClickListener { alPulsar() }
		b.contenido.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
			topMargin = dp(this@PaqueteActivity, 8)
		})
	}

	private fun nombreParte(p: Paquete.Parte, cuenta: String?) = getString(p.nombre) + (cuenta?.let { " ($it)" } ?: "")

	private fun elegidas(): Set<Paquete.Parte> = casillas.filterValues { it.isChecked }.keys

	// --- Importar ----------------------------------------------------------------------------

	private fun prepararImportar(uri: Uri) {
		lifecycleScope.launch {
			val a = try {
				conEspera(getString(R.string.paq_importar), getString(R.string.paq_abriendo)) { Paquete.abrir(this@PaqueteActivity, uri) }
			} catch (e: CancellationException) {
				finish()
				throw e
			} catch (e: Exception) {
				Sonidos.sonar(this@PaqueteActivity, Sonidos.Tipo.ERROR)
				mensaje(getString(R.string.paq_importar), e.message ?: getString(R.string.paq_no_se_lee)) { finish() }
				return@launch
			}
			abierto = a
			val (resumen, cuentas) = withContext(Dispatchers.IO) {
				Paquete.descripcion(this@PaqueteActivity, a) to a.partes.associateWith { Paquete.recuento(this@PaqueteActivity, a, it) }
			}
			texto(a.manifiesto.titulo.ifBlank { a.manifiesto.nombre }, encabezado = true)
			val primero = texto(resumen)
			texto(getString(R.string.paq_que_importar), encabezado = true)
			for (p in a.partes) casillas[p] = casilla(nombreParte(p, cuentas[p]))
			if (Paquete.Parte.LECTURA in a.partes) {
				val l = casilla(getString(R.string.paq_llevar_posicion))
				llevar = l
				casillas[Paquete.Parte.LECTURA]?.setOnCheckedChangeListener { _, marcada -> l.isEnabled = marcada }
			}
			boton(getString(R.string.paq_importar_boton)) {
				if (elegidas().isEmpty()) avisar(getString(R.string.paq_nada_elegido), mostrar = true) else hacerImportacion(null)
			}
			boton(getString(R.string.cancelar)) { finish() }
			// Las casillas como estaban antes de rehacerse la pantalla
			guardado?.getStringArrayList("partes")?.let { marcadas -> casillas.forEach { (p, c) -> c.isChecked = p.name in marcadas } }
			guardado?.takeIf { it.containsKey("llevar") }?.let { g -> llevar?.isChecked = g.getBoolean("llevar") }
			llevar?.isEnabled = casillas[Paquete.Parte.LECTURA]?.isChecked == true
			// El foco empieza en el resumen
			primero.post { primero.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
			libroPendiente?.let {
				libroPendiente = null
				hacerImportacion(it)
			}
		}
	}

	private fun hacerImportacion(libroElegido: Long?) {
		val a = abierto ?: return
		val partes = elegidas()
		val llevarPosicion = llevar?.let { it.isChecked && it.isEnabled } ?: false
		lifecycleScope.launch {
			val avance = Avance()
			val resumen = try {
				conEspera(getString(R.string.paq_importar), getString(R.string.paq_importando), avance) {
					Paquete.importar(this@PaqueteActivity, a, partes, llevarPosicion, libroElegido) { avance.decir(it) }
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Paquete.FaltaLibro) {
				libroPendiente = null
				MaterialAlertDialogBuilder(this@PaqueteActivity)
					.setTitle(R.string.paq_importar)
					.setMessage(getString(R.string.paq_falta_libro, e.nombre))
					.setPositiveButton(R.string.paq_elegir_libro) { _, _ -> elegirLibro.launch(arrayOf("*/*")) }
					.setNegativeButton(R.string.cancelar, null)
					.show()
				return@launch
			} catch (e: Exception) {
				Sonidos.sonar(this@PaqueteActivity, Sonidos.Tipo.ERROR)
				mensaje(getString(R.string.paq_importar), e.message ?: getString(R.string.paq_no_se_lee))
				return@launch
			}
			Sonidos.sonar(this@PaqueteActivity, Sonidos.Tipo.LISTO)
			// El resumen se dice una vez, en la ventana (no en bucle)
			MaterialAlertDialogBuilder(this@PaqueteActivity)
				.setTitle(R.string.paq_importado)
				.setMessage(getString(R.string.paq_importado_x, resumen.frase(this@PaqueteActivity)))
				.setPositiveButton(R.string.paq_abrir_libro) { _, _ ->
					Abiertos.abrirPantalla(this@PaqueteActivity, resumen.libro)
					finish()
				}
				.setNegativeButton(R.string.cerrar) { _, _ -> finish() }
				.setOnCancelListener { finish() }
				.show()
		}
	}

	// --- Exportar ----------------------------------------------------------------------------

	private fun prepararExportar(idLibro: Long) {
		lifecycleScope.launch {
			val datos = withContext(Dispatchers.IO) {
				val db = BaseDatos.obtener(this@PaqueteActivity)
				db.libro(idLibro)?.let { it to Paquete.contenidos(this@PaqueteActivity, it) }
			} ?: return@launch finish()
			val (libro, c) = datos
			val r = resources
			texto(libro.tituloVisible, encabezado = true)
			val primero = texto(getString(R.string.paq_explicacion_exportar))
			texto(getString(R.string.paq_que_exportar), encabezado = true)
			casillas[Paquete.Parte.DOCUMENTO] = casilla(getString(R.string.paq_parte_documento))
			if (!libro.audio) {
				casillas[Paquete.Parte.LECTURA] = casilla(nombreParte(Paquete.Parte.LECTURA, getString(R.string.paq_por_ciento, c.progreso)))
				casillas[Paquete.Parte.ANOTACIONES] = casilla(nombreParte(Paquete.Parte.ANOTACIONES, listOf(
					r.getQuantityString(R.plurals.paq_marcadores, c.marcadores, c.marcadores), r.getQuantityString(R.plurals.paq_notas, c.notas, c.notas),
					r.getQuantityString(R.plurals.paq_resaltados, c.resaltados, c.resaltados),
				).joinToString(", ")))
				casillas[Paquete.Parte.DESCRIPCIONES] = casilla(nombreParte(Paquete.Parte.DESCRIPCIONES, r.getQuantityString(R.plurals.paq_descripciones, c.descripciones, c.descripciones)))
			}
			casillas[Paquete.Parte.PRONUNCIACION] = casilla(nombreParte(Paquete.Parte.PRONUNCIACION, r.getQuantityString(R.plurals.paq_reglas, c.reglas, c.reglas)))
			if (c.correcciones) casillas[Paquete.Parte.CORRECCIONES] = casilla(getString(R.string.paq_parte_correcciones))
			boton(getString(R.string.paq_guardar_en)) { crear(libro.id, libro.tituloVisible, compartir = false) }
			boton(getString(R.string.paq_compartir)) { crear(libro.id, libro.tituloVisible, compartir = true) }
			primero.post { primero.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
		}
	}

	private fun crear(idLibro: Long, titulo: String, compartir: Boolean) {
		val partes = elegidas()
		if (partes.isEmpty()) return avisar(getString(R.string.paq_nada_elegido), mostrar = true)
		lifecycleScope.launch {
			val avance = Avance()
			val (archivo, resumen) = try {
				conEspera(getString(R.string.paq_exportar), getString(R.string.paq_creando), avance) {
					Paquete.exportar(this@PaqueteActivity, idLibro, partes) { avance.decir(it) }
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				Sonidos.sonar(this@PaqueteActivity, Sonidos.Tipo.ERROR)
				mensaje(getString(R.string.paq_exportar), e.message ?: getString(R.string.error_exportar))
				return@launch
			}
			archivoExportado = archivo
			if (compartir) {
				val uri = FileProvider.getUriForFile(this@PaqueteActivity, "$packageName.archivos", archivo)
				val i = Intent(Intent.ACTION_SEND).setType(Paquete.MIME)
					.putExtra(Intent.EXTRA_STREAM, uri)
					.putExtra(Intent.EXTRA_SUBJECT, titulo)
					.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
				i.clipData = android.content.ClipData.newRawUri(archivo.name, uri)
				startActivity(Intent.createChooser(i, getString(R.string.paq_compartir)))
			} else guardarComo.launch(archivo.name)
		}
	}
}
