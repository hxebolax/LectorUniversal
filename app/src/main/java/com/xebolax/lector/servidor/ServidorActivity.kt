package com.xebolax.lector.servidor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.xebolax.lector.R
import com.xebolax.lector.catalogo.CatalogosGuardados
import com.xebolax.lector.catalogo.NombreDescarga
import com.xebolax.lector.datos.BaseDatos
import com.xebolax.lector.databinding.FragmentLibrosBinding
import com.xebolax.lector.databinding.ItemListaBinding
import com.xebolax.lector.formatos.Formato
import com.xebolax.lector.lectura.Abiertos
import com.xebolax.lector.ui.Accion
import com.xebolax.lector.ui.Avance
import com.xebolax.lector.ui.accionesAccesibles
import com.xebolax.lector.ui.avisar
import com.xebolax.lector.ui.campoTexto
import com.xebolax.lector.ui.conEspera
import com.xebolax.lector.ui.conTeclado
import com.xebolax.lector.ui.configurarBarra
import com.xebolax.lector.ui.confirmar
import com.xebolax.lector.ui.dp
import com.xebolax.lector.ui.elegir
import com.xebolax.lector.ui.elegirUno
import com.xebolax.lector.ui.lectorActivo
import com.xebolax.lector.ui.mensaje
import com.xebolax.lector.ui.sinFocoPropio
import com.xebolax.lector.ui.tamanoLegible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Cliente de un servidor de biblioteca (la API de la guía de clientes): se
 * abre desde Catálogos. El servidor decide y la app presenta: el orden, los
 * permisos, los límites y los textos llegan del servidor y se enseñan tal
 * cual; un bloque que no llega oculta su botón. Nada se pide ni se descarga
 * sin que la persona lo haya pedido, y las listas van de 50 en 50 («Más
 * resultados» pide la página siguiente).
 *
 * Inicio: Novedades, Más descargados, Recomendados, Recomiéndame algo,
 * Géneros, Autores, Series, Quiero leer, Leídos, Seguimiento, Peticiones y
 * Escribir a la biblioteca, con Buscar arriba. La ficha de cada libro tiene
 * sus datos, las acciones de lectura, las descargas, enviar al Kindle,
 * recomendar, la nota, los comentarios y avisar de un problema.
 */
class ServidorActivity : AppCompatActivity() {

	companion object {
		private const val EXTRA_URL = "url"
		private const val EXTRA_NOMBRE = "nombre"

		fun abrir(c: Context, url: String, nombre: String) =
			c.startActivity(Intent(c, ServidorActivity::class.java).putExtra(EXTRA_URL, url).putExtra(EXTRA_NOMBRE, nombre))
	}

	private sealed class Fila {
		class Opcion(val texto: String, val detalle: String = "", val acciones: List<Accion> = emptyList(), val alPulsar: () -> Unit) : Fila()
		class Libro(val o: JSONObject) : Fila()
		class Encabezado(val texto: String, val detalle: String = "") : Fila()
		class Texto(val texto: String, val acciones: List<Accion> = emptyList()) : Fila()
		class Boton(val texto: String, val alPulsar: () -> Unit) : Fila()
		class Mas(val ruta: String, val pagina: Int, val paginas: Int) : Fila()
		class Peticion(val o: JSONObject) : Fila()
	}

	private enum class Forma { INICIO, LIBROS, PERIODOS, GENEROS, LETRAS, ENTRADAS, SEGUIMIENTO, FICHA, PETICIONES }

	/** Un nivel de la navegación. ruta: la que se pidió (sin la página). json: la última respuesta. */
	private class Nivel(
		var titulo: String,
		val ruta: String?,
		val forma: Forma,
		var json: JSONObject?,
		var filas: List<Fila>,
		/** En autores y series por letra: la lista (autores o series) a la que pertenecen. */
		val tipoLista: String = "",
		var orden: String = "",
		var abierta: Int = 0,
	)

	private enum class Modo { NUEVO, REEMPLAZAR, ANADIR }

	private lateinit var b: FragmentLibrosBinding
	private lateinit var barra: MaterialToolbar
	private lateinit var cliente: ClienteServidor
	private lateinit var url: String
	private var nombre = ""
	private val pila = ArrayDeque<Nivel>()
	private var filas: List<Fila> = emptyList()
	private var carga: Job? = null
	private var rutaEnCurso: String? = null
	/** Lo que dice la presentación: cuenta, Kindle y descargas por día. */
	private var presentacion: JSONObject? = null
	private var cuantosRecomiendame = 10

	/** Acciones en curso (enviar al Kindle, descargar…): una segunda pulsación no las repite. */
	private val enCurso = HashSet<String>()

	private fun unaVez(clave: String, trabajo: suspend () -> Unit) {
		if (!enCurso.add(clave)) return
		lifecycleScope.launch {
			try {
				trabajo()
			} finally {
				enCurso.remove(clave)
			}
		}
	}

	private val atras = object : OnBackPressedCallback(false) {
		override fun handleOnBackPressed() = subir()
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		url = intent.getStringExtra(EXTRA_URL).orEmpty()
		nombre = intent.getStringExtra(EXTRA_NOMBRE).orEmpty().ifBlank { Uri.parse(url).host.orEmpty() }
		cliente = ClienteServidor(url, AlmacenCodigos(applicationContext, url))
		barra = MaterialToolbar(this)
		b = FragmentLibrosBinding.inflate(layoutInflater)
		setContentView(LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			fitsSystemWindows = true
			addView(barra, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
			addView(b.root, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
		})
		configurarBarra(barra, nombre)
		b.recycler.layoutManager = LinearLayoutManager(this)
		b.recycler.sinFocoPropio()
		b.recycler.adapter = Adaptador()
		onBackPressedDispatcher.addCallback(this, atras)
		mostrarInicio(enfocar = false)
		if (cliente.conSesion) cargarPresentacion() else entrarEnServidor(cliente, nombre) { cargarPresentacion() }
	}

	// --- Sesión ---------------------------------------------------------------------------

	/** Justo después de entrar: el nombre del sitio, la cuenta, si hay Kindle y el límite de descargas. */
	private fun cargarPresentacion() {
		lifecycleScope.launch {
			val p = try {
				cliente.pedir("GET", RutasApi.PRESENTACION)
			} catch (e: CancellationException) {
				throw e
			} catch (e: ClienteServidor.ErrorServidor) {
				return@launch manejar(e.decision, getString(R.string.srv_no_se_pudo_abrir)) { cargarPresentacion() }
			} catch (e: Exception) {
				return@launch b.estado.setText(R.string.srv_sin_conexion)
			}
			presentacion = p
			val sitio = Interprete.texto(p, "nombre_del_sitio")
			// El nombre que propone el servidor, si el catálogo se guardó con el de la dirección
			if (sitio != null && nombre == Uri.parse(url).host) {
				nombre = sitio
				withContext(Dispatchers.IO) {
					CatalogosGuardados.lista(applicationContext).firstOrNull { it.url == url }?.let { f ->
						CatalogosGuardados.cambiar(applicationContext, f, f.copia(nombre = sitio))
					}
				}
			}
			if ((p?.optInt("version_de_la_api", 1) ?: 1) > 1) avisar(getString(R.string.srv_version_nueva), mostrar = true)
			if (pila.size <= 1) mostrarInicio(enfocar = false)
		}
	}

	/**
	 * Qué hacer con una respuesta que no fue «bien»: entrar otra vez, la
	 * política (en la web), esperar o el texto del servidor. propio: el texto
	 * si el servidor no manda ninguno.
	 */
	private fun manejar(d: Interprete.Decision, propio: String, reintentar: () -> Unit) {
		when (d) {
			is Interprete.Decision.Entrar -> entrarEnServidor(cliente, nombre, error = d.texto) { reintentar() }
			is Interprete.Decision.Politica -> MaterialAlertDialogBuilder(this)
				.setTitle(nombre)
				.setMessage(textoDe(d, getString(R.string.srv_politica)))
				.setPositiveButton(R.string.srv_abrir_web) { _, _ -> abrirWeb(cliente.url("/")) }
				.setNegativeButton(R.string.cerrar, null)
				.show()
			else -> mensaje(nombre, textoDe(d, propio))
		}
		// El estado no cambia: el diálogo ya lo dice (si no, se oiría dos veces)
	}

	private fun textoError(e: Exception): String = getString(when (e) {
		is ClienteServidor.DemasiadoGrande -> R.string.srv_demasiado_grande
		else -> R.string.srv_sin_conexion
	})

	private fun abrirWeb(direccion: String) {
		runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(direccion))) }.onFailure { avisar(getString(R.string.sin_app_enlace)) }
	}

	// --- Navegación ---------------------------------------------------------------------------

	private fun ponerTitulo() {
		val t = pila.lastOrNull()?.titulo ?: nombre
		supportActionBar?.title = t
		title = t
	}

	private fun subir() {
		carga?.cancel()
		rutaEnCurso = null
		if (pila.size > 1) {
			pila.removeLast()
			val n = pila.last()
			if (n.forma == Forma.INICIO) mostrarInicio(enfocarEn = n.abierta) else mostrar(n, n.abierta)
		} else finish()
	}

	private fun mostrarInicio(enfocar: Boolean = true, enfocarEn: Int = 0) {
		pila.clear()
		val o = mutableListOf<Fila>()
		fun op(texto: Int, forma: Forma, ruta: String) = Fila.Opcion(getString(texto)) { abrirLista(getString(texto), ruta, forma) }
		o += op(R.string.srv_novedades, Forma.LIBROS, RutasApi.NOVEDADES)
		o += op(R.string.srv_mas_descargados, Forma.PERIODOS, RutasApi.MAS_DESCARGADOS)
		o += op(R.string.srv_recomendados, Forma.LIBROS, RutasApi.RECOMENDADOS)
		o += Fila.Opcion(getString(R.string.srv_recomiendame)) { abrirLista(getString(R.string.srv_recomiendame), RutasApi.recomiendame(cuantosRecomiendame), Forma.LIBROS) }
		o += op(R.string.srv_generos, Forma.GENEROS, RutasApi.GENEROS)
		o += Fila.Opcion(getString(R.string.srv_autores)) { abrirLista(getString(R.string.srv_autores), RutasApi.AUTORES, Forma.LETRAS, tipoLista = "autores") }
		o += Fila.Opcion(getString(R.string.srv_series)) { abrirLista(getString(R.string.srv_series), RutasApi.SERIES, Forma.LETRAS, tipoLista = "series") }
		o += op(R.string.srv_quiero_leer, Forma.LIBROS, RutasApi.QUIERO_LEER)
		o += op(R.string.srv_leidos, Forma.LIBROS, RutasApi.LEIDOS)
		o += op(R.string.srv_seguimiento, Forma.SEGUIMIENTO, RutasApi.SEGUIMIENTO)
		o += op(R.string.srv_peticiones, Forma.PETICIONES, RutasApi.PETICIONES)
		o += Fila.Opcion(getString(R.string.srv_contacto)) { escribir() }
		val nivel = Nivel(nombre, null, Forma.INICIO, null, o)
		pila.addLast(nivel)
		filas = o
		atras.isEnabled = false
		construirCabecera()
		ponerTitulo()
		val cuenta = presentacion?.optJSONObject("cuenta")?.let { Interprete.texto(it, "nombre") }
		val limite = presentacion?.takeIf { it.has("descargas_por_dia") && !it.isNull("descargas_por_dia") }?.optInt("descargas_por_dia")
		val estado = listOfNotNull(
			cuenta?.let { getString(R.string.srv_con_la_cuenta, it) },
			limite?.let { getString(R.string.srv_limite_descargas, it) },
		).joinToString(". ").ifBlank { nombre }
		refrescar(estado, enfocarEn, enfocar)
	}

	private fun abrirLista(titulo: String, ruta: String, forma: Forma, tipoLista: String = "") {
		pila.lastOrNull()?.abierta = filas.indexOfFirst { it is Fila.Opcion && it.texto == titulo }.coerceAtLeast(0)
		cargar(titulo, ruta, forma, Modo.NUEVO, tipoLista = tipoLista)
	}

	/**
	 * Pide una lista o una ficha y la enseña. Una segunda pulsación no repite
	 * una petición que sigue en curso.
	 */
	private fun cargar(titulo: String, ruta: String, forma: Forma, modo: Modo, pagina: Int = 1, tipoLista: String = "", orden: String = "") {
		val pedida = if (pagina > 1) RutasApi.pagina(ruta, pagina) else ruta
		if (carga?.isActive == true && rutaEnCurso == pedida) return
		carga?.cancel()
		rutaEnCurso = pedida
		avisar(getString(R.string.cargando), mostrar = false)
		carga = lifecycleScope.launch {
			try {
				val json = cliente.pedir("GET", pedida) ?: JSONObject()
				rutaEnCurso = null
				val previo = if (modo == Modo.ANADIR) pila.lastOrNull() else null
				val nuevo = Nivel(
					titulo = Interprete.texto(json, "titulo") ?: previo?.titulo ?: titulo,
					ruta = ruta, forma = forma, json = json, filas = emptyList(),
					tipoLista = tipoLista.ifBlank { previo?.tipoLista ?: pila.lastOrNull()?.tipoLista.orEmpty() },
					orden = orden,
				)
				val previas = previo?.filas?.filter { it !is Fila.Mas }.orEmpty()
				nuevo.filas = previas + filasDe(nuevo, json, conCabecera = previo == null)
				if (modo != Modo.NUEVO) pila.removeLastOrNull()
				pila.addLast(nuevo)
				mostrar(nuevo, if (modo == Modo.ANADIR) previas.size else 0)
			} catch (e: CancellationException) {
				throw e
			} catch (e: ClienteServidor.ErrorServidor) {
				rutaEnCurso = null
				manejar(e.decision, getString(R.string.srv_no_se_pudo_abrir)) { cargar(titulo, ruta, forma, modo, pagina, tipoLista, orden) }
			} catch (e: Exception) {
				rutaEnCurso = null
				val t = getString(if (e is ClienteServidor.DemasiadoGrande) R.string.srv_demasiado_grande else R.string.srv_sin_conexion)
				b.estado.text = t
			}
		}
	}

	private fun recargar() {
		val n = pila.lastOrNull() ?: return
		val ruta = n.ruta ?: return mostrarInicio()
		cargar(n.titulo, ruta, n.forma, Modo.REEMPLAZAR, tipoLista = n.tipoLista, orden = n.orden)
	}

	private fun mostrar(n: Nivel, enfocarEn: Int = 0) {
		filas = n.filas
		atras.isEnabled = pila.size > 1
		construirCabecera()
		ponerTitulo()
		val pagina = n.json?.optInt("pagina", 0) ?: 0
		val paginas = n.json?.optInt("paginas", 0) ?: 0
		val estado = when {
			filas.isEmpty() -> getString(R.string.catalogo_vacio)
			paginas > 1 && n.forma != Forma.FICHA -> getString(R.string.srv_pagina_de, n.titulo, pagina, paginas)
			else -> n.titulo
		}
		refrescar(estado, enfocarEn.coerceIn(0, (filas.size - 1).coerceAtLeast(0)), true)
	}

	// --- Filas de cada respuesta -----------------------------------------------------------------

	private fun lista(a: JSONArray?): List<JSONObject> = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }

	private fun textos(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optString(it).takeIf { s -> s.isNotBlank() } }

	private fun filasDe(n: Nivel, json: JSONObject, conCabecera: Boolean): List<Fila> {
		val r = mutableListOf<Fila>()
		if (conCabecera) {
			// Lo que hay que enseñar con la lista: un aviso (Recomiéndame algo) o un resumen (seguimiento)
			Interprete.texto(json, "aviso")?.let { r += Fila.Texto(it) }
			Interprete.texto(json, "resumen")?.let { r += Fila.Texto(it) }
			// Descargar la serie (o los EPUB de un autor) en un ZIP
			json.optJSONObject("descargar_todo")?.let { d ->
				val texto = Interprete.texto(d, "texto").orEmpty()
				val no = Interprete.texto(d, "no_disponible")
				val ruta = Interprete.texto(d, "ruta")
				if (no != null) r += Fila.Texto(listOf(texto, no).filter { it.isNotBlank() }.joinToString(". "))
				else if (ruta != null) r += Fila.Boton(texto.ifBlank { getString(R.string.srv_descargar_todo) }) { descargarTodo(texto, ruta) }
			}
			// Una subserie: su serie entera
			json.optJSONObject("universo")?.let { u ->
				Interprete.texto(u, "ruta")?.let { ruta ->
					val t = Interprete.texto(u, "texto") ?: Interprete.texto(u, "nombre") ?: getString(R.string.srv_serie_entera)
					r += Fila.Opcion(t) { cargar(t, ruta, Forma.LIBROS, Modo.NUEVO) }
				}
			}
		}
		when (n.forma) {
			Forma.PERIODOS -> lista(json.optJSONArray("periodos")).forEach { p ->
				val t = p.optString("nombre")
				r += Fila.Opcion(t) { cargar(t, RutasApi.masDescargados(p.optString("clave")), Forma.LIBROS, Modo.NUEVO) }
			}
			Forma.GENEROS -> lista(json.optJSONArray("generos")).forEach { g ->
				val t = g.optString("nombre")
				r += Fila.Opcion(t, Interprete.texto(g, "texto").orEmpty()) { cargar(t, RutasApi.genero(g.optString("clave")), Forma.LIBROS, Modo.NUEVO) }
			}
			Forma.LETRAS -> lista(json.optJSONArray("letras")).forEach { l ->
				val letra = l.optString("letra")
				val base = if (n.tipoLista == "series") RutasApi.SERIES else RutasApi.AUTORES
				r += Fila.Opcion(letra, Interprete.texto(l, "texto").orEmpty()) { cargar(letra, RutasApi.letra(base, letra), Forma.ENTRADAS, Modo.NUEVO, tipoLista = n.tipoLista) }
			}
			Forma.ENTRADAS -> lista(json.optJSONArray("entradas")).forEach { e ->
				val t = e.optString("nombre")
				val id = e.optLong("id")
				val ruta = if (n.tipoLista == "series") RutasApi.serie(id) else RutasApi.autor(id)
				r += Fila.Opcion(t, Interprete.texto(e, "texto").orEmpty()) { cargar(t, ruta, Forma.LIBROS, Modo.NUEVO) }
			}
			Forma.SEGUIMIENTO -> {
				for (clave in listOf("series", "autores")) {
					val s = json.optJSONObject(clave) ?: continue
					r += Fila.Encabezado(Interprete.texto(s, "titulo").orEmpty())
					Interprete.texto(s, "vacia")?.let { r += Fila.Texto(it) }
					lista(s.optJSONArray("grupos")).forEach { g ->
						r += Fila.Encabezado(g.optString("nombre"), Interprete.texto(g, "texto").orEmpty())
						lista(g.optJSONArray("libros")).forEach { r += Fila.Libro(it) }
						val ruta = Interprete.texto(g, "lista")
						if (ruta != null) {
							val t = Interprete.texto(g, "ver_todos") ?: getString(R.string.opds_ver_todo)
							r += Fila.Opcion(t) { cargar(g.optString("nombre"), ruta, Forma.LIBROS, Modo.NUEVO) }
						}
					}
				}
			}
			Forma.FICHA -> r += filasFicha(json)
			Forma.PETICIONES -> lista(json.optJSONArray("peticiones")).forEach { r += Fila.Peticion(it) }
			else -> lista(json.optJSONArray("libros")).forEach { r += Fila.Libro(it) }
		}
		// Página siguiente (solo cuando se pide)
		val pagina = json.optInt("pagina", 0)
		val paginas = json.optInt("paginas", 0)
		if (pagina in 1 until paginas && n.ruta != null) r += Fila.Mas(n.ruta, pagina + 1, paginas)
		return r
	}

	/** «A», «A y B», «A, B y C». */
	private fun juntar(nombres: List<String>): String = when (nombres.size) {
		0 -> ""
		1 -> nombres[0]
		else -> getString(R.string.srv_y, nombres.dropLast(1).joinToString(", "), nombres.last())
	}

	private fun autores(o: JSONObject): List<JSONObject> = lista(o.optJSONArray("autores"))

	/** El título que se enseña: en una serie o colección, el que trae el número delante. */
	private fun tituloLibro(o: JSONObject): String {
		val t = o.optJSONObject("en_la_lista")?.let { Interprete.texto(it, "titulo") } ?: o.optString("titulo")
		return if (o.optBoolean("nuevo")) getString(R.string.srv_nuevo, t) else t
	}

	private fun detalleLibro(o: JSONObject): String = listOfNotNull(
		autores(o).map { it.optString("nombre") }.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { getString(R.string.srv_de, juntar(it)) },
		Interprete.texto(o, "linea"),
	).joinToString(". ")

	/** Las acciones de un libro de una lista: la ficha, la sinopsis (a petición), su autor, su serie y otras ediciones. */
	private fun accionesLibro(o: JSONObject): List<Accion> {
		val r = mutableListOf<Accion>()
		r += getString(R.string.opds_ver_ficha) to { abrirFicha(o.optLong("id"), tituloLibro(o)) }
		val sinopsis = textos(o.optJSONArray("sinopsis"))
		if (sinopsis.isNotEmpty()) r += getString(R.string.srv_leer_sinopsis) to { mensaje(tituloLibro(o), sinopsis.joinToString("\n\n")) }
		autores(o).forEach { a -> r += getString(R.string.opds_mas_de, a.optString("nombre")) to { cargar(a.optString("nombre"), RutasApi.autor(a.optLong("id")), Forma.LIBROS, Modo.NUEVO) } }
		o.optJSONObject("serie")?.let { s -> r += getString(R.string.srv_ir_serie, s.optString("nombre")) to { cargar(s.optString("nombre"), RutasApi.serie(s.optLong("id")), Forma.LIBROS, Modo.NUEVO) } }
		lista(o.optJSONArray("otras_ediciones")).forEach { e ->
			Interprete.texto(e, "ruta")?.let { ruta -> r += getString(R.string.srv_otra_edicion, e.optString("titulo")) to { cargar(e.optString("titulo"), ruta, Forma.FICHA, Modo.NUEVO) } }
		}
		return r
	}

	private fun abrirFicha(id: Long, titulo: String) {
		pila.lastOrNull()?.abierta = filas.indexOfFirst { it is Fila.Libro && it.o.optLong("id") == id }.coerceAtLeast(0)
		cargar(titulo, RutasApi.libro(id), Forma.FICHA, Modo.NUEVO)
	}

	// --- La ficha -----------------------------------------------------------------------------

	private fun filasFicha(o: JSONObject): List<Fila> {
		val r = mutableListOf<Fila>()
		val id = o.optLong("id")
		r += Fila.Encabezado(o.optString("titulo"), autores(o).map { it.optString("nombre") }.takeIf { it.isNotEmpty() }?.let { getString(R.string.srv_de, juntar(it)) }.orEmpty())
		autores(o).forEach { a -> r += Fila.Opcion(getString(R.string.srv_autor, a.optString("nombre"))) { cargar(a.optString("nombre"), RutasApi.autor(a.optLong("id")), Forma.LIBROS, Modo.NUEVO) } }
		val serie = o.optJSONObject("serie")
		serie?.let { s -> r += Fila.Opcion(getString(R.string.srv_serie, Interprete.texto(s, "texto") ?: s.optString("nombre"))) { cargar(s.optString("nombre"), RutasApi.serie(s.optLong("id")), Forma.LIBROS, Modo.NUEVO) } }
		Interprete.texto(o, "grupo")?.let { r += Fila.Texto(getString(R.string.srv_grupo, it)) }
		if (serie != null) o.optJSONObject("subserie")?.let { s ->
			val idSerie = serie.optLong("id")
			r += Fila.Opcion(getString(R.string.srv_subserie, Interprete.texto(s, "texto") ?: s.optString("nombre"))) { cargar(s.optString("nombre"), RutasApi.subserie(idSerie, s.optLong("id")), Forma.LIBROS, Modo.NUEVO) }
		}
		o.optJSONObject("coleccion")?.let { s ->
			r += Fila.Opcion(getString(R.string.srv_coleccion, Interprete.texto(s, "texto") ?: s.optString("nombre"))) { cargar(s.optString("nombre"), RutasApi.coleccion(s.optLong("id")), Forma.LIBROS, Modo.NUEVO) }
		}
		lista(o.optJSONArray("generos")).forEach { g ->
			r += Fila.Opcion(getString(R.string.srv_genero, g.optString("nombre"))) { cargar(g.optString("nombre"), RutasApi.genero(g.optString("clave")), Forma.LIBROS, Modo.NUEVO) }
		}
		lista(o.optJSONArray("idiomas")).map { it.optString("nombre") }.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { r += Fila.Texto(getString(R.string.srv_idiomas, juntar(it))) }
		Interprete.texto(o, "editorial")?.let { r += Fila.Texto(getString(R.string.opds_ficha_editorial, it)) }
		if (o.has("paginas") && !o.isNull("paginas")) r += Fila.Texto(getString(R.string.srv_paginas, o.opt("paginas").toString()))
		o.optJSONObject("publicado")?.let { p -> Interprete.texto(p, "texto")?.let { r += Fila.Texto(getString(R.string.opds_ficha_fecha, it)) } }
		o.optJSONObject("modificado")?.let { p -> Interprete.texto(p, "texto")?.let { r += Fila.Texto(getString(R.string.srv_modificado, it)) } }
		if (o.has("version") && !o.isNull("version")) r += Fila.Texto(getString(R.string.srv_version, o.opt("version").toString()))
		o.optJSONObject("alta")?.let { p -> Interprete.texto(p, "texto")?.let { r += Fila.Texto(getString(R.string.srv_alta, it)) } }
		o.optJSONObject("lectura")?.let { l ->
			val desde = l.optJSONObject("desde")?.let { Interprete.texto(it, "texto") }.orEmpty()
			when (l.optString("estado")) {
				"quiero_leer" -> r += Fila.Texto(if (desde.isBlank()) getString(R.string.srv_estado_quiero_leer_solo) else getString(R.string.srv_estado_quiero_leer, desde))
				"leido" -> r += Fila.Texto(if (desde.isBlank()) getString(R.string.srv_estado_leido_solo) else getString(R.string.srv_estado_leido, desde))
			}
		}
		o.optJSONObject("recomendado_por")?.let { Interprete.texto(it, "texto") }?.let { r += Fila.Texto(it) }
		val sinopsis = textos(o.optJSONArray("sinopsis"))
		if (sinopsis.isNotEmpty()) {
			r += Fila.Encabezado(getString(R.string.srv_sinopsis))
			sinopsis.forEach { r += Fila.Texto(it) }
		}
		// Lo que se puede hacer: solo lo que llega (un bloque que falta oculta su botón)
		r += Fila.Encabezado(getString(R.string.srv_acciones))
		lista(o.optJSONArray("acciones_de_lectura")).forEach { a ->
			r += Fila.Boton(a.optString("texto")) { accion("POST", RutasApi.lectura(id), JSONObject().put("accion", a.optString("accion"))) }
		}
		lista(o.optJSONArray("descargas")).forEach { d ->
			val texto = getString(R.string.srv_descargar_formato, d.optString("formato"), Interprete.texto(d, "texto").orEmpty()).trim().trimEnd(',')
			Interprete.texto(d, "ruta")?.let { ruta -> r += Fila.Boton(texto) { descargar(o, d, ruta) } }
		}
		o.optJSONObject("kindle")?.let { k ->
			val no = Interprete.texto(k, "no_disponible")
			if (no != null) r += Fila.Texto(getString(R.string.srv_kindle_no, no)) else r += Fila.Boton(getString(R.string.srv_kindle)) { enviarKindle(id) }
		}
		o.optJSONObject("recomendar")?.let { rec ->
			val ruta = Interprete.texto(rec, "ruta")
			if (ruta != null) r += Fila.Boton(Interprete.texto(rec, "texto") ?: getString(R.string.srv_recomendar)) {
				accion(if (rec.optBoolean("recomendado")) "DELETE" else "POST", ruta, null)
			}
		}
		val nota = Interprete.texto(o, "nota")
		if (nota != null) {
			r += Fila.Texto(getString(R.string.srv_tu_nota, nota))
			r += Fila.Boton(getString(R.string.srv_editar_nota)) { formularioTexto(getString(R.string.srv_editar_nota), nota, 20_000) { t -> enviar("PUT", RutasApi.nota(id), JSONObject().put("texto", t)) } }
			r += Fila.Boton(getString(R.string.srv_eliminar_nota)) { confirmar(getString(R.string.srv_eliminar_nota_seguro), getString(R.string.srv_eliminar_nota)) { accion("DELETE", RutasApi.nota(id), null) } }
		} else r += Fila.Boton(getString(R.string.srv_anadir_nota)) { formularioTexto(getString(R.string.srv_anadir_nota), "", 20_000) { t -> enviar("PUT", RutasApi.nota(id), JSONObject().put("texto", t)) } }
		val comentarios = lista(o.optJSONArray("comentarios"))
		val mio = comentarios.firstOrNull { it.optBoolean("mio") }
		r += Fila.Boton(getString(if (mio != null) R.string.srv_editar_comentario else R.string.srv_comentar)) {
			formularioTexto(getString(if (mio != null) R.string.srv_editar_comentario else R.string.srv_comentar), mio?.optString("texto").orEmpty(), 0) { t ->
				enviar("PUT", RutasApi.comentario(id), JSONObject().put("texto", t))
			}
		}
		r += Fila.Boton(getString(R.string.srv_reportar)) { formularioTexto(getString(R.string.srv_reportar), "", 1000) { t -> enviar("POST", RutasApi.reporte(id), JSONObject().put("texto", t)) } }
		// Comentarios, del más antiguo al más reciente
		if (comentarios.isNotEmpty()) {
			r += Fila.Encabezado(getString(R.string.srv_comentarios), resources.getQuantityString(R.plurals.srv_n_comentarios, comentarios.size, comentarios.size))
			comentarios.forEach { c ->
				val eliminar = Interprete.texto(c, "eliminar")
				val acciones = if (eliminar != null) listOf<Accion>(getString(R.string.srv_eliminar_comentario) to {
					confirmar(getString(R.string.srv_eliminar_comentario_seguro), getString(R.string.borrar)) { accion("DELETE", eliminar, null) }
				}) else emptyList()
				r += Fila.Texto(listOf(c.optString("firma"), c.optString("texto")).filter { it.isNotBlank() }.joinToString(": "), acciones)
			}
		}
		return r
	}

	/** Pone en la ficha abierta lo que trae la respuesta de una acción (sin pedirla otra vez) y la vuelve a enseñar. */
	private fun actualizarFicha(respuesta: JSONObject?) {
		val n = pila.lastOrNull()?.takeIf { it.forma == Forma.FICHA } ?: return
		val ficha = n.json ?: return
		respuesta?.keys()?.forEach { k -> if (k != "resultado") ficha.put(k, respuesta.opt(k)) }
		val pulsada = n.abierta
		n.filas = filasDe(n, ficha, conCabecera = true)
		filas = n.filas
		val enfocar = pulsada.coerceIn(0, (filas.size - 1).coerceAtLeast(0))
		@Suppress("NotifyDataSetChanged")
		b.recycler.adapter?.notifyDataSetChanged()
		(b.recycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(enfocar, 200)
		b.recycler.postDelayed({
			val v = b.recycler.findViewHolderForAdapterPosition(enfocar)?.itemView ?: return@postDelayed
			if (lectorActivo()) v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
		}, 300)
	}

	/**
	 * Una acción que cambia algo (lectura, recomendar, borrar…): se anuncia el
	 * «resultado» tal cual y se refresca la pantalla con lo que devuelve. Con
	 * 409 y «confirmar», se pregunta y se repite con "confirmado": true.
	 */
	private fun accion(metodo: String, ruta: String, cuerpo: JSONObject?) {
		unaVez("$metodo $ruta") {
			val r = try {
				conEspera(nombre, getString(R.string.espera_un_momento)) { cliente.pedir(metodo, ruta, cuerpo) }
			} catch (e: CancellationException) {
				throw e
			} catch (e: ClienteServidor.ErrorServidor) {
				val d = e.decision
				if (d is Interprete.Decision.Confirmar) return@unaVez preguntar(d.json) { accion(metodo, ruta, (cuerpo ?: JSONObject()).put("confirmado", true)) }
				return@unaVez manejar(d, getString(R.string.srv_no_se_pudo)) { accion(metodo, ruta, cuerpo) }
			} catch (e: Exception) {
				return@unaVez avisar(getString(R.string.srv_sin_conexion), mostrar = true)
			}
			terminada(r)
		}
	}

	/** Tras una acción: se anuncia el resultado (si no es null) y se refresca lo que haya cambiado. */
	private fun terminada(r: JSONObject?) {
		Interprete.texto(r, "resultado")?.let { avisar(it) }
		if (pila.lastOrNull()?.forma == Forma.FICHA) actualizarFicha(r)
		else if (pila.lastOrNull()?.forma == Forma.PETICIONES) recargar()
	}

	/** 409 con «confirmar»: pregunta, explicación y botón del servidor. */
	private fun preguntar(json: JSONObject, alAceptar: () -> Unit) {
		val c = json.optJSONObject("confirmar")
		MaterialAlertDialogBuilder(this)
			.setTitle(c?.let { Interprete.texto(it, "pregunta") } ?: nombre)
			.apply { c?.let { Interprete.texto(it, "explicacion") }?.let { setMessage(it) } }
			.setPositiveButton(c?.let { Interprete.texto(it, "boton") } ?: getString(R.string.aceptar)) { _, _ -> alAceptar() }
			.setNegativeButton(R.string.cancelar, null)
			.show()
	}

	/**
	 * Un cuadro de texto para la nota, el comentario o avisar de un problema. La
	 * ventana sigue abierta hasta que el servidor lo acepta: con 422, su error
	 * sale en el campo y el foco vuelve a él.
	 */
	/** Cómo fue un envío: hecho (se cierra el formulario), hay que corregir un campo, o no se hizo (sigue abierto con lo escrito). */
	private class Envio(val hecho: Boolean, val corregir: Interprete.Decision.Corregir? = null)

	private fun formularioTexto(titulo: String, inicial: String, maximo: Int, enviarTexto: suspend (String) -> Envio) {
		val (cTexto, texto) = campoTexto(titulo, inicial)
		texto.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
		texto.minLines = 3
		if (maximo > 0) {
			cTexto.isCounterEnabled = true
			cTexto.counterMaxLength = maximo
		}
		val marco = android.widget.FrameLayout(this).apply {
			val m = dp(this@ServidorActivity, 20)
			setPadding(m, m / 2, m, 0)
			addView(cTexto)
		}
		val dialogo = MaterialAlertDialogBuilder(this)
			.setTitle(titulo)
			.setView(marco)
			.setPositiveButton(R.string.srv_enviar, null)
			.setNegativeButton(R.string.cancelar, null)
			.show()
		dialogo.conTeclado(texto)
		val boton = dialogo.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
		boton.setOnClickListener {
			boton.isEnabled = false
			lifecycleScope.launch {
				val r = try {
					enviarTexto(texto.text.toString())
				} finally {
					boton.isEnabled = true
				}
				val c = r.corregir
				when {
					r.hecho -> dialogo.dismiss()
					c != null -> {
						cTexto.error = c.texto ?: getString(R.string.srv_revisa_campo)
						texto.requestFocus()
					}
				}
			}
		}
	}

	/**
	 * Envía un formulario. Con 422, el campo que hay que corregir; con 409, se
	 * pregunta y se repite con "confirmado": true; con un error (también si hay
	 * que volver a entrar) el formulario sigue abierto con lo escrito.
	 */
	private suspend fun enviar(metodo: String, ruta: String, cuerpo: JSONObject): Envio {
		val r = try {
			conEspera(nombre, getString(R.string.srv_enviando)) { cliente.pedir(metodo, ruta, cuerpo) }
		} catch (e: CancellationException) {
			throw e
		} catch (e: ClienteServidor.ErrorServidor) {
			return when (val d = e.decision) {
				is Interprete.Decision.Corregir -> Envio(false, d)
				is Interprete.Decision.Confirmar -> if (preguntarYEsperar(d.json)) enviar(metodo, ruta, cuerpo.put("confirmado", true)) else Envio(false)
				else -> {
					manejar(d, getString(R.string.srv_no_se_pudo)) {}
					Envio(false)
				}
			}
		} catch (e: Exception) {
			avisar(getString(R.string.srv_sin_conexion), mostrar = true)
			return Envio(false)
		}
		terminada(r)
		return Envio(true)
	}

	/** preguntar(), esperando la respuesta: true si se acepta. */
	private suspend fun preguntarYEsperar(json: JSONObject): Boolean = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
		val c = json.optJSONObject("confirmar")
		var respondido = false
		fun responder(si: Boolean) {
			if (respondido) return
			respondido = true
			if (cont.isActive) cont.resumeWith(Result.success(si))
		}
		val d = MaterialAlertDialogBuilder(this)
			.setTitle(c?.let { Interprete.texto(it, "pregunta") } ?: nombre)
			.apply { c?.let { Interprete.texto(it, "explicacion") }?.let { setMessage(it) } }
			.setPositiveButton(c?.let { Interprete.texto(it, "boton") } ?: getString(R.string.aceptar)) { _, _ -> responder(true) }
			.setNegativeButton(R.string.cancelar) { _, _ -> responder(false) }
			.setOnDismissListener { responder(false) }
			.show()
		cont.invokeOnCancellation { d.dismiss() }
	}

	// --- Kindle y descargas ---------------------------------------------------------------------

	private fun enviarKindle(id: Long) {
		unaVez("kindle $id") {
			val r = try {
				conEspera(getString(R.string.srv_kindle), getString(R.string.srv_enviando_kindle)) { cliente.pedir("POST", RutasApi.kindle(id)) }
			} catch (e: CancellationException) {
				throw e
			} catch (e: ClienteServidor.ErrorServidor) {
				return@unaVez manejar(e.decision, getString(R.string.srv_kindle_fallo)) { enviarKindle(id) }
			} catch (e: Exception) {
				return@unaVez avisar(getString(R.string.srv_sin_conexion), mostrar = true)
			}
			terminada(r)
		}
	}

	private fun carpeta() = File(filesDir, "biblioteca/descargas").apply { mkdirs() }

	/** Nombre base de un libro de este servidor: su título y su número (para saber si ya lo tienes). */
	private fun nombreBase(o: JSONObject, formato: String): String =
		NombreDescarga.limpiar(o.optString("titulo").take(70).ifBlank { getString(R.string.srv_libro) }) + " [" + Uri.parse(url).host + " " + o.optLong("id") + " " + formato.lowercase() + "]"

	/** Descarga un formato del libro y lo abre; si ya lo tienes, pregunta antes (cada descarga cuenta para el límite del día). */
	private fun descargar(o: JSONObject, d: JSONObject, ruta: String) {
		lifecycleScope.launch {
			val base = nombreBase(o, d.optString("formato"))
			val ya = withContext(Dispatchers.IO) {
				carpeta().listFiles().orEmpty().filter { it.name.startsWith("$base.") }.firstNotNullOfOrNull { BaseDatos.obtener(this@ServidorActivity).libroPorUri(Uri.fromFile(it).toString())?.id }
			}
			if (ya != null) {
				MaterialAlertDialogBuilder(this@ServidorActivity)
					.setTitle(o.optString("titulo"))
					.setMessage(R.string.catalogo_ya_lo_tienes)
					.setPositiveButton(R.string.abrir) { _, _ -> Abiertos.abrirPantalla(this@ServidorActivity, ya) }
					.setNeutralButton(R.string.descargar_otra_vez) { _, _ -> descargarYa(o, d, ruta, base) }
					.setNegativeButton(R.string.cancelar, null)
					.show()
			} else descargarYa(o, d, ruta, base)
		}
	}

	private fun descargarYa(o: JSONObject, d: JSONObject, ruta: String, base: String) {
		unaVez("descarga $ruta") {
			val av = Avance()
			val titulo = o.optString("titulo")
			val autor = juntar(autores(o).map { it.optString("nombre") })
			val id = try {
				conEspera(getString(R.string.descargar_y_leer), getString(R.string.descargando_libro, titulo), av) {
					withContext(Dispatchers.IO) {
						val temporal = File(carpeta(), "$base.parte")
						try {
							var anunciado = -1
							val r = cliente.descargar(ruta, temporal) { hecho, total ->
								if (total > 0) {
									val pct = (hecho * 100 / total).toInt() / 10 * 10
									if (pct != anunciado) {
										anunciado = pct
										av.decir(getString(R.string.opds_descargando_por_ciento, titulo, pct, tamanoLegible(total)))
									}
								}
							}
							val ext = (r.nombre?.substringAfterLast('.', "")?.lowercase()?.takeIf { Formato.deExtension(it) != Formato.DESCONOCIDO }
								?: d.optString("formato").lowercase().takeIf { Formato.deExtension(it) != Formato.DESCONOCIDO }
								?: NombreDescarga.extensionDeTipo(r.tipo).ifBlank { "epub" })
							val destino = File(carpeta(), "$base.$ext")
							destino.delete()
							if (!temporal.renameTo(destino)) throw java.io.IOException(getString(R.string.error_guardar_archivo))
							val formato = Formato.deExtension(ext).takeIf { it != Formato.DESCONOCIDO } ?: Formato.EPUB
							BaseDatos.obtener(this@ServidorActivity).anadirLibro(Uri.fromFile(destino).toString(), destino.name, titulo, autor, formato.name, formato.audio, destino.length(), null)
						} finally {
							temporal.delete()
						}
					}
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: ClienteServidor.ErrorServidor) {
				return@unaVez manejar(e.decision, getString(R.string.srv_no_se_pudo_descargar)) { descargarYa(o, d, ruta, base) }
			} catch (e: Exception) {
				return@unaVez avisar(getString(R.string.error_descarga, textoError(e)), mostrar = true)
			}
			avisar(getString(R.string.libro_descargado, titulo))
			Abiertos.abrirPantalla(this@ServidorActivity, id)
		}
	}

	/**
	 * Descargar la serie (o los libros de un autor): un ZIP que cuenta como
	 * tantas descargas como libros lleva. Se pregunta antes con el texto del
	 * servidor; cada libro del ZIP pasa a la biblioteca.
	 */
	private fun descargarTodo(texto: String, ruta: String) {
		confirmar(getString(R.string.srv_descargar_todo_seguro, texto), getString(R.string.opds_descargar)) {
			unaVez("todo $ruta") {
				val av = Avance()
				val n = try {
					conEspera(getString(R.string.srv_descargar_todo), texto, av) {
						withContext(Dispatchers.IO) {
							val zip = File(cacheDir, "servidor_todo.zip")
							try {
								var anunciado = -1
								cliente.descargar(ruta, zip) { hecho, total ->
									if (total > 0) {
										val pct = (hecho * 100 / total).toInt() / 10 * 10
										if (pct != anunciado) {
											anunciado = pct
											av.decir(getString(R.string.srv_por_ciento, pct))
										}
									}
								}
								var anadidos = 0
								// Nombres en UTF-8 o, si no lo son, en la codificación antigua de los ZIP
								val primero = java.util.zip.ZipFile(zip, Charsets.UTF_8)
								val z = try {
									primero.also { it.entries().toList() }
								} catch (e: IllegalArgumentException) {
									runCatching { primero.close() }
									java.util.zip.ZipFile(zip, java.nio.charset.Charset.forName("IBM437"))
								}
								z.use { zip2 ->
									for (e in z.entries()) {
										try {
											if (e.isDirectory) continue
											val nombreArchivo = NombreDescarga.limpiar(e.name.substringAfterLast('/'))
											val ext = nombreArchivo.substringAfterLast('.', "")
											val formato = Formato.deExtension(ext)
											if (formato == Formato.DESCONOCIDO || nombreArchivo.isBlank()) continue
											// Con el mismo nombre es el mismo libro: se sustituye (y en la biblioteca no se repite)
											val destino = File(carpeta(), nombreArchivo)
											z.getInputStream(e).use { ent -> destino.outputStream().use { ent.copyTo(it) } }
											BaseDatos.obtener(this@ServidorActivity).anadirLibro(Uri.fromFile(destino).toString(), destino.name,
												destino.nameWithoutExtension, "", formato.name, formato.audio, destino.length(), null)
											anadidos++
										} catch (ex: Exception) {
											if (ex is CancellationException) throw ex
											// Esta entrada no se puede leer: las demás sí
										}
									}
								}
								anadidos
							} finally {
								zip.delete()
							}
						}
					}
				} catch (e: CancellationException) {
					throw e
				} catch (e: ClienteServidor.ErrorServidor) {
					return@unaVez manejar(e.decision, getString(R.string.srv_no_se_pudo_descargar)) { descargarTodo(texto, ruta) }
				} catch (e: Exception) {
					return@unaVez avisar(getString(R.string.error_descarga, textoError(e)), mostrar = true)
				}
				mensaje(getString(R.string.srv_descargar_todo), resources.getQuantityString(R.plurals.srv_libros_anadidos, n, n))
			}
		}
	}

	// --- Buscar, peticiones y contacto ------------------------------------------------------------

	private val DONDE = listOf("general", "titulo", "autor", "serie", "sinopsis", "todo")

	private fun buscar() {
		val (cTexto, texto) = campoTexto(getString(R.string.buscar_libros))
		var donde = 0
		val nombres = resources.getStringArray(R.array.srv_buscar_en).toList()
		val botonDonde = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { minHeight = dp(this@ServidorActivity, 48) }
		fun ponerDonde() {
			botonDonde.text = getString(R.string.etiqueta_valor, getString(R.string.srv_buscar_en), nombres[donde])
		}
		ponerDonde()
		botonDonde.setOnClickListener { elegirUno(getString(R.string.srv_buscar_en), nombres, donde) { donde = it; ponerDonde() } }
		val formulario = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			val m = dp(this@ServidorActivity, 20)
			setPadding(m, m / 2, m, 0)
			addView(cTexto)
			addView(botonDonde)
		}
		val dialogo = MaterialAlertDialogBuilder(this)
			.setTitle(R.string.buscar)
			.setView(formulario)
			.setPositiveButton(R.string.buscar, null)
			.setNegativeButton(R.string.cancelar, null)
			.show()
		dialogo.conTeclado(texto)
		dialogo.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
			val t = texto.text.toString().trim()
			if (t.isBlank()) {
				cTexto.error = getString(R.string.opds_escribe_algo)
				texto.requestFocus()
				return@setOnClickListener
			}
			dialogo.dismiss()
			pila.lastOrNull()?.abierta = 0
			cargar(getString(R.string.resultados_busqueda, t), RutasApi.buscar(t, DONDE[donde]), Forma.LIBROS, Modo.NUEVO)
		}
	}

	/** Ordenar un género o un autor: por título, recientes, más descargados o más recomendados. */
	private fun ordenar() {
		val n = pila.lastOrNull() ?: return
		val ruta = n.ruta ?: return
		val valores = listOf("", "recientes", "descargados", "recomendados")
		val nombres = resources.getStringArray(R.array.srv_ordenes).toList()
		elegirUno(getString(R.string.srv_ordenar), nombres, valores.indexOf(n.orden).coerceAtLeast(0)) { i ->
			cargar(n.titulo, RutasApi.conOrden(RutasApi.sinParametro(ruta, "orden"), valores[i]), n.forma, Modo.REEMPLAZAR, orden = valores[i])
		}
	}

	private fun accionesPeticion(p: JSONObject): List<Accion> {
		val id = p.optLong("id")
		val r = mutableListOf<Accion>()
		if (p.has("la_sigo")) r += (if (p.optBoolean("la_sigo")) getString(R.string.srv_dejar_seguir) to { accion("DELETE", RutasApi.seguirPeticion(id), null) }
			else getString(R.string.srv_seguir) to { accion("POST", RutasApi.seguirPeticion(id), null) })
		if (p.optBoolean("puedo_retirar")) r += getString(R.string.srv_retirar) to {
			confirmar(getString(R.string.srv_retirar_seguro), getString(R.string.srv_retirar)) { accion("DELETE", RutasApi.peticion(id), null) }
		}
		p.optJSONObject("libro")?.let { l -> r += getString(R.string.srv_ver_libro, l.optString("nombre")) to { abrirFicha(l.optLong("id"), l.optString("nombre")) } }
		return r
	}

	/** Pedir un libro que no está: título (obligatorio), autor, nota y avisar por correo cuando esté. */
	private fun pedirLibro(titulo0: String = "", autor0: String = "", nota0: String = "", avisar0: Boolean = true) {
		val (cTitulo, titulo) = campoTexto(getString(R.string.opds_buscar_titulo), titulo0)
		val (cAutor, autor) = campoTexto(getString(R.string.opds_buscar_autor), autor0)
		val (cNota, nota) = campoTexto(getString(R.string.srv_nota_peticion), nota0)
		val avisarme = MaterialCheckBox(this).apply {
			text = getString(R.string.srv_avisar_correo)
			isChecked = avisar0
			minHeight = dp(this@ServidorActivity, 48)
		}
		val campos = mapOf("titulo" to (cTitulo to titulo), "autor" to (cAutor to autor), "nota" to (cNota to nota))
		val formulario = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			val m = dp(this@ServidorActivity, 20)
			setPadding(m, m / 2, m, 0)
			addView(cTitulo)
			addView(cAutor)
			addView(cNota)
			addView(avisarme)
		}
		val dialogo = MaterialAlertDialogBuilder(this)
			.setTitle(R.string.srv_pedir_libro)
			.setView(android.widget.ScrollView(this).apply { addView(formulario) })
			.setPositiveButton(R.string.srv_enviar, null)
			.setNegativeButton(R.string.cancelar, null)
			.show()
		dialogo.conTeclado(titulo)
		val boton = dialogo.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
		fun mandar(confirmado: Boolean) {
			val cuerpo = JSONObject().put("titulo", titulo.text.toString().trim()).put("autor", autor.text.toString().trim())
				.put("nota", nota.text.toString().trim()).put("avisar", avisarme.isChecked)
			if (confirmado) cuerpo.put("confirmado", true)
			boton.isEnabled = false
			lifecycleScope.launch {
				val r = try {
					conEspera(getString(R.string.srv_pedir_libro), getString(R.string.srv_enviando)) { cliente.pedir("POST", RutasApi.PETICIONES, cuerpo) }
				} catch (e: CancellationException) {
					throw e
				} catch (e: ClienteServidor.ErrorServidor) {
					boton.isEnabled = true
					when (val d = e.decision) {
						is Interprete.Decision.Corregir -> {
							val (caja, campo) = campos[d.campo] ?: (cTitulo to titulo)
							caja.error = d.texto ?: getString(R.string.srv_revisa_campo)
							campo.requestFocus()
						}
						// Puede que ya esté o que alguien lo haya pedido
						is Interprete.Decision.Confirmar -> parecidas(d.json) { mandar(true) }
						else -> manejar(d, getString(R.string.srv_no_se_pudo)) {}
					}
					return@launch
				} catch (e: Exception) {
					boton.isEnabled = true
					return@launch avisar(getString(R.string.srv_sin_conexion), mostrar = true)
				}
				dialogo.dismiss()
				terminada(r)
			}
		}
		boton.setOnClickListener { mandar(false) }
	}

	/** 409 al pedir un libro: ya está en la biblioteca o ya lo pidió alguien. Se enseña y se puede pedir igual, ver el libro o seguir la petición. */
	private fun parecidas(json: JSONObject, pedirIgual: () -> Unit) {
		val enLaBiblioteca = json.optJSONObject("en_la_biblioteca")
		val parecidas = json.optJSONObject("parecidas")
		val texto = listOfNotNull(Interprete.texto(enLaBiblioteca, "texto"), Interprete.texto(parecidas, "texto")).joinToString("\n\n")
		val opciones = mutableListOf<Accion>()
		lista(enLaBiblioteca?.optJSONArray("libros")).forEach { l ->
			val t = l.optString("titulo").ifBlank { l.optString("nombre") }
			opciones += getString(R.string.srv_ver_libro, t) to { abrirFicha(l.optLong("id"), t) }
		}
		lista(parecidas?.optJSONArray("peticiones")).forEach { p ->
			opciones += getString(R.string.srv_seguir_esta, p.optString("encabezado")) to { accion("POST", RutasApi.seguirPeticion(p.optLong("id")), null) }
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.srv_pedir_libro)
			.setMessage(texto.ifBlank { getString(R.string.srv_ya_pedido) })
			.setPositiveButton(Interprete.texto(json, "boton") ?: getString(R.string.srv_pedir_igual)) { _, _ -> pedirIgual() }
			.apply { if (opciones.isNotEmpty()) setNeutralButton(R.string.srv_ver) { _, _ -> elegir(getString(R.string.srv_ver), opciones) } }
			.setNegativeButton(R.string.cancelar, null)
			.show()
	}

	/** Escribir a la biblioteca: una sugerencia o un aviso de un problema (10 al día). */
	private fun escribir() {
		val motivos = listOf("sugerencia", "reporte")
		val nombres = resources.getStringArray(R.array.srv_motivos).toList()
		elegir(getString(R.string.srv_contacto), motivos.mapIndexed { i, m ->
			nombres[i] to { formularioTexto(nombres[i], "", 0) { t -> enviar("POST", RutasApi.CONTACTO, JSONObject().put("motivo", m).put("texto", t)) } }
		})
	}

	// --- Cabecera y opciones ---------------------------------------------------------------------

	private fun boton(texto: String, accion: () -> Unit) = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
		text = texto
		minHeight = dp(this@ServidorActivity, 48)
		setOnClickListener { accion() }
	}

	private fun construirCabecera() {
		val c = b.cabecera
		c.removeAllViews()
		val n = pila.lastOrNull()
		val botones = mutableListOf<MaterialButton>()
		if (n != null && n.forma != Forma.INICIO) botones += boton(getString(R.string.subir)) { subir() }
		botones += boton(getString(R.string.buscar)) { buscar() }
		val ruta = n?.ruta.orEmpty()
		if (RutasApi.esOrdenable(ruta)) botones += boton(getString(R.string.srv_ordenar)) { ordenar() }
		if (ruta.contains("/recomiendame")) {
			botones += boton(getString(R.string.srv_otros)) { recargar() }
			botones += boton(getString(R.string.srv_cuantos, cuantosRecomiendame)) { elegirCuantos() }
		}
		if (n?.forma == Forma.PETICIONES) {
			botones += boton(getString(R.string.srv_pedir_libro)) { pedirLibro() }
			botones += if (ruta.contains("resueltas")) boton(getString(R.string.srv_peticiones)) { cargar(getString(R.string.srv_peticiones), RutasApi.PETICIONES, Forma.PETICIONES, Modo.REEMPLAZAR) }
			else boton(getString(R.string.srv_resueltas)) { cargar(getString(R.string.srv_resueltas), RutasApi.PETICIONES_RESUELTAS, Forma.PETICIONES, Modo.REEMPLAZAR) }
		}
		botones += boton(getString(R.string.opds_mas_opciones)) { opciones() }
		botones.chunked(2).forEach { par ->
			val fila = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
			par.forEach { fila.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
			c.addView(fila)
		}
	}

	private fun elegirCuantos() {
		val valores = listOf(5, 10, 25)
		elegirUno(getString(R.string.srv_cuantos_titulo), valores.map { it.toString() }, valores.indexOf(cuantosRecomiendame).coerceAtLeast(0)) { i ->
			cuantosRecomiendame = valores[i]
			cargar(getString(R.string.srv_recomiendame), RutasApi.recomiendame(cuantosRecomiendame), Forma.LIBROS, Modo.REEMPLAZAR)
		}
	}

	private fun opciones() {
		val o = mutableListOf<Accion>()
		if (pila.size > 1) o += getString(R.string.recargar) to { recargar() }
		o += getString(R.string.srv_inicio) to { mostrarInicio() }
		o += getString(R.string.srv_abrir_web) to { abrirWeb(cliente.url("/")) }
		o += getString(R.string.opds_cerrar_sesion) to {
			confirmar(getString(R.string.srv_salir_seguro, nombre), getString(R.string.opds_cerrar_sesion)) {
				lifecycleScope.launch {
					try {
						conEspera(nombre, getString(R.string.espera_un_momento)) { cliente.salir() }
					} catch (e: CancellationException) {
						if (!kotlinx.coroutines.currentCoroutineContext()[Job]!!.isActive) throw e
					} catch (_: Exception) {
					}
					avisar(getString(R.string.opds_sesion_cerrada, nombre))
					finish()
				}
			}
		}
		elegir(nombre, o)
	}

	// --- Lista ---------------------------------------------------------------------------

	private fun refrescar(estado: String, enfocarEn: Int = 0, enfocar: Boolean = true) {
		b.estado.text = estado
		@Suppress("NotifyDataSetChanged")
		b.recycler.adapter?.notifyDataSetChanged()
		(b.recycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(enfocarEn, 0)
		if (!enfocar) return
		b.recycler.postDelayed({
			val v = b.recycler.findViewHolderForAdapterPosition(enfocarEn)?.itemView ?: return@postDelayed
			if (lectorActivo()) v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
		}, 150)
	}

	private fun alPulsar(f: Fila, posicion: Int) {
		pila.lastOrNull()?.abierta = posicion
		when (f) {
			is Fila.Opcion -> f.alPulsar()
			is Fila.Libro -> abrirFicha(f.o.optLong("id"), tituloLibro(f.o))
			is Fila.Boton -> f.alPulsar()
			is Fila.Mas -> pila.lastOrNull()?.let { n -> cargar(n.titulo, f.ruta, n.forma, Modo.ANADIR, f.pagina, n.tipoLista, n.orden) }
			is Fila.Peticion -> accionesPeticion(f.o).takeIf { it.isNotEmpty() }?.let { elegir(f.o.optString("encabezado").take(60), it) }
			is Fila.Texto -> f.acciones.takeIf { it.isNotEmpty() }?.let { elegir(f.texto.take(60), it) }
			is Fila.Encabezado -> Unit
		}
	}

	private inner class Vista(val f: ItemListaBinding) : RecyclerView.ViewHolder(f.root)

	private inner class Adaptador : RecyclerView.Adapter<Vista>() {
		init {
			setHasStableIds(true)
		}

		override fun getItemId(posicion: Int): Long {
			val f = filas[posicion]
			val clave = when (f) {
				is Fila.Libro -> "l" + f.o.optLong("id")
				is Fila.Peticion -> "p" + f.o.optLong("id")
				is Fila.Opcion -> "o" + f.texto
				is Fila.Encabezado -> "e" + f.texto
				is Fila.Texto -> "t" + f.texto
				is Fila.Boton -> "b" + f.texto
				is Fila.Mas -> "m" + f.pagina
			}
			return clave.hashCode().toLong() * 31 + posicion
		}

		override fun getItemCount() = filas.size

		override fun onCreateViewHolder(padre: ViewGroup, tipo: Int) = Vista(ItemListaBinding.inflate(LayoutInflater.from(padre.context), padre, false))

		override fun onBindViewHolder(v: Vista, posicion: Int) {
			val fila = filas[posicion]
			val (texto, detalle) = when (fila) {
				is Fila.Opcion -> fila.texto to fila.detalle
				is Fila.Libro -> tituloLibro(fila.o) to detalleLibro(fila.o)
				is Fila.Encabezado -> fila.texto to fila.detalle
				is Fila.Texto -> fila.texto to ""
				is Fila.Boton -> fila.texto to ""
				is Fila.Mas -> getString(R.string.mas_resultados) to getString(R.string.srv_pagina_n_de, fila.pagina, fila.paginas)
				is Fila.Peticion -> fila.o.optString("encabezado") to fila.o.optString("texto")
			}
			v.f.texto.text = texto
			v.f.detalle.text = detalle
			v.f.detalle.isVisible = detalle.isNotBlank()
			v.f.root.contentDescription = listOf(texto, detalle).filter { it.isNotBlank() }.joinToString(", ")
			val acciones: List<Accion> = when (fila) {
				is Fila.Libro -> accionesLibro(fila.o)
				is Fila.Opcion -> fila.acciones
				is Fila.Peticion -> accionesPeticion(fila.o)
				is Fila.Texto -> fila.acciones
				else -> emptyList()
			}
			val pulsable = fila !is Fila.Encabezado && (fila !is Fila.Texto || fila.acciones.isNotEmpty()) && (fila !is Fila.Peticion || acciones.isNotEmpty())
			v.f.root.isClickable = pulsable
			v.f.root.isFocusable = true
			v.f.root.setOnClickListener(if (pulsable) View.OnClickListener { alPulsar(fila, v.bindingAdapterPosition.coerceAtLeast(0)) } else null)
			// Encabezados de verdad (se salta de uno a otro) y los botones de la ficha se anuncian como botones
			val esBoton = fila is Fila.Boton
			ViewCompat.setAccessibilityDelegate(v.f.root, object : AccessibilityDelegateCompat() {
				override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
					super.onInitializeAccessibilityNodeInfo(host, info)
					if (esBoton) info.className = android.widget.Button::class.java.name
				}
			})
			ViewCompat.setAccessibilityHeading(v.f.root, fila is Fila.Encabezado)
			val conFila = acciones.map { (t, f) -> t to { pila.lastOrNull()?.abierta = v.bindingAdapterPosition.coerceAtLeast(0); f() } }
			v.f.root.accionesAccesibles(conFila, com.xebolax.lector.ui.ZonaAcciones.SERVIDOR)
			v.f.root.setOnLongClickListener {
				if (acciones.isEmpty()) false else {
					elegir(texto.take(60), conFila)
					true
				}
			}
			v.f.root.isLongClickable = acciones.isNotEmpty()
		}
	}
}
