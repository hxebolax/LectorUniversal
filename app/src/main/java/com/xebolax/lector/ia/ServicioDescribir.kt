package com.xebolax.lector.ia

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.xebolax.lector.R
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.lectura.Abiertos
import com.xebolax.lector.modelo.Contenido
import com.xebolax.lector.voz.LectorVoz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Describe de una vez todas las imágenes de un libro con la IA elegida, como
 * «Describir todas las imágenes» del Visor Universal de Windows:
 *
 * - Solo las que aún no están descritas: pararlo a la mitad y volver a
 *   lanzarlo sigue por donde iba, sin repetir ni gastar de más.
 * - Cada imagen una sola vez, aunque salga en varios sitios del libro.
 * - Un fallo suelto no tira el trabajo: se anota y se vuelve a intentar al
 *   final; solo se abandona si fallan 5 seguidas (cuota agotada, sin conexión,
 *   clave que no vale).
 *
 * Va en un servicio en primer plano (con la CPU despierta): sigue con la
 * pantalla apagada o en otra app, y la notificación dice el porcentaje, cuántas
 * van y cuántas faltan, con Cancelar. La pantalla DescribirTodoActivity
 * muestra lo mismo y deja detenerlo.
 */
class ServicioDescribir : Service() {

	/** Cómo va el trabajo (lo leen la pantalla y la notificación). */
	data class Progreso(
		val libro: Long = -1,
		val titulo: String = "",
		val total: Int = 0,
		/** Imágenes ya terminadas en esta tanda (bien o mal). */
		val hechas: Int = 0,
		val descritas: Int = 0,
		val fallidas: Int = 0,
		val vuelta: Int = 1,
		val actual: String = "",
		val trabajando: Boolean = false,
		/** Se pidió detener y se espera a que acabe la imagen en curso (la IA del móvil no se puede cortar a medias). */
		val deteniendo: Boolean = false,
		/** El resumen final (se dice una vez al terminar). */
		val final: String? = null,
		/** Lo descrito, una línea por imagen (las últimas). */
		val registro: List<String> = emptyList(),
	) {
		val porcentaje: Int get() = if (total == 0) 0 else (hechas * 100 / total).coerceIn(0, 100)
		val quedan: Int get() = (total - hechas).coerceAtLeast(0)
	}

	fun interface Oyente {
		fun alCambiar(p: Progreso)
	}

	companion object {
		private const val CANAL = "describir"
		private const val AVISO = 43
		private const val EXTRA_LIBRO = "libro"
		private const val EXTRA_SALTAR = "saltar"
		private const val EXTRA_PAUSA = "pausa"
		private const val CANCELAR = "cancelar"
		/** Fallos seguidos tras los que se deja de insistir (como en el Visor). */
		private const val FALLOS_SEGUIDOS = 5
		private const val MAXIMO_REGISTRO = 60

		@Volatile
		var progreso = Progreso()
			private set
		private val oyentes = CopyOnWriteArrayList<Oyente>()

		fun registrar(o: Oyente) {
			oyentes.addIfAbsent(o)
			o.alCambiar(progreso)
		}

		fun desregistrar(o: Oyente) {
			oyentes.remove(o)
		}

		private fun cambiar(nuevo: Progreso) {
			progreso = nuevo
			val principal = android.os.Handler(android.os.Looper.getMainLooper())
			principal.post { oyentes.forEach { runCatching { it.alCambiar(nuevo) } } }
		}

		fun trabajando() = progreso.trabajando

		fun empezar(c: Context, idLibro: Long, saltarConTexto: Boolean, pausa: Int) {
			val i = Intent(c, ServicioDescribir::class.java).putExtra(EXTRA_LIBRO, idLibro).putExtra(EXTRA_SALTAR, saltarConTexto).putExtra(EXTRA_PAUSA, pausa)
			if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
		}

		fun detener(c: Context) {
			c.startService(Intent(c, ServicioDescribir::class.java).setAction(CANCELAR))
		}
	}

	private val ambito = CoroutineScope(SupervisorJob() + Dispatchers.Default)
	private var trabajo: Job? = null
	private var bloqueo: PowerManager.WakeLock? = null
	@Volatile
	private var sinTiempo = false

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		// Cancelar llega con startService (desde la notificación o la pantalla): no hace falta volver a primer plano
		if (intent?.action == CANCELAR) {
			val t = trabajo
			if (t != null && !t.isCompleted) {
				t.cancel()
				cambiar(progreso.copy(deteniendo = true))
				// Se deja de estar en primer plano ya, aunque la IA del móvil tarde en soltar la imagen en curso
				parar()
			} else stopSelf()
			return START_NOT_STICKY
		}
		crearCanal()
		ServiceCompat.startForeground(
			this, AVISO, aviso(getString(R.string.desc_lote_preparando), 0, true),
			if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
		)
		val idLibro = intent?.getLongExtra(EXTRA_LIBRO, -1) ?: -1
		// Uno a la vez: el anterior puede seguir terminando su imagen tras Detener (isActive ya es false, pero no ha acabado)
		// También entre instancias: tras Cancelar el servicio se destruye mientras su trabajo acaba la imagen en curso
		val ocupado = trabajo?.isCompleted == false || progreso.trabajando
		if (ocupado || idLibro <= 0) {
			// Sin trabajo propio en esta instancia (el que hay es de otra que ya se paró): no se queda en primer plano
			if (!ocupado || trabajo == null) parar()
			return START_NOT_STICKY
		}
		val saltar = intent?.getBooleanExtra(EXTRA_SALTAR, false) ?: false
		val pausa = intent?.getIntExtra(EXTRA_PAUSA, 0) ?: 0
		// La CPU despierta: con la pantalla apagada, la IA del móvil puede tardar horas
		bloqueo = (getSystemService(Context.POWER_SERVICE) as PowerManager)
			.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LectorUniversal:describir").apply {
				setReferenceCounted(false)
				acquire(6 * 60 * 60 * 1000L)
			}
		sinTiempo = false
		trabajo = ambito.launch { trabajar(idLibro, saltar, pausa) }
		return START_NOT_STICKY
	}

	private suspend fun trabajar(idLibro: Long, saltar: Boolean, pausa: Int) {
		val db = BaseDatos.obtener(this)
		var estado = Progreso(libro = idLibro, trabajando = true)
		cambiar(estado)
		var final: String
		try {
			val libro = withContext(Dispatchers.IO) { db.libro(idLibro) } ?: error(getString(R.string.error_abrir, ""))
			estado = estado.copy(titulo = libro.tituloVisible)
			cambiar(estado)
			val doc = withContext(Dispatchers.IO) { (Abiertos.abrir(this@ServicioDescribir, libro, Abiertos.opciones(this@ServicioDescribir)) as? Contenido.Texto)?.documento }
				?: error(getString(R.string.desc_lote_sin_imagenes))
			val ya = withContext(Dispatchers.IO) { Descripciones.yaDescritas(this@ServicioDescribir, idLibro) }
			val pendientes = Descripciones.imagenesDelLibro(doc).filter { (ref, bloque) ->
				!Descripciones.descrita(ya, ref) && !(saltar && Descripciones.tieneTextoPropio(doc, bloque))
			}
			if (pendientes.isEmpty()) {
				final = getString(R.string.desc_lote_nada)
			} else {
				val modelo = Descripciones.modelo(this)
				estado = estado.copy(total = pendientes.size)
				cambiar(estado)
				avisar(estado)
				// Primera vuelta; las que fallen tienen otra ocasión al final
				var fallidas = ArrayList<Pair<String, Int>>()
				var seguidos = 0
				var abandonado: String? = null
				for (vuelta in 1..2) {
					val lista = if (vuelta == 1) pendientes else fallidas.toList()
					if (lista.isEmpty()) break
					if (vuelta == 2) {
						estado = estado.copy(vuelta = 2, registro = (estado.registro + resources.getQuantityString(R.plurals.desc_lote_segunda_vuelta, lista.size, lista.size)).takeLast(MAXIMO_REGISTRO))
						cambiar(estado)
						delay(5000)
					}
					val nuevasFallidas = ArrayList<Pair<String, Int>>()
					for ((ref, bloque) in lista) {
						val nombre = ref.substringAfterLast('/')
						estado = estado.copy(actual = nombre)
						cambiar(estado)
						avisar(estado)
						try {
							val d = Descripciones.describir(this, libro, doc, bloque, ref).copy(modelo = modelo)
							// Lo ya descrito se guarda aunque se acabe de pulsar Detener
							withContext(NonCancellable + Dispatchers.IO) { db.guardarDescripcion(d) }
							seguidos = 0
							estado = estado.copy(
								hechas = estado.hechas + 1, descritas = estado.descritas + 1,
								registro = (estado.registro + "$nombre: ${d.texto.replace('\n', ' ')}").takeLast(MAXIMO_REGISTRO),
							)
							// Si se está leyendo este libro en voz alta, la voz ya la lee
							withContext(Dispatchers.Main) { LectorVoz.recargarDescripciones(idLibro) }
						} catch (e: CancellationException) {
							throw e
						} catch (e: Exception) {
							kotlinx.coroutines.currentCoroutineContext().let { if (it[Job]?.isActive == false) throw CancellationException() }
							seguidos++
							val motivo = e.message ?: getString(R.string.ia_sin_respuesta)
							nuevasFallidas += ref to bloque
							// En la primera vuelta el fallo es provisional: no cuenta como hecha todavía
							estado = if (vuelta == 2) estado.copy(
								hechas = estado.hechas + 1, fallidas = estado.fallidas + 1,
								registro = (estado.registro + getString(R.string.desc_lote_fallo, nombre, motivo)).takeLast(MAXIMO_REGISTRO),
							) else estado.copy(registro = (estado.registro + getString(R.string.desc_lote_fallo_provisional, nombre, motivo)).takeLast(MAXIMO_REGISTRO))
							if (seguidos >= FALLOS_SEGUIDOS) {
								abandonado = motivo
								break
							}
						}
						cambiar(estado)
						avisar(estado)
						if (pausa > 0) delay(pausa * 1000L)
					}
					fallidas = nuevasFallidas
					if (abandonado != null) break
				}
				final = when {
					abandonado != null -> getString(R.string.desc_lote_abandonado, estado.descritas, estado.total - estado.descritas, abandonado)
					estado.fallidas > 0 -> getString(R.string.desc_lote_terminado_fallos, estado.descritas, estado.fallidas)
					else -> resources.getQuantityString(R.plurals.desc_lote_terminado, estado.descritas, estado.descritas)
				}
			}
		} catch (e: CancellationException) {
			val p = progreso
			final = if (sinTiempo) getString(R.string.desc_lote_sin_tiempo, p.descritas, p.quedan)
			else getString(R.string.desc_lote_detenido, p.descritas, p.quedan)
		} catch (e: Exception) {
			final = getString(R.string.desc_lote_error, e.message.orEmpty())
		}
		withContext(NonCancellable) {
			cambiar(progreso.copy(trabajando = false, deteniendo = false, actual = "", final = final))
			withContext(Dispatchers.Main) {
				getSystemService(NotificationManager::class.java)?.cancel(AVISO)
				getSystemService(NotificationManager::class.java)?.notify(AVISO + 1, aviso(final, -1, false))
				parar()
			}
		}
	}

	private fun parar() {
		bloqueo?.takeIf { it.isHeld }?.release()
		bloqueo = null
		ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
		stopSelf()
	}

	/** Android 15 da a estos servicios 6 horas al día: se para ya (si no, Android cierra la app) y se dice que se puede seguir otro día. */
	override fun onTimeout(startId: Int, tipo: Int) {
		sinTiempo = true
		trabajo?.cancel()
		parar()
	}

	private fun texto(p: Progreso): String =
		if (p.total == 0) getString(R.string.desc_lote_preparando)
		else getString(R.string.desc_lote_progreso, p.hechas, p.total, p.porcentaje, p.quedan) + if (p.actual.isNotBlank()) " " + getString(R.string.desc_lote_ahora, p.actual) else ""

	private fun avisar(p: Progreso) {
		// Tras Cancelar no se vuelve a publicar el aviso «en curso» (ya nadie lo quitaría)
		if (trabajo?.isCancelled == true || p.deteniendo) return
		getSystemService(NotificationManager::class.java)?.notify(AVISO, aviso(texto(p), p.porcentaje, true))
	}

	private fun crearCanal() {
		if (Build.VERSION.SDK_INT < 26) return
		val canal = NotificationChannel(CANAL, getString(R.string.desc_lote_titulo), NotificationManager.IMPORTANCE_LOW)
		getSystemService(NotificationManager::class.java)?.createNotificationChannel(canal)
	}

	private fun aviso(texto: String, porcentaje: Int, enCurso: Boolean) = NotificationCompat.Builder(this, CANAL)
		.setAutoCancel(!enCurso)
		.setSmallIcon(R.drawable.ic_voz)
		.setContentTitle(progreso.titulo.ifBlank { getString(R.string.desc_lote_titulo) })
		.setContentText(texto)
		.setStyle(NotificationCompat.BigTextStyle().bigText(texto))
		.setOngoing(enCurso)
		.setOnlyAlertOnce(true)
		.setContentIntent(PendingIntent.getActivity(
			this, 2, Intent(this, DescribirTodoActivity::class.java).putExtra(DescribirTodoActivity.EXTRA_LIBRO, progreso.libro)
				.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
			PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
		))
		.apply {
			if (enCurso) {
				setProgress(100, porcentaje.coerceIn(0, 100), false)
				val cancelar = PendingIntent.getService(
					this@ServicioDescribir, 1, Intent(this@ServicioDescribir, ServicioDescribir::class.java).setAction(CANCELAR),
					PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
				)
				addAction(0, getString(R.string.cancelar), cancelar)
			}
		}
		.build()

	override fun onDestroy() {
		trabajo?.cancel()
		bloqueo?.takeIf { it.isHeld }?.release()
		super.onDestroy()
	}
}
