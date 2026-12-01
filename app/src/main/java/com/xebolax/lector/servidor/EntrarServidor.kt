package com.xebolax.lector.servidor

import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.xebolax.lector.R
import com.xebolax.lector.ui.avisar
import com.xebolax.lector.ui.campoTexto
import com.xebolax.lector.ui.conEspera
import com.xebolax.lector.ui.conTeclado
import com.xebolax.lector.ui.dp
import com.xebolax.lector.ui.mensaje
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Entrar en un servidor de biblioteca con el correo y la contraseña. Antes de
 * mandar la contraseña sin cifrar (http://) se pregunta. Si los datos no
 * valen, se enseña el error y se vuelve a pedir, pero nunca se reintenta
 * solo: cada intento cuenta como fallido en el servidor (a los 5 seguidos
 * hay que esperar y a los 11 la cuenta se bloquea).
 *
 * correo y clave: si llegan los dos (de Añadir catálogo), se entra sin
 * preguntarlos. error: lo que dijo el servidor la vez anterior.
 */
fun AppCompatActivity.entrarEnServidor(
	cliente: ClienteServidor,
	nombre: String,
	correo: String = "",
	clave: String = "",
	error: String? = null,
	alEntrar: () -> Unit,
) {
	if (correo.isNotBlank() && clave.isNotEmpty() && error == null) {
		confirmarSinCifrar(cliente, nombre) { hacerEntrada(cliente, nombre, correo, clave, alEntrar) }
		return
	}
	val explicacion = TextView(this).apply {
		text = getString(R.string.srv_entrar_explicacion, nombre)
		setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
		// El error del servidor se lee al abrir la ventana
		if (error != null) accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
	}
	val (cCorreo, campoCorreo) = campoTexto(getString(R.string.srv_correo), correo)
	val (cClave, campoClave) = campoTexto(getString(R.string.contrasena))
	campoCorreo.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
	campoClave.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
	cClave.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
	val formulario = LinearLayout(this).apply {
		orientation = LinearLayout.VERTICAL
		val m = dp(this@entrarEnServidor, 20)
		setPadding(m, m / 2, m, 0)
		addView(explicacion)
		addView(cCorreo)
		addView(cClave)
	}
	val dialogo = MaterialAlertDialogBuilder(this)
		.setTitle(getString(R.string.opds_entrar_en, nombre))
		.setView(android.widget.ScrollView(this).apply { addView(formulario) })
		.setPositiveButton(R.string.opds_entrar, null)
		.setNegativeButton(R.string.cancelar, null)
		.show()
	dialogo.conTeclado(if (correo.isBlank()) campoCorreo else campoClave)
	// El error del servidor también en el campo de la contraseña: TalkBack lo lee al llegar a él
	if (error != null) {
		cClave.error = error
		campoClave.doAfterTextChanged { cClave.error = null }
	}
	dialogo.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
		val c = campoCorreo.text.toString().trim()
		val k = campoClave.text.toString()
		when {
			c.isBlank() -> {
				cCorreo.error = getString(R.string.srv_falta_correo)
				campoCorreo.requestFocus()
			}
			k.isEmpty() -> {
				cClave.error = getString(R.string.srv_falta_clave)
				campoClave.requestFocus()
			}
			else -> {
				dialogo.dismiss()
				confirmarSinCifrar(cliente, nombre) { hacerEntrada(cliente, nombre, c, k, alEntrar) }
			}
		}
	}
}

/** Con una dirección http:// la contraseña viajaría sin cifrar: se pregunta antes de mandarla. */
private fun AppCompatActivity.confirmarSinCifrar(cliente: ClienteServidor, nombre: String, seguir: () -> Unit) {
	if (!cliente.sinCifrar) return seguir()
	MaterialAlertDialogBuilder(this)
		.setTitle(R.string.srv_sin_cifrar_titulo)
		.setMessage(getString(R.string.srv_sin_cifrar, nombre))
		.setPositiveButton(R.string.srv_sin_cifrar_si) { _, _ -> seguir() }
		.setNegativeButton(R.string.cancelar, null)
		.show()
}

private fun AppCompatActivity.hacerEntrada(cliente: ClienteServidor, nombre: String, correo: String, clave: String, alEntrar: () -> Unit) {
	lifecycleScope.launch {
		try {
			val dispositivo = getString(R.string.srv_dispositivo, android.os.Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + android.os.Build.MODEL)
			conEspera(getString(R.string.opds_entrar_en, nombre), getString(R.string.opds_entrando)) { cliente.entrar(correo, clave, dispositivo) }
		} catch (e: CancellationException) {
			throw e
		} catch (e: ClienteServidor.ErrorServidor) {
			when (val d = e.decision) {
				// Datos que no valen: se dice y se vuelven a pedir (sin reintentar solos)
				is Interprete.Decision.Entrar -> entrarEnServidor(cliente, nombre, correo, "", d.texto ?: getString(R.string.srv_datos_no_validos), alEntrar)
				else -> mensaje(getString(R.string.opds_entrar_en, nombre), textoDe(d, getString(R.string.srv_no_se_pudo_entrar)))
			}
			return@launch
		} catch (e: Exception) {
			mensaje(getString(R.string.opds_entrar_en, nombre), getString(R.string.srv_sin_conexion))
			return@launch
		}
		avisar(getString(R.string.srv_dentro, nombre), mostrar = false)
		alEntrar()
	}
}

/** El texto de una decisión: el del servidor, o uno propio según lo que se estaba haciendo. */
fun android.content.Context.textoDe(d: Interprete.Decision, propio: String): String {
	val delServidor = when (d) {
		is Interprete.Decision.Entrar -> d.texto
		is Interprete.Decision.Politica -> d.texto
		is Interprete.Decision.Prohibido -> d.texto
		is Interprete.Decision.Esperar -> d.texto
		is Interprete.Decision.Mantenimiento -> d.texto
		is Interprete.Decision.NoEsta -> d.texto
		is Interprete.Decision.Fallo -> d.texto
		is Interprete.Decision.Corregir -> d.texto
		else -> null
	}
	val espera = when (d) {
		is Interprete.Decision.Esperar -> d.hasta
		is Interprete.Decision.Mantenimiento -> d.hasta
		else -> 0L
	}
	val base = delServidor ?: when (d) {
		is Interprete.Decision.Esperar -> getString(R.string.srv_espera)
		is Interprete.Decision.Mantenimiento -> getString(R.string.srv_mantenimiento)
		is Interprete.Decision.NoEsta -> getString(R.string.srv_no_esta)
		is Interprete.Decision.Prohibido -> getString(R.string.srv_prohibido)
		else -> propio
	}
	if (espera <= 0) return base
	val minutos = ((espera - System.currentTimeMillis() + 59_999) / 60_000).toInt().coerceAtLeast(1)
	return base + "\n\n" + getString(R.string.srv_volver_a_probar, resources.getQuantityString(R.plurals.minutos, minutos, minutos))
}
