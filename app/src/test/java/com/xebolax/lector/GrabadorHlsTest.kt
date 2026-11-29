package com.xebolax.lector

import com.xebolax.lector.radio.GrabadorHls
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Las listas HLS de las emisoras: maestra, de medios, trozos MP4 y cifrado AES-128. */
class GrabadorHlsTest {

	private val base = URL("https://radio.example/directo/lista.m3u8")

	@Test
	fun eligeLaVarianteDeSonidoDeMasCalidad() {
		val maestra = """
			#EXTM3U
			#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS="mp4a.40.5"
			baja/lista.m3u8
			#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS="avc1.4d401f,mp4a.40.2",RESOLUTION=640x360
			video/lista.m3u8
			#EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS="mp4a.40.2"
			alta/lista.m3u8
		""".trimIndent()
		assertTrue(GrabadorHls.esMaestra(maestra))
		assertEquals("https://radio.example/directo/alta/lista.m3u8", GrabadorHls.elegirVariante(maestra, base))
	}

	@Test
	fun leeLosTrozosConSuSecuencia() {
		val medios = """
			#EXTM3U
			#EXT-X-TARGETDURATION:10
			#EXT-X-MEDIA-SEQUENCE:4521
			#EXTINF:10.0,
			trozo4521.aac
			#EXTINF:10.0,
			https://cdn.example/trozo4522.aac?t=1
		""".trimIndent()
		val l = GrabadorHls.analizar(medios, base)
		assertEquals(10, l.duracionObjetivo)
		assertFalse(l.terminada)
		assertNull(l.mapa)
		assertEquals(listOf(4521L, 4522L), l.trozos.map { it.secuencia })
		assertEquals("https://radio.example/directo/trozo4521.aac", l.trozos[0].url)
		assertEquals("aac", GrabadorHls.extension(l))
	}

	@Test
	fun trozosMp4ConCabeceraYTsPorDefecto() {
		val mp4 = GrabadorHls.analizar("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:6,\nseg1.m4s\n#EXT-X-ENDLIST", base)
		assertEquals("https://radio.example/directo/init.mp4", mp4.mapa)
		assertTrue(mp4.terminada)
		assertEquals("m4a", GrabadorHls.extension(mp4))
		val ts = GrabadorHls.analizar("#EXTM3U\n#EXTINF:6,\nseg1.ts", base)
		assertEquals("ts", GrabadorHls.extension(ts))
	}

	@Test
	fun descifraAes128ConElIvDeLaSecuencia() {
		val clave = ByteArray(16) { it.toByte() }
		val datos = "sonido de la radio".toByteArray()
		val iv = ByteArray(16).also { it[15] = 7 }
		val cifrado = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
			init(Cipher.ENCRYPT_MODE, SecretKeySpec(clave, "AES"), IvParameterSpec(iv))
			doFinal(datos)
		}
		assertArrayEquals(datos, GrabadorHls.descifrar(cifrado, clave, null, 7))
		val l = GrabadorHls.analizar("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"clave.bin\",IV=0x00000000000000000000000000000007\n#EXTINF:6,\na.ts", base)
		assertEquals("AES-128", l.trozos[0].clave?.metodo)
		assertArrayEquals(iv, l.trozos[0].clave?.iv)
	}
}
