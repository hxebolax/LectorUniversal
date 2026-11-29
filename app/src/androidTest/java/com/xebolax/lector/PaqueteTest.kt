package com.xebolax.lector

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.ia.Descripciones
import com.xebolax.lector.lectura.Abiertos
import com.xebolax.lector.modelo.Contenido
import com.xebolax.lector.paquete.Paquete
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Paquetes .vupaq con el ejemplo del Visor Universal de Windows
 * (adjuntos/ejemplo_vencejo.vupaq del Visor, copiado en androidTest/assets/muestras):
 * lo que trae tiene que quedar en la biblioteca, importarlo dos veces no
 * duplica nada, y el paquete que hace esta app se vuelve a importar igual.
 * El paquete exportado se deja en la carpeta externa de la app
 * (vencejo_android.vupaq) para probarlo en el Visor de Windows.
 */
@RunWith(AndroidJUnit4::class)
class PaqueteTest {

	private lateinit var app: Context
	private lateinit var db: BaseDatos
	private lateinit var paquete: File

	@Before
	fun preparar() {
		app = InstrumentationRegistry.getInstrumentation().targetContext
		db = BaseDatos.obtener(app)
		paquete = File(app.cacheDir, "ejemplo_vencejo.vupaq")
		InstrumentationRegistry.getInstrumentation().context.assets.open("muestras/ejemplo_vencejo.vupaq").use { e -> paquete.outputStream().use { e.copyTo(it) } }
		// Sin restos de otras pruebas: el libro del ejemplo fuera de la biblioteca
		val (mismo, _) = db.candidatosPorHuella("ea2adb35168b4e25c14f6d4b0e8fef4f25b6def91f42f5fc6b3a0a500879df0f", 22994)
		mismo?.let { db.quitarLibro(it.id) }
		db.porNombre("vencejo.epub").forEach { db.quitarLibro(it.id) }
	}

	@Test
	fun importarElEjemploDelVisorYExportarlo() = runBlocking {
		assertTrue(Paquete.esPaquete(app, Uri.fromFile(paquete)))
		val abierto = Paquete.abrir(app, Uri.fromFile(paquete))
		assertEquals("Visor Universal", abierto.manifiesto.aplicacion)
		assertEquals(5, abierto.partes.size)
		val r = Paquete.importar(app, abierto, abierto.partes.toSet(), llevarPosicion = true)
		Log.i("Paquete", "Importado: ${r.frase(app)}")
		assertEquals(1, r.marcadores)
		assertEquals(1, r.notas)
		assertEquals(1, r.resaltados)
		assertEquals(1, r.descripciones)
		assertEquals(1, r.reglas)
		assertEquals(0, r.aproximadas)
		assertTrue(r.posicion)

		val libro = db.libro(r.libro)!!
		val doc = (Abiertos.abrir(app, libro, Abiertos.opciones(app)) as Contenido.Texto).documento
		// Por dónde iba: justo en «ave que pasa casi toda su vida»
		val pos = libro.posicion!!
		assertTrue(doc.bloques[pos.bloque].texto.substring(pos.caracter).startsWith("ave que pasa"))
		// El subrayado con su etiqueta
		val s = db.subrayados(libro.id).single()
		assertEquals("ave", s.texto)
		assertEquals("aves", s.categoria)
		// La nota, en su sitio
		val nota = db.marcadores(libro.id).single { it.nota.isNotBlank() }
		assertEquals("Comparar con la golondrina", nota.nota)
		assertTrue(doc.bloques[nota.posicion.bloque].texto.substring(nota.posicion.caracter).startsWith("golondrina"))
		// La descripción hecha en Windows se guarda con su referencia (la del ejemplo, «OEBPS/imagen.png»,
		// no existe en este EPUB: su imagen es «OEBPS/portada.png»)
		assertTrue(db.descripcion(libro.id, "OEBPS/imagen.png")!!.texto.startsWith("Dibujo de un vencejo"))
		// Una descripción de su imagen de verdad sale bajo ella (misma clave que el Visor: ruta dentro del EPUB)
		db.guardarDescripcion(Descripciones.nueva(app, libro.id, "OEBPS/portada.png", "Un vencejo con las alas abiertas.", "Prueba"))
		val porBloque = Descripciones.porBloque(app, libro.id, doc)
		assertEquals(1, porBloque.size)
		assertEquals("Un vencejo con las alas abiertas.", porBloque.values.single().texto)
		// La regla de pronunciación, del libro
		assertTrue(db.pronunciaciones(libro.id).any { it.libro == libro.id && it.reemplazar == "ápus ápus" })

		// Dos veces: no se duplica nada
		val otra = Paquete.importar(app, abierto, abierto.partes.toSet(), llevarPosicion = true)
		assertEquals(libro.id, otra.libro)
		assertEquals(0, otra.marcadores + otra.notas + otra.resaltados + otra.descripciones + otra.reglas)
		assertEquals(2, db.marcadores(libro.id).size)
		assertEquals(1, db.subrayados(libro.id).size)
		abierto.close()

		// Exportar desde aquí y volver a importarlo
		val (exportado, re) = Paquete.exportar(app, libro.id, Paquete.Parte.entries.toSet())
		Log.i("Paquete", "Exportado: ${re.frase(app)} (${exportado.length()} bytes)")
		assertEquals(2, re.descripciones)
		assertEquals(1, re.resaltados)
		ZipFile(exportado).use { z ->
			val primera = z.entries().nextElement()
			assertEquals("mimetype", primera.name)
			assertEquals(ZipEntry.STORED, primera.method)
			assertNotNull(z.getEntry("documento/vencejo.epub"))
		}
		val vuelta = Paquete.abrir(app, Uri.fromFile(exportado))
		assertEquals("Lector Universal", vuelta.manifiesto.aplicacion)
		assertEquals("ea2adb35168b4e25c14f6d4b0e8fef4f25b6def91f42f5fc6b3a0a500879df0f", vuelta.manifiesto.sha256)
		val r2 = Paquete.importar(app, vuelta, vuelta.partes.toSet(), llevarPosicion = true)
		assertEquals(libro.id, r2.libro)
		assertEquals(0, r2.marcadores + r2.notas + r2.resaltados + r2.descripciones + r2.reglas)
		vuelta.close()
		// Para probarlo en el Visor de Windows: en Descargas (la carpeta de la app se borra al desinstalar la de pruebas)
		if (android.os.Build.VERSION.SDK_INT >= 29) {
			val r = app.contentResolver
			r.delete(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf("vencejo_android.vupaq"))
			val v = android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "vencejo_android.vupaq") }
			r.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)?.let { u -> r.openOutputStream(u)?.use { s -> exportado.inputStream().use { it.copyTo(s) } } }
		}
		Unit
	}
}
