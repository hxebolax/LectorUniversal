package com.xebolax.lector.voz

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager

/**
 * El botón de reproducir con la app cerrada: el de los auriculares o el
 * Bluetooth, el gesto de reproducir de TalkBack o Jieshuo o los controles
 * multimedia del sistema. Android se lo manda a la última app que sonó; si fue
 * un libro leído en voz alta, se arranca ServicioVoz, que lo carga donde iba
 * y sigue leyendo (Media3 llama a su onPlaybackResumption), como hace @Voice.
 *
 * Media3 registra este receptor en la sesión de la voz (y en la del audio)
 * porque es el único de la app que atiende MEDIA_BUTTON. Con la app viva, el
 * botón llega directamente a la sesión que suena y esto no se usa.
 */
class BotonMultimedia : BroadcastReceiver() {

	companion object {
		/** Qué sonó por última vez: «voz» (un libro leído en voz alta) u otra cosa. */
		private const val ULTIMO = "ultimo_sonido"

		fun recordar(c: Context, voz: Boolean) {
			PreferenceManager.getDefaultSharedPreferences(c).edit().putString(ULTIMO, if (voz) "voz" else "audio").apply()
		}
	}

	override fun onReceive(c: Context, intent: Intent) {
		if (intent.action != Intent.ACTION_MEDIA_BUTTON) return
		@Suppress("DEPRECATION")
		val tecla = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return
		// Solo lo que pide sonar: reproducir, reproducir o pausar, y el botón único de los auriculares
		if (tecla.keyCode !in setOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)) return
		val prefs = PreferenceManager.getDefaultSharedPreferences(c)
		// Un libro leído en voz alta, y que haya uno que retomar (si no, el servicio arrancaría sin nada que hacer)
		if (prefs.getString(ULTIMO, "") != "voz" || prefs.getLong("voz_ultimo_libro", -1L) <= 0) return
		runCatching {
			ContextCompat.startForegroundService(c, Intent(intent).setComponent(ComponentName(c, ServicioVoz::class.java)))
		}
	}
}
