package com.xebolax.lector.ia

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.xebolax.lector.R
import com.xebolax.lector.databinding.ActivitySimpleBinding
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.datos.Preferencias
import com.xebolax.lector.lectura.Abiertos
import com.xebolax.lector.modelo.Contenido
import com.xebolax.lector.modelo.Documento
import com.xebolax.lector.ui.PermisoAvisos
import com.xebolax.lector.ui.Sonidos
import com.xebolax.lector.ui.conEspera
import com.xebolax.lector.ui.configurarBarra
import com.xebolax.lector.ui.dp
import com.xebolax.lector.ui.elegirUno
import com.xebolax.lector.ui.encabezado
import com.xebolax.lector.ui.mensaje
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Describir todas las imágenes» de un libro, como en el Visor Universal de
 * Windows: dice cuántas hay, cuántas están ya descritas y cuántas faltan, avisa
 * de lo que supone (con IA en internet, que puede tener coste y depende de tu
 * cuota; con la IA del móvil, que puede tardar mucho) y, mientras trabaja,
 * cuenta el porcentaje, cuántas van y cuántas quedan. Detener (aquí o en la
 * notificación) para en cualquier momento; volver a empezar sigue por donde iba.
 */
class DescribirTodoActivity : AppCompatActivity() {

	companion object {
		const val EXTRA_LIBRO = "libro"

		fun abrir(c: Context, idLibro: Long) {
			c.startActivity(Intent(c, DescribirTodoActivity::class.java).putExtra(EXTRA_LIBRO, idLibro))
		}

		/** TalkBack dice el progreso cada 10 puntos de porcentaje o, como mucho, una vez por minuto (no a cada imagen). */
		private const val ENTRE_AVISOS = 60_000L
		private const val SALTO_AVISO = 10
	}

	private lateinit var b: ActivitySimpleBinding
	private val p by lazy { Preferencias(this) }
	private var idLibro = -1L
	private var doc: Documento? = null
	private lateinit var resumen: TextView
	private lateinit var aviso: TextView
	private lateinit var saltar: MaterialCheckBox
	private lateinit var pausa: MaterialButton
	private lateinit var boton: MaterialButton
	private lateinit var barra: LinearProgressIndicator
	/** Región viva: el progreso, de vez en cuando (ver ENTRE_AVISOS). */
	private lateinit var estado: TextView
	/** Lo de cada imagen (sin región viva): se lee al llegar con el dedo o deslizando. */
	private lateinit var detalle: TextView
	private lateinit var registro: TextView
	private var ultimoAviso = 0L
	private var ultimoPorcentaje = -100
	/** Se estaba mirando mientras trabajaba: al terminar se dice el resultado (una vez). */
	private var mirando = false

	private val oyente = ServicioDescribir.Oyente { pr -> if (pr.libro == idLibro || !pr.trabajando) mostrar(pr) }

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		b = ActivitySimpleBinding.inflate(layoutInflater)
		setContentView(b.root)
		configurarBarra(b.barra, getString(R.string.desc_lote_titulo))
		idLibro = intent.getLongExtra(EXTRA_LIBRO, -1)
		if (idLibro <= 0) return finish()
		construir()
		cargar()
	}

	/** Desde la notificación de otro libro: la pantalla pasa a ese libro. */
	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		val otro = intent.getLongExtra(EXTRA_LIBRO, -1)
		if (otro > 0 && otro != idLibro) {
			setIntent(intent)
			recreate()
		}
	}

	override fun onStart() {
		super.onStart()
		ServicioDescribir.registrar(oyente)
	}

	override fun onStop() {
		ServicioDescribir.desregistrar(oyente)
		super.onStop()
	}

	private fun texto(t: String = "", encabezado: Boolean = false): TextView = TextView(this).apply {
		text = t
		setTextAppearance(if (encabezado) com.google.android.material.R.style.TextAppearance_Material3_TitleLarge else com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
		setPadding(0, dp(this@DescribirTodoActivity, if (encabezado) 12 else 4), 0, dp(this@DescribirTodoActivity, 8))
		isFocusable = true
		if (encabezado) encabezado()
		b.contenido.addView(this)
	}

	private fun anchoCompleto() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

	private fun construir() {
		resumen = texto(getString(R.string.desc_lote_buscando))
		aviso = texto()
		saltar = MaterialCheckBox(this).apply {
			text = getString(R.string.desc_lote_saltar_con_texto)
			isChecked = p.saltarConTexto
			minimumHeight = dp(this@DescribirTodoActivity, 48)
			setOnCheckedChangeListener { _, marcada ->
				p.saltarConTexto = marcada
				recontar()
			}
		}
		b.contenido.addView(saltar, anchoCompleto())
		pausa = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
			minimumHeight = dp(this@DescribirTodoActivity, 48)
			setOnClickListener { elegirPausa() }
		}
		b.contenido.addView(pausa, anchoCompleto())
		ponerPausa()
		texto(getString(R.string.desc_lote_pausa_explicacion))
		boton = MaterialButton(this).apply {
			minimumHeight = dp(this@DescribirTodoActivity, 48)
			text = getString(R.string.desc_lote_empezar)
			isEnabled = false
			setOnClickListener { if (ServicioDescribir.trabajando()) ServicioDescribir.detener(this@DescribirTodoActivity) else confirmar() }
		}
		b.contenido.addView(boton, anchoCompleto().apply { topMargin = dp(this@DescribirTodoActivity, 8) })
		texto(getString(R.string.desc_lote_progreso_titulo), encabezado = true)
		// La barra es solo visual: el texto de debajo dice lo mismo (porcentaje, hechas y quedan)
		barra = LinearProgressIndicator(this).apply {
			max = 100
			importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
		}
		b.contenido.addView(barra, anchoCompleto().apply { topMargin = dp(this@DescribirTodoActivity, 8) })
		estado = texto(getString(R.string.desc_lote_listo)).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
		detalle = texto().apply { isVisible = false }
		texto(getString(R.string.desc_lote_resultado), encabezado = true)
		registro = texto(getString(R.string.desc_lote_sin_resultado))
	}

	private fun ponerPausa() {
		val s = p.pausaLote
		pausa.text = getString(R.string.desc_lote_pausa, resources.getQuantityString(R.plurals.segundos_n, s, s))
	}

	private fun elegirPausa() {
		val valores = listOf(0, 2, 5, 10, 15, 20, 30, 45, 60)
		elegirUno(getString(R.string.desc_lote_pausa_elegir), valores.map { resources.getQuantityString(R.plurals.segundos_n, it, it) }, valores.indexOf(p.pausaLote)) { i ->
			p.pausaLote = valores[i]
			ponerPausa()
		}
	}

	private fun cargar() {
		lifecycleScope.launch {
			val (tituloLibro, d) = try {
				conEspera(getString(R.string.desc_lote_titulo), getString(R.string.desc_lote_buscando)) {
					withContext(Dispatchers.IO) {
						val libro = BaseDatos.obtener(this@DescribirTodoActivity).libro(idLibro) ?: return@withContext "" to null
						libro.tituloVisible to (Abiertos.abrir(this@DescribirTodoActivity, libro, Abiertos.opciones(this@DescribirTodoActivity)) as? Contenido.Texto)?.documento
					}
				}
			} catch (e: CancellationException) {
				finish()
				throw e
			} catch (e: Exception) {
				"" to null
			}
			// El libro, como encabezado al principio (en la barra, con letra grande, se cortaría)
			if (tituloLibro.isNotBlank()) {
				val cabecera = texto(tituloLibro, encabezado = true)
				b.contenido.removeView(cabecera)
				b.contenido.addView(cabecera, 0)
			}
			if (d == null || Descripciones.imagenesDelLibro(d).isEmpty()) {
				mensaje(getString(R.string.desc_lote_titulo), getString(R.string.desc_lote_sin_imagenes)) { finish() }
				return@launch
			}
			doc = d
			val enLinea = Descripciones.esEnLinea(this@DescribirTodoActivity)
			val proveedor = AsistenteIA.elegir(this@DescribirTodoActivity)
			aviso.text = when {
				proveedor == null -> getString(R.string.desc_lote_sin_ia)
				enLinea -> getString(R.string.desc_lote_aviso_linea, AsistenteIA.nombre(this@DescribirTodoActivity, proveedor))
				else -> getString(R.string.desc_lote_aviso_local, AsistenteIA.nombre(this@DescribirTodoActivity, proveedor))
			}
			recontar()
			mostrar(ServicioDescribir.progreso)
			resumen.post { resumen.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
		}
	}

	/** Imágenes del libro, cuántas están ya descritas y cuántas faltan con lo elegido (en IO). */
	private fun pendientes(saltarConTexto: Boolean): Triple<Int, Int, Int> {
		val d = doc ?: return Triple(0, 0, 0)
		val ya = Descripciones.yaDescritas(this, idLibro)
		val todas = Descripciones.imagenesDelLibro(d)
		val descritas = todas.count { Descripciones.descrita(ya, it.first) }
		val faltan = todas.count { (ref, bloque) -> !Descripciones.descrita(ya, ref) && !(saltarConTexto && Descripciones.tieneTextoPropio(d, bloque)) }
		return Triple(todas.size, descritas, faltan)
	}

	private fun recontar() {
		val saltarConTexto = saltar.isChecked
		lifecycleScope.launch {
			val (total, descritas, faltan) = withContext(Dispatchers.IO) { pendientes(saltarConTexto) }
			val proveedor = AsistenteIA.elegir(this@DescribirTodoActivity)
			resumen.text = getString(R.string.desc_lote_resumen, total, descritas, faltan,
				proveedor?.let { AsistenteIA.nombre(this@DescribirTodoActivity, it) } ?: getString(R.string.desc_lote_ninguna_ia))
			if (!ServicioDescribir.trabajando()) boton.isEnabled = faltan > 0 && proveedor != null
		}
	}

	private fun confirmar() {
		lifecycleScope.launch {
			val proveedor = AsistenteIA.elegir(this@DescribirTodoActivity) ?: return@launch mensaje(getString(R.string.desc_lote_titulo), getString(R.string.desc_lote_sin_ia))
			val saltarConTexto = saltar.isChecked
			val (_, _, faltan) = withContext(Dispatchers.IO) { pendientes(saltarConTexto) }
			if (faltan == 0) return@launch mensaje(getString(R.string.desc_lote_titulo), getString(R.string.desc_lote_nada))
			val nombre = AsistenteIA.nombre(this@DescribirTodoActivity, proveedor)
			val texto = if (Descripciones.esEnLinea(this@DescribirTodoActivity)) resources.getQuantityString(R.plurals.desc_lote_confirmar_linea, faltan, faltan, nombre)
			else resources.getQuantityString(R.plurals.desc_lote_confirmar_local, faltan, faltan, nombre)
			MaterialAlertDialogBuilder(this@DescribirTodoActivity)
				.setTitle(R.string.desc_lote_titulo)
				.setMessage(texto)
				.setPositiveButton(R.string.desc_lote_empezar) { _, _ ->
					mirando = true
					ServicioDescribir.empezar(this@DescribirTodoActivity, idLibro, saltar.isChecked, p.pausaLote)
					// Sin permiso de avisos el progreso no se ve fuera de esta pantalla: se explica y se pide una vez
					PermisoAvisos.pedir(this@DescribirTodoActivity, R.string.desc_lote_permiso_avisos)
				}
				.setNegativeButton(R.string.cancelar, null)
				.show()
		}
	}

	/** Lo que había antes en pantalla (para saber cuándo termina un trabajo de otro libro). */
	private var otroTrabajando = false

	private fun mostrar(pr: ServicioDescribir.Progreso) {
		val propio = pr.libro == idLibro
		val otro = pr.trabajando && !propio
		boton.text = getString(if (pr.trabajando && propio) R.string.desc_lote_detener else R.string.desc_lote_empezar)
		if (pr.trabajando) boton.isEnabled = propio && !pr.deteniendo
		saltar.isEnabled = !pr.trabajando
		pausa.isEnabled = !pr.trabajando
		barra.isVisible = propio && pr.total > 0
		barra.setProgressCompat(if (propio) pr.porcentaje else 0, false)
		if (propio && pr.registro.isNotEmpty()) registro.text = pr.registro.joinToString("\n")
		if (pr.trabajando) {
			estado.isVisible = true
			detalle.isVisible = propio && pr.actual.isNotBlank()
			if (detalle.isVisible) detalle.text = getString(R.string.desc_lote_ahora, pr.actual) + if (pr.vuelta > 1) " " + getString(R.string.desc_lote_vuelta_dos) else ""
		}
		when {
			otro -> {
				otroTrabajando = true
				estado.text = getString(R.string.desc_lote_otro_libro, pr.titulo)
			}
			// Terminó el de otro libro: esta pantalla vuelve a estar libre
			otroTrabajando && !pr.trabajando -> {
				otroTrabajando = false
				estado.text = getString(R.string.desc_lote_listo)
				recontar()
			}
			propio && pr.deteniendo -> if (estado.text.toString() != getString(R.string.desc_lote_deteniendo)) estado.text = getString(R.string.desc_lote_deteniendo)
			propio && pr.trabajando -> ponerEstado(pr)
			propio && pr.final != null -> {
				ultimoPorcentaje = -100
				if (mirando) {
					mirando = false
					// El resultado se dice una vez, en la ventana; debajo queda en un texto sin región viva
					// (la región viva se oculta sin anunciar nada y vuelve al empezar otra vez)
					estado.isVisible = false
					detalle.text = pr.final
					detalle.isVisible = true
					Sonidos.sonar(this, Sonidos.Tipo.LISTO)
					mensaje(getString(R.string.desc_lote_titulo), pr.final)
				} else if (!detalle.isVisible || detalle.text.toString() != pr.final) {
					estado.isVisible = false
					detalle.text = pr.final
					detalle.isVisible = true
				}
				recontar()
			}
		}
		if (pr.trabajando && propio) mirando = true
	}

	/**
	 * El progreso en la región viva: TalkBack lo dice al empezar, cada 10 puntos de
	 * porcentaje y, entre medias, como mucho una vez por minuto. La barra y el
	 * detalle de cada imagen se ven siempre al día.
	 */
	private fun ponerEstado(pr: ServicioDescribir.Progreso) {
		if (!pr.trabajando || pr.libro != idLibro) return
		ViewCompat.setStateDescription(barra, getString(R.string.por_ciento_n, pr.porcentaje))
		val ahora = SystemClock.elapsedRealtime()
		val toca = pr.total == 0 || ultimoPorcentaje < 0 || pr.porcentaje >= ultimoPorcentaje + SALTO_AVISO || pr.porcentaje == 100 || ahora - ultimoAviso >= ENTRE_AVISOS
		if (!toca) return
		val texto = if (pr.total == 0) getString(R.string.desc_lote_preparando)
		else getString(R.string.desc_lote_progreso, pr.hechas, pr.total, pr.porcentaje, pr.quedan)
		if (estado.text.toString() == texto) return
		ultimoAviso = ahora
		if (pr.total > 0) ultimoPorcentaje = pr.porcentaje
		estado.text = texto
	}
}
