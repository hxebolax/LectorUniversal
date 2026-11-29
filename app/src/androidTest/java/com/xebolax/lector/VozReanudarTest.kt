package com.xebolax.lector

import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.formatos.Formato
import com.xebolax.lector.lectura.Abiertos
import com.xebolax.lector.modelo.Contenido
import com.xebolax.lector.voz.LectorVoz
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Reanudar la lectura en voz alta con la app cerrada (botón de reproducir de
 * los auriculares, gesto de TalkBack o Jieshuo): LectorVoz recuerda el último
 * libro leído y prepararUltimo lo vuelve a cargar donde iba.
 */
@RunWith(AndroidJUnit4::class)
class VozReanudarTest {

	@Test
	fun recuerdaYPreparaElUltimoLibro() = runBlocking {
		val inst = InstrumentationRegistry.getInstrumentation()
		val app = inst.targetContext
		LectorVoz.iniciar(app)
		val epub = File(app.filesDir, "muestras_voz/vencejo.epub").also { f ->
			f.parentFile?.mkdirs()
			if (!f.exists()) inst.context.assets.open("muestras/vencejo.epub").use { e -> f.outputStream().use { e.copyTo(it) } }
		}
		val db = BaseDatos.obtener(app)
		val id = db.libroPorUri(Uri.fromFile(epub).toString())?.id
			?: db.anadirLibro(Uri.fromFile(epub).toString(), epub.name, "El vencejo", "", Formato.EPUB.name, false, epub.length(), null)
		val libro = db.libro(id)!!
		val doc = (Abiertos.abrir(app, libro, Abiertos.opciones(app)) as Contenido.Texto).documento
		inst.runOnMainSync { LectorVoz.leerDesde(doc, id, libro.tituloVisible, 2) }
		// Que llegue a sonar (así el sistema la tiene como la última sesión multimedia)
		val hasta = SystemClock.elapsedRealtime() + 20_000
		fun suena(): Boolean {
			var r = false
			inst.runOnMainSync { r = LectorVoz.jugador().isPlaying }
			return r
		}
		while (SystemClock.elapsedRealtime() < hasta && !suena()) Thread.sleep(300)
		Thread.sleep(2000)
		inst.runOnMainSync { LectorVoz.pausar() }
		val bloque = LectorVoz.bloque
		// Sin nada cargado (como al arrancar la app de nuevo): vuelve el último libro, en el mismo sitio
		inst.runOnMainSync { LectorVoz.detener() }
		assertTrue(LectorVoz.prepararUltimo(app).orEmpty().startsWith("El vencejo"))
		inst.runOnMainSync {
			assertTrue(LectorVoz.esActual(id))
			assertTrue(LectorVoz.bloque >= 2 && LectorVoz.bloque <= bloque + 1)
		}
	}
}
