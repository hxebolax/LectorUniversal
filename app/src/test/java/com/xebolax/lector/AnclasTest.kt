package com.xebolax.lector

import com.xebolax.lector.modelo.Bloque
import com.xebolax.lector.modelo.Documento
import com.xebolax.lector.modelo.Seccion
import com.xebolax.lector.modelo.TipoBloque
import com.xebolax.lector.paquete.Anclas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Las anclas de los paquetes .vupaq: los casos de pruebas/test_paquete.py del
 * Visor Universal de Windows, portados tal cual, y los propios de esta app
 * (texto partido en bloques, capítulos, emojis).
 */
class AnclasTest {

	private fun documento(texto: String, secciones: List<Seccion> = emptyList()) =
		Documento("prueba", bloques = texto.split('\n').map { Bloque(TipoBloque.PARRAFO, it) }, secciones = secciones)

	/** Un ancla como las que hace el Visor (desplazamientos en su texto, 48 letras de contexto). */
	private fun anclaDelVisor(texto: String, inicio: Int, fin: Int = inicio, ruta: String = "") = Anclas.Ancla(
		porcentaje = inicio * 100.0 / texto.length,
		visorInicio = inicio, visorFin = fin, seccionRuta = ruta,
		exacto = texto.substring(inicio, fin),
		antes = texto.substring((inicio - 48).coerceAtLeast(0), inicio),
		despues = texto.substring(fin, (fin + 48).coerceAtMost(texto.length)),
	)

	@Test
	fun lasAnotacionesSeEncuentranAunqueCambieElTexto() {
		// El caso de Android: otro programa convierte el libro con otros espacios
		val original = "Capítulo uno.\n\nEl vencejo común es un ave que pasa casi toda su vida en el aire.\nSe alimenta de insectos."
		val sitio = original.indexOf("pasa casi")
		val ancla = anclaDelVisor(original, sitio, sitio + "pasa casi toda su vida".length)

		val otro = Anclas.Texto(documento("CAPÍTULO 1\nCapítulo uno.\nEl vencejo común es un ave que pasa casi\ntoda su vida en el aire. Se alimenta de insectos."))
		val e = Anclas.encontrar(otro, ancla)
		assertEquals(Anclas.Como.TEXTO, e.como)
		assertEquals("pasa casi toda su vida".split(' '), otro.texto.substring(e.inicio, e.fin).split(Regex("\\s+")))

		// Un marcador sin selección se encuentra por lo que lo rodea
		val punto = original.indexOf("Se alimenta")
		val m = Anclas.encontrar(otro, anclaDelVisor(original, punto))
		assertEquals(Anclas.Como.CONTEXTO, m.como)
		assertTrue(otro.texto.substring(m.inicio).startsWith("Se alimenta"))
	}

	@Test
	fun siNoSeEncuentraSeUsaElPorcentaje() {
		val ref = Anclas.Texto(documento("a".repeat(1000)))
		val e = Anclas.encontrar(ref, Anclas.Ancla(porcentaje = 50.0, exacto = "zzz"))
		assertEquals(Anclas.Como.PORCENTAJE, e.como)
		assertTrue(e.inicio in 0..1000)
	}

	@Test
	fun idaYVueltaEnEstaAppConLaMismaHuella() {
		val doc = documento("Primero.\nEl segundo párrafo dice algo largo.\nTercero y último.")
		val ref = Anclas.Texto(doc)
		val desde = ref.desplazamiento(1, 4)
		val hasta = ref.desplazamiento(2, 7)
		val a = Anclas.crear(ref, desde, hasta)
		assertEquals(Anclas.Lector(1, 4, 2, 7), a.lector)
		// Misma app y mismo texto: la posición propia, tal cual
		val e = Anclas.encontrar(Anclas.Texto(doc), a, mismaApp = true)
		assertEquals(Anclas.Como.POSICION, e.como)
		assertEquals(desde to hasta, e.inicio to e.fin)
		// Sin fiarse de la posición: por el texto, en el mismo sitio
		val t = Anclas.encontrar(Anclas.Texto(doc), a)
		assertEquals(Anclas.Como.TEXTO, t.como)
		assertEquals(desde to hasta, t.inicio to t.fin)
		assertEquals(1 to 4, ref.posicion(t.inicio))
	}

	@Test
	fun unaFraseRepetidaSeEligePorSuContexto() {
		val texto = "Juan llegó tarde. Dijo que no.\nMaría llegó pronto. Dijo que no.\nPedro no vino. Dijo que no."
		val segunda = texto.indexOf("Dijo que no", texto.indexOf("María"))
		val ancla = anclaDelVisor(texto, segunda, segunda + "Dijo que no".length)
		val ref = Anclas.Texto(documento(texto))
		val e = Anclas.encontrar(ref, ancla)
		assertEquals(segunda, e.inicio)
	}

	@Test
	fun seBuscaPrimeroEnElCapituloDeSuRuta() {
		// La misma frase en dos capítulos; el ancla dice que es la del segundo
		val doc = documento("Cap 1\nLa noche era oscura.\nCap 2\nLa noche era oscura.", listOf(Seccion(0, "OEBPS/c1.xhtml"), Seccion(2, "OEBPS/Text/../c2.xhtml")))
		val ref = Anclas.Texto(doc)
		val e = Anclas.encontrar(ref, Anclas.Ancla(porcentaje = 0.0, seccionRuta = "OEBPS/c2.xhtml", exacto = "La noche era oscura."))
		assertEquals(3, ref.posicion(e.inicio).first)
	}

	@Test
	fun elContextoNoPartePuntosDeCodigo() {
		val texto = "x".repeat(10) + "😀".repeat(60) + "fin"
		val ref = Anclas.Texto(documento(texto))
		val a = Anclas.crear(ref, texto.indexOf("fin"))
		assertEquals(48, a.antes.codePointCount(0, a.antes.length))
		assertTrue(!Character.isLowSurrogate(a.antes[0]))
	}

	@Test
	fun rutasNormalizadas() {
		assertEquals("OEBPS/Images/mapa 1.jpg", Anclas.normalizarRuta("./OEBPS/Text/../Images/mapa%201.jpg"))
		assertEquals("a/b.xhtml", Anclas.normalizarRuta("/a/b.xhtml#nota"))
	}
}
