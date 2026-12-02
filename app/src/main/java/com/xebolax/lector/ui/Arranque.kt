package com.xebolax.lector.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.xebolax.lector.actualizaciones.GestorActualizaciones
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.datos.Preferencias
import com.xebolax.lector.lectura.Abiertos
import java.util.WeakHashMap

/**
 * Dónde se abre la app (Ajustes, Portada y secciones): en la Portada, en la
 * última sección que usaste o siempre en una (Biblioteca, Podcasts…). Y qué
 * hace Atrás en esa sección: salir de la app o ir a la Portada.
 *
 * Al tocar el icono, la Portada mira el ajuste y, si toca, abre la sección y
 * se cierra; las tareas de inicio (buscar actualizaciones, revisar carpetas,
 * abrir el último libro…) las hace entonces la sección, que es la que se ve.
 * Además, al mantener pulsado el icono salen accesos directos a cada sección.
 */
object Arranque {
	/** En el acceso directo de una sección: cuál abrir. */
	const val EXTRA_SECCION = "com.xebolax.lector.SECCION"
	private const val ALIAS = "com.xebolax.lector.ui.PrincipalActivity"

	/** La Portada abrió una sección al arrancar: le toca a ella hacer las tareas de inicio. */
	@Volatile
	private var pendiente = false
	/** …y, si se arrancó desde el icono, abrir el último libro (si así se eligió). */
	@Volatile
	private var desdeIconoPendiente = false

	/** Las tareas de inicio ya se hicieron en este proceso. */
	@Volatile
	private var hechas = false

	/** La sección de cada pantalla abierta (para saber en cuál se pulsa Atrás). */
	private val secciones = WeakHashMap<Activity, Seccion>()

	private fun prefs(c: Context) = androidx.preference.PreferenceManager.getDefaultSharedPreferences(c)

	/** La sección en la que empieza la app, o null para la Portada. */
	fun inicio(c: Context): Seccion? {
		val modo = prefs(c).getString("seccion_inicio", "portada").orEmpty()
		val s = when (modo) {
			"portada" -> null
			"ultima" -> prefs(c).getString("ultima_seccion", null)?.let { n -> Seccion.entries.firstOrNull { it.name == n } }
			else -> Seccion.entries.firstOrNull { it.name.equals(modo, ignoreCase = true) }
		}
		return s?.takeIf { it != Seccion.PORTADA }
	}

	/** ¿Atrás en la sección de inicio sale de la app (y no va a la Portada)? */
	private fun atrasSale(c: Context) = prefs(c).getString("atras_inicio", "salir") == "salir"

	/**
	 * La sección a la que ir al abrir la Portada con este intent: la de un
	 * acceso directo o, desde el icono, la de Ajustes. null: se queda en la Portada.
	 */
	fun destino(c: Context, intent: Intent?): Seccion? {
		intent?.getStringExtra(EXTRA_SECCION)?.let { n -> return Seccion.entries.firstOrNull { it.name == n }?.takeIf { it != Seccion.PORTADA } }
		if (intent?.action != Intent.ACTION_MAIN || intent.hasCategory(Intent.CATEGORY_LAUNCHER).not()) return null
		return inicio(c)
	}

	/** La Portada abre la sección al arrancar (y se cierra). */
	fun irA(a: AppCompatActivity, s: Seccion, desdeIcono: Boolean) {
		pendiente = true
		desdeIconoPendiente = desdeIcono
		a.abrirSeccion(s)
		a.finish()
		@Suppress("DEPRECATION")
		a.overridePendingTransition(0, 0)
	}

	/** Lo llama cada sección al montar su menú lateral: recuerda cuál es y, si arrancó la app, hace las tareas de inicio. */
	fun alMontar(a: AppCompatActivity, s: Seccion, actualizaciones: GestorActualizaciones) {
		secciones[a] = s
		if (pendiente && s != Seccion.PORTADA) {
			pendiente = false
			tareas(a, actualizaciones, desdeIconoPendiente)
		}
	}

	/** La última sección que se ha visto (para «Abrir en la última que usaste»). */
	fun alVer(c: Context, s: Seccion) {
		if (prefs(c).getString("ultima_seccion", null) != s.name) prefs(c).edit().putString("ultima_seccion", s.name).apply()
	}

	/**
	 * Atrás en la pantalla principal de una sección: si es la de inicio y se
	 * abrió al arrancar (no hay nada debajo), sale de la app si así se eligió.
	 */
	fun saleAlVolver(a: Activity): Boolean {
		val s = secciones[a] ?: return false
		return a.isTaskRoot && atrasSale(a) && inicio(a) == s
	}

	/** Las tareas de cada arranque, en la primera pantalla que se ve (la Portada o la sección de inicio). */
	fun tareas(a: AppCompatActivity, actualizaciones: GestorActualizaciones, desdeIcono: Boolean) {
		// Cada vez que se abre desde el icono; una Portada nueva al volver a ella desde la sección de inicio no las repite
		if (hechas && !desdeIcono) return
		hechas = true
		actualizaciones.alIniciar()
		TareasInicio.alAbrir(a)
		// ¿Se cerró la app por un fallo la última vez? Ofrecer enviarlo (lo envías tú)
		com.xebolax.lector.datos.RegistroFallos.ofrecerSiHay(a)
		ponerAccesos(a)
		// Abrir el último libro al iniciar (Ajustes)
		if (desdeIcono && Preferencias(a).abrirUltimo) {
			BaseDatos.obtener(a).ultimoAbierto()?.let { Abiertos.abrirPantalla(a, it) }
		}
	}

	/** Accesos directos del icono (mantenerlo pulsado): las secciones, en el orden elegido. */
	private fun ponerAccesos(c: Context) {
		runCatching {
			val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(c).coerceIn(1, OrdenSecciones.ORDENABLES.size)
			val accesos = OrdenSecciones.orden(c).take(max).mapIndexed { i, s ->
				ShortcutInfoCompat.Builder(c, "seccion_" + s.name.lowercase())
					.setShortLabel(c.getString(s.nombre))
					.setIcon(IconCompat.createWithResource(c, s.icono))
					.setIntent(Intent(Intent.ACTION_VIEW).setClassName(c.packageName, ALIAS).putExtra(EXTRA_SECCION, s.name))
					.setRank(i)
					.build()
			}
			ShortcutManagerCompat.setDynamicShortcuts(c, accesos)
		}
	}
}
