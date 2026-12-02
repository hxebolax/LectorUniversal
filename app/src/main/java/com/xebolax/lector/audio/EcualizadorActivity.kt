package com.xebolax.lector.audio

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.xebolax.lector.R
import com.xebolax.lector.audio.AjustesEcualizador.Ambito
import com.xebolax.lector.databinding.ActivitySimpleBinding
import com.xebolax.lector.ui.avisar
import com.xebolax.lector.ui.configurarBarra
import com.xebolax.lector.ui.dp
import com.xebolax.lector.ui.elegirUno
import com.xebolax.lector.ui.encabezado
import com.xebolax.lector.ui.pedirTexto

/**
 * El ecualizador de 10 bandas (Ajustes, Audio; también desde el menú del
 * reproductor): encenderlo o apagarlo, elegir el ajuste en uso (1, 2 o 3),
 * cambiar sus bandas, ponerle nombre, cargar una curva ya hecha y elegir qué
 * ajuste usa cada clase de audio. Todo se oye al momento.
 *
 * Cada banda es una sola parada para TalkBack: «31 hercios, más 3 decibelios,
 * control deslizante»; deslizar arriba o abajo cambia exactamente 1 decibelio.
 */
class EcualizadorActivity : AppCompatActivity() {

	companion object {
		fun abrir(c: Context) = c.startActivity(Intent(c, EcualizadorActivity::class.java))
	}

	private lateinit var b: ActivitySimpleBinding
	private lateinit var interruptor: MaterialSwitch
	private lateinit var botonEnUso: MaterialButton
	private lateinit var tituloBandas: TextView
	private lateinit var compensar: MaterialSwitch
	private val barras = ArrayList<SeekBar>()
	private lateinit var barraPrevio: SeekBar
	private val botonesAmbito = LinkedHashMap<Ambito, MaterialButton>()
	private lateinit var detalles: LinearLayout

	/**
	 * El ajuste que se ve y se cambia: al abrir, el que suena ahora (puede ser
	 * el fijo de la radio o de los podcasts) o, si no suena ninguno, el que está en uso.
	 */
	private var editado = 1
	private lateinit var botonEditado: MaterialButton

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		b = ActivitySimpleBinding.inflate(layoutInflater)
		setContentView(b.root)
		configurarBarra(b.barra, getString(R.string.eq_titulo))
		editado = savedInstanceState?.getInt("editado", 0)?.takeIf { it in 1..AjustesEcualizador.AJUSTES }
			?: AjustesEcualizador.ajusteSonando(this) ?: AjustesEcualizador.enUso(this)
		val c = b.contenido

		c.addView(texto(getString(R.string.eq_explicacion)))
		interruptor = MaterialSwitch(this).apply {
			text = getString(R.string.eq_activar)
			minHeight = 48.dp
			isChecked = AjustesEcualizador.activo(this@EcualizadorActivity)
			setOnCheckedChangeListener { _, si ->
				AjustesEcualizador.ponerActivo(this@EcualizadorActivity, si)
				aplicar()
				mostrarDetalles()
			}
		}
		c.addView(interruptor, ancho())

		detalles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		c.addView(detalles, ancho())
		val d = detalles

		botonEnUso = boton { elegirEnUso() }
		d.addView(botonEnUso, ancho())

		tituloBandas = encabezadoDe("")
		d.addView(tituloBandas, ancho())
		botonEditado = boton { elegirEditado() }
		d.addView(botonEditado, ancho())
		for (i in Ecualizador.FRECUENCIAS.indices) {
			val (fila, barra) = deslizador(Ecualizador.nombreBanda(this, i)) { v ->
				val bandas = AjustesEcualizador.bandas(this, editado)
				bandas[i] = v
				AjustesEcualizador.ponerBandas(this, editado, bandas)
				aplicar()
			}
			barras += barra
			d.addView(fila, ancho())
		}
		val (filaPrevio, previo) = deslizador(getString(R.string.eq_previo)) { v ->
			AjustesEcualizador.ponerPrevio(this, editado, v)
			aplicar()
		}
		barraPrevio = previo
		d.addView(filaPrevio, ancho())
		compensar = MaterialSwitch(this).apply {
			text = getString(R.string.eq_compensar)
			minHeight = 48.dp
			isChecked = AjustesEcualizador.compensar(this@EcualizadorActivity)
			setOnCheckedChangeListener { _, si ->
				AjustesEcualizador.ponerCompensar(this@EcualizadorActivity, si)
				aplicar()
			}
		}
		d.addView(compensar, ancho())
		d.addView(boton(getString(R.string.eq_cargar_curva)) { cargarCurva() }, ancho())
		d.addView(boton(getString(R.string.eq_renombrar)) { renombrar() }, ancho())
		d.addView(boton(getString(R.string.eq_a_cero)) { aCero() }, ancho())
		// El del sistema, si el móvil tiene uno (se suma al nuestro: mejor usar uno de los dos)
		val delSistema = Intent(android.media.audiofx.AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
			.putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, ControlAudio.jugador?.audioSessionId ?: 0)
			.putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, packageName)
			.putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC)
		if (delSistema.resolveActivity(packageManager) != null) {
			d.addView(boton(getString(R.string.eq_del_sistema)) { runCatching { startActivity(delSistema) } }, ancho())
		}

		d.addView(encabezadoDe(getString(R.string.eq_por_clase)), ancho())
		d.addView(texto(getString(R.string.eq_por_clase_explicacion)))
		for (a in Ambito.entries) {
			val boton = boton { elegirAmbito(a) }
			botonesAmbito[a] = boton
			d.addView(boton, ancho())
		}
		mostrar()
	}

	override fun onSaveInstanceState(estado: Bundle) {
		super.onSaveInstanceState(estado)
		estado.putInt("editado", editado)
	}

	private fun ancho() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 4.dp }

	private fun texto(t: String) = TextView(this).apply {
		text = t
		setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
		setPadding(0, 8.dp, 0, 8.dp)
	}

	private fun encabezadoDe(t: String) = TextView(this).apply {
		text = t
		setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
		setPadding(0, 16.dp, 0, 8.dp)
		encabezado()
	}

	private fun boton(t: String = "", alPulsar: () -> Unit) = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
		text = t
		isAllCaps = false
		setOnClickListener { alPulsar() }
	}

	/** El valor dicho y escrito: «más 3 decibelios», «0 decibelios», «menos 6 decibelios». */
	private fun valor(v: Int): String = when {
		v > 0 -> resources.getQuantityString(R.plurals.eq_mas, v, v)
		v < 0 -> resources.getQuantityString(R.plurals.eq_menos, -v, -v)
		else -> getString(R.string.eq_cero)
	}

	/**
	 * Un deslizador de −12 a +12 dB con su nombre encima. Para TalkBack, una
	 * sola parada (la barra) que dice el nombre y el valor con su unidad.
	 */
	private fun deslizador(nombre: String, alCambiar: (Int) -> Unit): Pair<View, SeekBar> {
		val fila = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		val etiqueta = TextView(this).apply {
			setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
			importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
		}
		val barra = SeekBar(this).apply {
			max = Ecualizador.MAX_DB * 2
			contentDescription = nombre
			minimumHeight = 48.dp
		}
		fun pintar(v: Int) {
			etiqueta.text = getString(R.string.eq_banda_valor, nombre, valor(v))
		}
		barra.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
			override fun onProgressChanged(s: SeekBar, progreso: Int, delUsuario: Boolean) {
				val v = progreso - Ecualizador.MAX_DB
				pintar(v)
				if (delUsuario) alCambiar(v)
			}

			override fun onStartTrackingTouch(s: SeekBar) {}
			override fun onStopTrackingTouch(s: SeekBar) {}
		})
		ViewCompat.setAccessibilityDelegate(barra, object : AccessibilityDelegateCompat() {
			override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
				super.onInitializeAccessibilityNodeInfo(host, info)
				info.stateDescription = valor(barra.progress - Ecualizador.MAX_DB)
			}

			override fun performAccessibilityAction(host: View, accion: Int, argumentos: Bundle?): Boolean {
				val nuevo = when (accion) {
					AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> barra.progress + 1
					AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> barra.progress - 1
					else -> return super.performAccessibilityAction(host, accion, argumentos)
				}.coerceIn(0, barra.max)
				if (nuevo != barra.progress) {
					barra.progress = nuevo
					alCambiar(nuevo - Ecualizador.MAX_DB)
					host.announceForAccessibility(valor(nuevo - Ecualizador.MAX_DB))
				}
				return true
			}
		})
		fila.addView(etiqueta)
		// 48 dp de alto para tocarla bien (la barra sola mide menos)
		fila.addView(barra, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 48.dp))
		pintar(0)
		return fila to barra
	}

	/** Pone en pantalla lo guardado. */
	private fun mostrar() {
		val n = editado
		val nombre = AjustesEcualizador.nombre(this, n)
		botonEnUso.text = getString(R.string.eq_en_uso, AjustesEcualizador.nombre(this, AjustesEcualizador.enUso(this)))
		// Si lo que suena usa este ajuste, se dice (los cambios se oyen); si no, también, para no cambiar uno sin oírlo
		val sonando = AjustesEcualizador.ajusteSonando(this)
		tituloBandas.text = when {
			sonando == n -> getString(R.string.eq_bandas_de_sonando, nombre)
			else -> getString(R.string.eq_bandas_de, nombre)
		}
		botonEditado.text = getString(R.string.eq_cambiar_otro, nombre)
		val bandas = AjustesEcualizador.bandas(this, n)
		barras.forEachIndexed { i, s -> s.progress = bandas[i] + Ecualizador.MAX_DB }
		barraPrevio.progress = AjustesEcualizador.previo(this, n) + Ecualizador.MAX_DB
		for ((a, boton) in botonesAmbito) boton.text = getString(R.string.eq_ambito_boton, getString(a.nombre), nombreAmbito(AjustesEcualizador.ambito(this, a)))
		mostrarDetalles()
	}

	/** Apagado, lo demás no se ve (no hace nada). */
	private fun mostrarDetalles() {
		detalles.isVisible = interruptor.isChecked
	}

	private fun aplicar() = AjustesEcualizador.aplicar(this)

	private fun nombres() = (1..AjustesEcualizador.AJUSTES).map { AjustesEcualizador.nombre(this, it) }

	private fun elegirEnUso() {
		elegirUno(getString(R.string.eq_elegir_en_uso), nombres(), AjustesEcualizador.enUso(this) - 1) { i ->
			AjustesEcualizador.ponerEnUso(this, i + 1)
			// El que pasa a estar en uso es el que se ve y se cambia
			editado = i + 1
			aplicar()
			mostrar()
			avisar(getString(R.string.eq_en_uso, AjustesEcualizador.nombre(this, i + 1)), mostrar = false)
		}
	}

	/** Ver y cambiar las bandas de otro ajuste, sin cambiar cuál está en uso. */
	private fun elegirEditado() {
		elegirUno(getString(R.string.eq_elegir_editado), nombres(), editado - 1) { i ->
			editado = i + 1
			mostrar()
			tituloBandas.post { tituloBandas.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
		}
	}

	private fun valoresAmbito() = listOf("general", "no") + (1..AjustesEcualizador.AJUSTES).map { it.toString() }

	private fun nombreAmbito(v: String): String = when (v) {
		"general" -> getString(R.string.eq_el_en_uso)
		"no" -> getString(R.string.eq_sin_ecualizador)
		else -> AjustesEcualizador.nombre(this, v.toIntOrNull() ?: 1)
	}

	private fun elegirAmbito(a: Ambito) {
		val valores = valoresAmbito()
		val actual = valores.indexOf(AjustesEcualizador.ambito(this, a)).coerceAtLeast(0)
		elegirUno(getString(a.nombre), valores.map { nombreAmbito(it) }, actual) { i ->
			AjustesEcualizador.ponerAmbito(this, a, valores[i])
			aplicar()
			mostrar()
		}
	}

	private fun cargarCurva() {
		val curvas = AjustesEcualizador.PREDEFINIDAS
		elegirUno(getString(R.string.eq_cargar_curva), curvas.map { getString(it.first) }, -1) { i ->
			AjustesEcualizador.ponerBandas(this, editado, curvas[i].second.copyOf())
			aplicar()
			mostrar()
			avisar(getString(R.string.eq_curva_cargada, getString(curvas[i].first), AjustesEcualizador.nombre(this, editado)), mostrar = false)
		}
	}

	private fun renombrar() {
		val n = editado
		pedirTexto(getString(R.string.eq_renombrar), getString(R.string.nombre), AjustesEcualizador.nombre(this, n)) { t ->
			AjustesEcualizador.ponerNombre(this, n, t)
			mostrar()
		}
	}

	private fun aCero() {
		AjustesEcualizador.ponerBandas(this, editado, IntArray(Ecualizador.FRECUENCIAS.size))
		AjustesEcualizador.ponerPrevio(this, editado, 0)
		aplicar()
		mostrar()
		avisar(getString(R.string.eq_puesto_a_cero), mostrar = false)
	}
}
