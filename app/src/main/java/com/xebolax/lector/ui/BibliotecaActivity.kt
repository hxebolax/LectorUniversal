package com.xebolax.lector.ui

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.navigation.NavigationBarView
import com.xebolax.lector.R
import com.xebolax.lector.actualizaciones.GestorActualizaciones
import com.xebolax.lector.biblioteca.Importador
import com.xebolax.lector.databinding.ActivityBibliotecaBinding
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.datos.Orden
import com.xebolax.lector.datos.Preferencias
import com.xebolax.lector.datos.claveTipo
import com.xebolax.lector.formatos.ContextoLectura
import com.xebolax.lector.formatos.Formato
import com.xebolax.lector.formatos.Fuente
import com.xebolax.lector.formatos.LectorHtml
import com.xebolax.lector.lectura.Abiertos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * La sección Biblioteca: pestañas abajo (Leyendo, Biblioteca, Marcadores y
 * Catálogos, las bibliotecas en línea) y el menú lateral (Secciones.kt) para
 * ir a la Portada, a las demás secciones y a lo general. Las pestañas se
 * ocultan y muestran, no se recrean.
 * También recibe los archivos que se abren con la app desde otras.
 */
class BibliotecaActivity : AppCompatActivity() {

	companion object {
		private const val ESTADO_PESTANA = "pestana"
	}

	private lateinit var b: ActivityBibliotecaBinding
	private var pestana = R.id.pestana_recientes
	val actualizaciones = GestorActualizaciones(this)

	private val elegirArchivos = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
		if (uris.isNotEmpty()) anadirArchivos(uris)
	}

	private val elegirPaquete = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
		uri?.let { com.xebolax.lector.paquete.PaqueteActivity.importar(this, it) }
	}

	private val elegirCarpeta = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
		uri?.let { preguntarCarpeta(it) }
	}

	/** Escáner de documentos de Google: fotos de las hojas, recortadas y enderezadas. */
	private val escanear = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
		if (r.resultCode != RESULT_OK) return@registerForActivityResult
		val resultado = com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult.fromActivityResultIntent(r.data) ?: return@registerForActivityResult
		val imagenes = resultado.pages?.map { it.imageUri }.orEmpty()
		if (imagenes.isEmpty()) return@registerForActivityResult
		reconocerEscaneado(imagenes)
	}

	/** Escáner con guía de voz (sin servicios de Google): devuelve el texto de cada hoja. */
	private val escanearConGuia = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
		val paginas = com.xebolax.lector.ocr.EscanerActivity.paginas
		com.xebolax.lector.ocr.EscanerActivity.paginas = emptyList()
		if (r.resultCode == RESULT_OK && paginas.isNotEmpty()) guardarEscaneado(paginas)
	}

	/** Atrás: en una subcarpeta sube; en otra pestaña vuelve a Leyendo; en Leyendo, a la Portada. */
	private val atras = object : OnBackPressedCallback(true) {
		override fun handleOnBackPressed() {
			when {
				pestana == R.id.pestana_biblioteca && biblioteca?.subir() == true -> Unit
				pestana != R.id.pestana_recientes -> b.navegacion.selectedItemId = R.id.pestana_recientes
				else -> volverAPortada()
			}
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		b = ActivityBibliotecaBinding.inflate(layoutInflater)
		onBackPressedDispatcher.addCallback(this, atras)
		setSupportActionBar(b.barra)
		setContentView(ponerMenuLateral(b.root, b.barra, Seccion.BIBLIOTECA, actualizaciones) { b.navegacion.selectedItemId = R.id.pestana_recientes })
		seguirMiniReproductor(b.miniReproductor)
		ajustarPestanas(resources.configuration)

		pestana = savedInstanceState?.getInt(ESTADO_PESTANA, R.id.pestana_recientes) ?: R.id.pestana_recientes
		b.navegacion.selectedItemId = pestana
		mostrarPestana(pestana)
		b.navegacion.setOnItemSelectedListener { item ->
			mostrarPestana(item.itemId)
			true
		}
		b.navegacion.setOnItemReselectedListener { }

		if (savedInstanceState == null) atenderIntent(intent)
	}

	override fun onConfigurationChanged(nueva: Configuration) {
		super.onConfigurationChanged(nueva)
		ajustarPestanas(nueva)
	}

	/** En horizontal las pestañas son solo iconos (TalkBack sigue leyendo su nombre). */
	private fun ajustarPestanas(configuracion: Configuration) {
		b.navegacion.labelVisibilityMode =
			if (configuracion.orientation == Configuration.ORIENTATION_LANDSCAPE) NavigationBarView.LABEL_VISIBILITY_UNLABELED
			else NavigationBarView.LABEL_VISIBILITY_LABELED
	}

	override fun onSaveInstanceState(estado: Bundle) {
		super.onSaveInstanceState(estado)
		estado.putInt(ESTADO_PESTANA, pestana)
	}

	override fun onStart() {
		super.onStart()
		// Sincronizar con el servidor (si está configurado): trae lo leído en otros dispositivos
		com.xebolax.lector.LectorApp.ambito.launch { com.xebolax.lector.sincronizacion.Sincronizador.siToca(applicationContext, 60_000L) }
	}

	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		atenderIntent(intent)
	}

	// --- Pestañas ----------------------------------------------------------------

	private fun etiqueta(id: Int) = when (id) {
		R.id.pestana_biblioteca -> "biblioteca"
		R.id.pestana_marcadores -> "marcadores"
		R.id.pestana_catalogos -> "catalogos"
		else -> "recientes"
	}

	private fun crear(id: Int): Fragment = when (id) {
		R.id.pestana_biblioteca -> LibrosFragment.nuevo(LibrosFragment.Modo.BIBLIOTECA)
		R.id.pestana_marcadores -> MarcadoresFragment()
		R.id.pestana_catalogos -> com.xebolax.lector.catalogo.CatalogoFragment()
		else -> LibrosFragment.nuevo(LibrosFragment.Modo.RECIENTES)
	}

	private fun mostrarPestana(id: Int) {
		pestana = id
		val fm = supportFragmentManager
		val transaccion = fm.beginTransaction().setReorderingAllowed(true)
		fm.fragments.forEach { if (it.tag != etiqueta(id) && !it.isHidden) transaccion.hide(it) }
		val destino = fm.findFragmentByTag(etiqueta(id))
		if (destino == null) transaccion.add(R.id.contenedor_pestanas, crear(id), etiqueta(id)) else transaccion.show(destino)
		transaccion.commitNow()
		val nombre = b.navegacion.menu.findItem(id).title.toString()
		// En Catálogos, el catálogo abierto
		val catalogo = (fm.findFragmentByTag(etiqueta(id)) as? com.xebolax.lector.catalogo.CatalogoFragment)?.titulo()
		b.barra.title = catalogo ?: if (id == R.id.pestana_recientes) getString(R.string.seccion_biblioteca) else nombre
		title = b.barra.title
		// Cada pestaña es un panel: TalkBack anuncia su nombre al aparecer
		fm.findFragmentByTag(etiqueta(id))?.view?.let {
			if (ViewCompat.getAccessibilityPaneTitle(it) == null) ViewCompat.setAccessibilityPaneTitle(it, getString(R.string.pestana_de, nombre))
		}
		invalidateOptionsMenu()
	}

	// --- Añadir libros --------------------------------------------------------------

	private fun anadirArchivos(elegidos: List<Uri>) {
		lifecycleScope.launch {
			// Un paquete .vupaq (un libro con todo lo hecho en él) va a su importador
			val paquetes = withContext(Dispatchers.IO) { elegidos.filter { com.xebolax.lector.paquete.Paquete.esPaquete(this@BibliotecaActivity, it) } }
			// Cada paquete en su importador (se ven uno detrás de otro)
			paquetes.reversed().forEach { com.xebolax.lector.paquete.PaqueteActivity.importar(this@BibliotecaActivity, it) }
			val uris = elegidos - paquetes.toSet()
			if (uris.isEmpty()) return@launch
			val r = try {
				conEspera(getString(R.string.anadir_libros), getString(R.string.anadiendo_libros)) { Importador.anadirArchivos(this@BibliotecaActivity, uris, carpetaDestino()) }
			} catch (e: kotlinx.coroutines.CancellationException) {
				throw e
			} catch (e: Exception) {
				mensaje(getString(R.string.error), getString(R.string.error_abrir, e.message ?: ""))
				return@launch
			}
			aplicarTipoDestino(r.anadidos)
			resultado(r)
			// Uno solo: se abre directamente
			if (uris.size == 1) {
				val id = r.anadidos.firstOrNull() ?: withContext(Dispatchers.IO) { BaseDatos.obtener(this@BibliotecaActivity).libroPorUri(uris[0].toString())?.id }
				id?.let { Abiertos.abrirPantalla(this@BibliotecaActivity, it) }
			}
		}
	}

	/** Carpeta de la biblioteca abierta en la pestaña Carpetas (ahí van los libros nuevos). */
	private fun carpetaDestino(): Long? = biblioteca?.takeIf { it.porCarpetas && pestana == R.id.pestana_biblioteca }?.carpetaActual

	/**
	 * Lo que se añade en la pestaña de un tipo (o en una carpeta de un tipo)
	 * se guarda con ese tipo: un PDF añadido en Documentos es un documento.
	 * El audio sigue siendo audio.
	 */
	private suspend fun aplicarTipoDestino(ids: List<Long>) {
		if (ids.isEmpty()) return
		val carpeta = carpetaDestino()
		val tipoVisto = biblioteca?.takeIf { pestana == R.id.pestana_biblioteca }?.tipoVisto
		// La base de datos, fuera del hilo principal
		withContext(Dispatchers.IO) {
			val db = BaseDatos.obtener(this@BibliotecaActivity)
			val tipo = carpeta?.let { db.carpeta(it)?.tipo }?.takeIf { it.isNotEmpty() } ?: tipoVisto ?: return@withContext
			if (tipo == com.xebolax.lector.datos.TipoContenido.AUDIOLIBRO.name) return@withContext
			val cambiar = ids.filter { id -> db.libro(id)?.let { !it.audio && it.claveTipo != tipo } == true }
			db.cambiarTipo(cambiar, tipo)
		}
	}

	private val biblioteca: LibrosFragment?
		get() = supportFragmentManager.findFragmentByTag(etiqueta(R.id.pestana_biblioteca)) as? LibrosFragment

	private fun preguntarCarpeta(arbol: Uri) {
		elegir(getString(R.string.anadir_carpeta), listOf(
			getString(R.string.carpeta_con_subcarpetas) to { anadirCarpeta(arbol, crearCarpetas = true) },
			getString(R.string.carpeta_sin_subcarpetas) to { anadirCarpeta(arbol, crearCarpetas = false) },
			getString(R.string.carpeta_vigilar) to {
				val p = Preferencias(this)
				p.carpetasVigiladas = (p.carpetasVigiladas + arbol.toString()).distinct()
				anadirCarpeta(arbol, crearCarpetas = true)
			},
		))
	}

	private fun anadirCarpeta(arbol: Uri, crearCarpetas: Boolean) {
		lifecycleScope.launch {
			val r = try {
				conEspera(getString(R.string.anadir_carpeta), getString(R.string.buscando_libros)) {
					Importador.anadirCarpeta(this@BibliotecaActivity, arbol, carpetaDestino(), crearCarpetas)
				}
			} catch (e: kotlinx.coroutines.CancellationException) {
				throw e
			} catch (e: Exception) {
				mensaje(getString(R.string.anadir_carpeta), getString(R.string.error_carpeta, e.message ?: ""))
				return@launch
			}
			aplicarTipoDestino(r.anadidos)
			resultado(r)
		}
	}

	private fun resultado(r: Importador.Resultado) {
		Sonidos.sonar(this, Sonidos.Tipo.LISTO)
		val texto = when {
			r.anadidos.isEmpty() && r.yaEstaban > 0 -> getString(R.string.ya_estaban, r.yaEstaban)
			r.anadidos.isEmpty() -> getString(R.string.ningun_libro)
			else -> resources.getQuantityString(R.plurals.libros_anadidos, r.anadidos.size, r.anadidos.size)
		}
		avisar(texto, mostrar = true)
		// Título y autor reales solo de los nuevos: los que ya estaban pueden tener los suyos editados
		if (r.nuevos.isNotEmpty()) TareasInicio.completar(this, r.nuevos)
	}

	private fun revisar() {
		lifecycleScope.launch {
			val n = conEspera(getString(R.string.revisar_carpetas), getString(R.string.buscando_libros)) { Importador.revisarVigiladas(this@BibliotecaActivity) }
			avisar(if (n == 0) getString(R.string.sin_libros_nuevos) else resources.getQuantityString(R.plurals.libros_anadidos, n, n), mostrar = true)
		}
	}

	/** Descarga una página web, guarda su contenido principal y la abre como un libro más. */
	/** deOtraApp: llega de otra app (se hace lo elegido en Ajustes, «Al recibir algo»). */
	private fun abrirWeb(direccion: String? = null, deOtraApp: Boolean = false) {
		if (direccion == null) {
			pedirTexto(getString(R.string.abrir_pagina_web), getString(R.string.direccion_web), teclado = Teclado.DIRECCION) { abrirWeb(it) }
			return
		}
		val url = if (direccion.startsWith("http")) direccion else "https://$direccion"
		lifecycleScope.launch {
			try {
				val id = conEspera(getString(R.string.abrir_pagina_web), getString(R.string.descargando_pagina)) { PaginaWeb.guardar(this@BibliotecaActivity, url) }
				if (deOtraApp) recibido(id) else Abiertos.abrirPantalla(this@BibliotecaActivity, id)
			} catch (e: kotlinx.coroutines.CancellationException) {
				throw e
			} catch (e: Exception) {
				mensaje(getString(R.string.abrir_pagina_web), getString(R.string.error_web, e.message ?: ""))
			}
		}
	}

	/** ¿Están los servicios de Google Play? (sin ellos no hay escáner de Google) */
	private fun hayPlayServices() = runCatching { packageManager.getApplicationInfo("com.google.android.gms", 0).enabled }.getOrDefault(false)

	/** Escanear: con guía de voz (siempre) o con el escáner de Google (si el móvil tiene sus servicios). */
	private fun elegirEscaner() {
		if (!hayPlayServices()) return abrirEscanerConGuia()
		elegir(getString(R.string.escanear_documento), listOf(
			getString(R.string.esc_con_guia) to { abrirEscanerConGuia() },
			getString(R.string.esc_de_google) to { abrirEscaner() },
		))
	}

	private fun abrirEscanerConGuia() = escanearConGuia.launch(Intent(this, com.xebolax.lector.ocr.EscanerActivity::class.java))

	private fun abrirEscaner() {
		val opciones = com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.Builder()
			.setGalleryImportAllowed(true)
			.setPageLimit(100)
			.setResultFormats(com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
			.setScannerMode(com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.SCANNER_MODE_FULL)
			.build()
		com.google.mlkit.vision.documentscanner.GmsDocumentScanning.getClient(opciones).getStartScanIntent(this)
			.addOnSuccessListener { emisor -> escanear.launch(androidx.activity.result.IntentSenderRequest.Builder(emisor).build()) }
			.addOnFailureListener { e -> mensaje(getString(R.string.escanear_documento), getString(R.string.escaner_no_disponible, e.message.orEmpty())) }
	}

	/** Guarda como documento nuevo el texto de las hojas escaneadas y lo abre. */
	private fun guardarEscaneado(paginas: List<String>, carpeta: Long? = carpetaDestino()) {
		lifecycleScope.launch {
			val ahora = java.util.Date()
			val titulo = getString(R.string.escaneado_el, android.text.format.DateFormat.getMediumDateFormat(this@BibliotecaActivity).format(ahora) +
				" " + android.text.format.DateFormat.getTimeFormat(this@BibliotecaActivity).format(ahora))
			val id = withContext(Dispatchers.IO) { com.xebolax.lector.ocr.Ocr.guardar(this@BibliotecaActivity, titulo, paginas, carpeta) }
			avisar(getString(R.string.ocr_hecho))
			Abiertos.abrirPantalla(this@BibliotecaActivity, id)
		}
	}

	/** Reconoce el texto de las hojas escaneadas y lo guarda como documento nuevo. */
	private fun reconocerEscaneado(imagenes: List<Uri>) {
		val carpeta = carpetaDestino()
		lifecycleScope.launch {
			try {
				val paginas = conEspera(getString(R.string.escanear_documento), getString(R.string.ocr_reconociendo)) {
					imagenes.mapIndexed { i, uri ->
						if (imagenes.size > 1) avisar(getString(R.string.ocr_progreso, i + 1, imagenes.size), mostrar = false)
						val mapa = withContext(Dispatchers.IO) { contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) } }
							?: return@mapIndexed ""
						com.xebolax.lector.ocr.Ocr.reconocer(this@BibliotecaActivity, mapa)
					}
				}
				guardarEscaneado(paginas, carpeta)
			} catch (e: kotlinx.coroutines.CancellationException) {
				throw e
			} catch (e: Exception) {
				mensaje(getString(R.string.escanear_documento), e.message ?: getString(R.string.ocr_sin_texto))
			}
		}
	}

	private fun leerPortapapeles() {
		val portapapeles = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
		val texto = portapapeles.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
		if (texto.isBlank()) return avisar(getString(R.string.portapapeles_vacio))
		guardarTexto(texto)
	}

	/** Guarda un texto (portapapeles, compartido) como documento de la biblioteca y lo abre. */
	private fun guardarTexto(texto: String, deOtraApp: Boolean = false) {
		val titulo = texto.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(60) ?: getString(R.string.texto)
		// Un texto compartido puede ser muy grande: se escribe fuera del hilo principal
		lifecycleScope.launch {
			val id = withContext(Dispatchers.IO) {
				val carpeta = File(filesDir, "textos").apply { mkdirs() }
				val archivo = File(carpeta, "texto_${System.currentTimeMillis()}.txt")
				archivo.writeText(texto)
				BaseDatos.obtener(this@BibliotecaActivity).anadirLibro(Uri.fromFile(archivo).toString(), archivo.name, titulo, "", Formato.TXT.name, false, archivo.length(), null)
			}
			if (deOtraApp) recibido(id) else Abiertos.abrirPantalla(this@BibliotecaActivity, id)
		}
	}

	// --- Archivos de otras apps --------------------------------------------------------

	private fun atenderIntent(intent: Intent?) {
		intent ?: return
		when (intent.action) {
			Intent.ACTION_VIEW -> intent.data?.let { abrirExterno(it) }
			Intent.ACTION_SEND -> {
				@Suppress("DEPRECATION")
				val flujo = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
				val texto = intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
				val enlace = texto?.let { com.xebolax.lector.compartidos.Compartidos.enlaceDe(it) }
				when {
					flujo != null -> abrirExterno(flujo)
					enlace != null -> abrirWeb(enlace, deOtraApp = true)
					!texto.isNullOrBlank() -> guardarTexto(texto, deOtraApp = true)
				}
			}
			Intent.ACTION_SEND_MULTIPLE -> {
				@Suppress("DEPRECATION")
				intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.takeIf { it.isNotEmpty() }?.let { recibidos ->
					lifecycleScope.launch {
						// Los paquetes .vupaq, cada uno a su importador; el resto, a la biblioteca
						val paquetes = withContext(Dispatchers.IO) { recibidos.filter { com.xebolax.lector.paquete.Paquete.esPaquete(this@BibliotecaActivity, it) } }
						paquetes.reversed().forEach { com.xebolax.lector.paquete.PaqueteActivity.importar(this@BibliotecaActivity, it) }
						val lista = recibidos - paquetes.toSet()
						if (lista.isEmpty()) return@launch
						val guardados = conEspera(getString(R.string.seccion_biblioteca), getString(R.string.comp_guardando)) {
							lista.mapNotNull { uri ->
								try {
									val (id, nuevo) = Importador.anadirExternoNuevo(this@BibliotecaActivity, uri)
									aBiblioteca(id) to nuevo
								} catch (e: kotlinx.coroutines.CancellationException) {
									throw e
								} catch (e: Exception) {
									null
								}
							}
						}
						val fallidos = lista.size - guardados.size
						TareasInicio.completar(this@BibliotecaActivity, guardados.filter { it.second }.map { it.first })
						// Los que no se pudieron guardar también se dicen (no se callan)
						avisar(listOfNotNull(
							resources.getQuantityString(R.plurals.libros_anadidos, guardados.size, guardados.size).takeIf { guardados.isNotEmpty() || fallidos == 0 },
							resources.getQuantityString(R.plurals.comp_no_guardados_n, fallidos, fallidos).takeIf { fallidos > 0 },
						).joinToString(". "), mostrar = true)
					}
				}
			}
		}
		intent.action = null
	}

	/**
	 * Lo que llega de otra app, ya en la biblioteca: se abre, se abre y se lee
	 * en voz alta, o solo se avisa, como se eligió en Ajustes («Al recibir algo»).
	 */
	private suspend fun recibido(id: Long) {
		if (com.xebolax.lector.compartidos.Compartidos.alRecibir(this) == "guardar") {
			val titulo = withContext(Dispatchers.IO) { BaseDatos.obtener(this@BibliotecaActivity).libro(id)?.tituloVisible }.orEmpty()
			avisar(getString(R.string.bib_guardado_x, titulo), mostrar = true)
		} else com.xebolax.lector.compartidos.Compartidos.abrir(this, id)
	}

	/** Si ya estaba en Compartidos, pasa a la biblioteca (aquí es donde se quería). */
	private suspend fun aBiblioteca(id: Long): Long = withContext(Dispatchers.IO) {
		val db = BaseDatos.obtener(this@BibliotecaActivity)
		db.libro(id)?.takeIf { it.compartido }?.let { db.moverABiblioteca(it.id, it.tipo, null) }
		id
	}

	private fun abrirExterno(uri: Uri) {
		lifecycleScope.launch {
			try {
				val (id, nuevo) = conEspera(getString(R.string.seccion_biblioteca), getString(R.string.comp_guardando)) {
					// Un paquete .vupaq (por su contenido: desde WhatsApp o Descargas no se ve el nombre) va a su importador
					if (withContext(Dispatchers.IO) { com.xebolax.lector.paquete.Paquete.esPaquete(this@BibliotecaActivity, uri) }) -1L to false
					else Importador.anadirExternoNuevo(this@BibliotecaActivity, uri).let { (id, nuevo) -> aBiblioteca(id) to nuevo }
				}
				if (id < 0) {
					com.xebolax.lector.paquete.PaqueteActivity.importar(this@BibliotecaActivity, uri)
					return@launch
				}
				// Título y autor reales solo si es nuevo: si ya estaba, se respeta lo editado
				if (nuevo) TareasInicio.completar(this@BibliotecaActivity, listOf(id))
				recibido(id)
			} catch (e: kotlinx.coroutines.CancellationException) {
				throw e
			} catch (e: Exception) {
				mensaje(getString(R.string.error), getString(R.string.error_abrir, e.message ?: ""))
			}
		}
	}

	// --- Menú de la barra -------------------------------------------------------------------

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		menuInflater.inflate(R.menu.principal, menu)
		return true
	}

	override fun onPrepareOptionsMenu(menu: Menu): Boolean {
		menu.findItem(R.id.menu_orden)?.isVisible = pestana == R.id.pestana_biblioteca
		menu.findItem(R.id.menu_orden_inverso)?.apply {
			isVisible = pestana == R.id.pestana_biblioteca
			isChecked = Preferencias(this@BibliotecaActivity).ordenInverso
		}
		menu.findItem(R.id.menu_nombre_archivo)?.apply {
			isVisible = pestana == R.id.pestana_biblioteca || pestana == R.id.pestana_recientes
			isChecked = Preferencias(this@BibliotecaActivity).nombreArchivo
		}
		menu.findItem(R.id.menu_revisar)?.isVisible = Preferencias(this).carpetasVigiladas.isNotEmpty()
		menu.findItem(R.id.menu_vaciar_recientes)?.isVisible = pestana == R.id.pestana_recientes
		return super.onPrepareOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean {
		when (item.itemId) {
			R.id.menu_anadir -> elegir(getString(R.string.anadir_libros), listOf(
				getString(R.string.anadir_archivos) to { elegirArchivos.launch(Formato.TIPOS_MIME) },
				getString(R.string.anadir_carpeta) to { elegirCarpeta.launch(null) },
				// Un libro con todo lo hecho en él, del Visor Universal de Windows o de otro móvil
				getString(R.string.paq_importar_menu) to { elegirPaquete.launch(arrayOf("*/*")) },
				// Opcional: todos los libros del móvil, estén donde estén (pide el permiso al usarlo)
				getString(R.string.disp_buscar_menu) to { startActivity(Intent(this, LibrosDispositivoActivity::class.java)) },
				getString(R.string.escanear_documento) to { elegirEscaner() },
				// Páginas web y textos van a Compartidos (desde ahí se pueden pasar a la biblioteca)
				getString(R.string.comp_web_o_texto) to { com.xebolax.lector.compartidos.CompartidosActivity.abrir(this) },
			))
			R.id.menu_orden -> {
				val p = Preferencias(this)
				val nombres = resources.getStringArray(R.array.ordenes).toList()
				elegirUno(getString(R.string.ordenar), nombres, p.ordenBiblioteca.ordinal) { i ->
					p.ordenBiblioteca = Orden.entries[i]
					supportFragmentManager.fragments.filterIsInstance<LibrosFragment>().forEach { it.recargar() }
				}
			}
			R.id.menu_orden_inverso -> {
				val p = Preferencias(this)
				p.ordenInverso = !p.ordenInverso
				supportFragmentManager.fragments.filterIsInstance<LibrosFragment>().forEach { it.recargar() }
				avisar(getString(if (p.ordenInverso) R.string.orden_inverso_si else R.string.orden_inverso_no), mostrar = false)
			}
			R.id.menu_nombre_archivo -> {
				val p = Preferencias(this)
				p.nombreArchivo = !p.nombreArchivo
				supportFragmentManager.fragments.filterIsInstance<LibrosFragment>().forEach { it.recargar() }
				avisar(getString(if (p.nombreArchivo) R.string.nombre_archivo_si else R.string.nombre_archivo_no), mostrar = false)
			}
			R.id.menu_revisar -> revisar()
			R.id.menu_vaciar_recientes -> confirmar(getString(R.string.confirmar_vaciar_leyendo), getString(R.string.vaciar)) {
				BaseDatos.obtener(this).vaciarRecientes()
				avisar(getString(R.string.leyendo_vaciado))
			}
			else -> return super.onOptionsItemSelected(item)
		}
		return true
	}
}
