package com.xebolax.lector

import android.media.MediaExtractor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xebolax.lector.radio.GrabadorHls
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Grabar una emisora HLS de verdad (necesita internet): unos segundos de una
 * emisora pública que emite por trozos, y el archivo tiene que abrirse como
 * audio. Si ninguna de las emisoras de prueba responde, la prueba lo dice.
 */
@RunWith(AndroidJUnit4::class)
class RadioHlsTest {

	private val emisoras = listOf(
		"https://live.m6radio.quortex.io/webM89Hc99XApzgfhXNX8ASN5/grouprtl/national/short/audio-64000/index.m3u8",
		"https://listen.powerapp.com.tr/powerpop/128/chunks.m3u8",
		"https://dygedge2.radyotvonline.net/kralfm/playlist.m3u8",
	)

	@Test
	fun grabaUnaEmisoraHls() = runBlocking {
		val app = InstrumentationRegistry.getInstrumentation().targetContext
		val carpeta = File(app.cacheDir, "hls").apply { deleteRecursively(); mkdirs() }
		var grabada: File? = null
		for (url in emisoras) {
			var archivo: File? = null
			val fin = SystemClock.elapsedRealtime() + 25_000
			try {
				GrabadorHls.grabar(url, { true }, fin,
					alAbrir = { ext -> File(carpeta, "prueba.$ext").also { archivo = it }.outputStream() },
					dormir = { delay(it) })
			} catch (e: Exception) {
				Log.w("RadioHls", "$url: $e")
			}
			val f = archivo
			Log.i("RadioHls", "$url → ${f?.name} ${f?.length()} bytes")
			if (f != null && f.length() > 20_000) {
				grabada = f
				break
			}
		}
		val f = grabada ?: error("Ninguna emisora HLS de prueba ha respondido (¿sin internet?)")
		val extractor = MediaExtractor()
		try {
			extractor.setDataSource(f.absolutePath)
			Log.i("RadioHls", "Pistas: ${extractor.trackCount}, formato: ${extractor.getTrackFormat(0)}")
			assertTrue(extractor.trackCount > 0)
		} finally {
			extractor.release()
		}
	}
}
