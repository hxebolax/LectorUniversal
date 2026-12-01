package com.xebolax.lector.catalogo

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.xebolax.lector.R
import com.xebolax.lector.catalogo.CatalogosGuardados.Fuente
import com.xebolax.lector.databinding.FragmentLibrosBinding
import com.xebolax.lector.databinding.ItemListaBinding
import com.xebolax.lector.lectura.Abiertos
import com.xebolax.lector.ui.Accion
import com.xebolax.lector.ui.Avance
import com.xebolax.lector.ui.ZonaAcciones
import com.xebolax.lector.ui.accionesAccesibles
import com.xebolax.lector.ui.accionesOrden
import com.xebolax.lector.ui.avisar
import com.xebolax.lector.ui.campoTexto
import com.xebolax.lector.ui.conEspera
import com.xebolax.lector.ui.conTeclado
import com.xebolax.lector.ui.confirmar
import com.xebolax.lector.ui.copiar
import com.xebolax.lector.ui.dp
import com.xebolax.lector.ui.elegir
import com.xebolax.lector.ui.elegirUno
import com.xebolax.lector.ui.lectorActivo
import com.xebolax.lector.ui.mensaje
import com.xebolax.lector.ui.pedirTexto
import com.xebolax.lector.ui.sinFocoPropio
import com.xebolax.lector.ui.tiempoHablado
import com.xebolax.lector.servidor.entrarEnServidor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pestaña Catálogos de la Biblioteca: bibliotecas de libros en línea con OPDS
 * 1.2 y 2.0 (Project Gutenberg, Internet Archive, tu Calibre, Calibre-Web,
 * Kavita, Komga, COPS…) y bibliotecas web (Tiflolibros, ONCE).
 *
 * Primero la lista de tus catálogos; al abrir uno, sus listas y libros, que
 * llevan a otra lista o a la ficha del libro. Atrás (o Subir) vuelve a la
 * lista anterior con el foco donde estaba. En cada catálogo: buscar (también
 * por título y autor si el catálogo lo admite), filtros y órdenes, atajos
 * (novedades, populares, tu estantería…), páginas, descargar todos los libros
 * de una lista y entrar con tu cuenta cuando el catálogo lo pide. También se
 * puede buscar en todos tus catálogos a la vez y añadir catálogos sugeridos.
 */
class CatalogoFragment : Fragment() {

	companion object {
		/** Cuentas que no se quieren recordar: duran mientras la app está abierta. */
		private val sesionesTemporales = HashMap<String, ClienteOpds.Sesion>()
		/** Buscadores ya resueltos (las descripciones OpenSearch se piden una vez). */
		private val buscadores = HashMap<String, Opds.Buscador>()
	}

	/** Lo que se ve: la lista de catálogos o una página de un catálogo. */
	private sealed class Fila {
		class DeFuente(val fuente: Fuente) : Fila()
		class DeEntrada(val entrada: Opds.Entrada, val fuente: Fuente) : Fila()
		/** Encabezado de grupo (o de catálogo en «Buscar en todos»); url: ver todo el grupo. */
		class Grupo(val titulo: String, val detalle: String, val url: String?, val fuente: Fuente?) : Fila()
		class Mas(val url: String, val fuente: Fuente) : Fila()
	}

	/** Un nivel de la navegación. abierta: la fila desde la que se bajó (para volver a ella). */
	private class Nivel(
		val titulo: String,
		val url: String?,
		val fuente: Fuente?,
		val filas: List<Fila>,
		val pagina: Opds.Pagina?,
		val busqueda: String?,
		var abierta: Int = 0,
	)

	private enum class Modo { NUEVO, REEMPLAZAR, ANADIR }

	private var _b: FragmentLibrosBinding? = null
	private val b get() = _b!!
	private val pila = ArrayDeque<Nivel>()
	private var filas: List<Fila> = emptyList()
	private var carga: Job? = null
	/** La fuente abierta desde la lista de catálogos (para volver a ella). */
	private var fuenteAbierta = 0

	private val actividad get() = activity as? AppCompatActivity

	/** Atrás dentro de un catálogo sube un nivel (solo con la pestaña a la vista). */
	private val atras = object : OnBackPressedCallback(false) {
		override fun handleOnBackPressed() = subir()
	}

	/** Entrar por la web del catálogo (OAuth): al volver, el token y lo que había que hacer. */
	private var pendienteOauth: Pair<Fuente, () -> Unit>? = null
	private val lanzadorOauth = registerForActivityResult(EntrarOpdsActivity.Contrato()) { token ->
		val (f, reintentar) = pendienteOauth ?: return@registerForActivityResult
		pendienteOauth = null
		if (token == null) return@registerForActivityResult
		guardarCuenta(f, ClienteOpds.Sesion(f.url, token = token), recordar = true)
		reintentar()
	}

	override fun onCreateView(inflador: LayoutInflater, contenedor: ViewGroup?, estado: Bundle?): View {
		_b = FragmentLibrosBinding.inflate(inflador, contenedor, false)
		return b.root
	}

	override fun onViewCreated(vista: View, estado: Bundle?) {
		b.recycler.layoutManager = LinearLayoutManager(requireContext())
		b.recycler.sinFocoPropio()
		b.recycler.adapter = Adaptador()
		requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, atras)
		mostrarFuentes(enfocar = false)
	}

	override fun onHiddenChanged(oculto: Boolean) {
		super.onHiddenChanged(oculto)
		atras.isEnabled = !oculto && pila.isNotEmpty()
	}

	override fun onDestroyView() {
		carga?.cancel()
		_b = null
		super.onDestroyView()
	}

	/** Título de la barra: el del catálogo o la página abiertos. */
	fun titulo(): String? = pila.lastOrNull()?.titulo

	private fun ponerTitulo() {
		if (isHidden) return
		val t = titulo() ?: getString(R.string.pestana_catalogos)
		actividad?.supportActionBar?.title = t
		actividad?.title = t
	}

	private fun subir() {
		carga?.cancel()
		if (pila.size > 1) {
			pila.removeLast()
			mostrar(pila.last(), enfocarEn = pila.last().abierta)
		} else {
			pila.clear()
			mostrarFuentes(enfocarEn = fuenteAbierta)
		}
	}

	// --- Cuentas -----------------------------------------------------------------------------

	/** El catálogo como está guardado ahora (con la cuenta al día), o el mismo si no está guardado. */
	private fun actual(f: Fuente): Fuente = CatalogosGuardados.lista(requireContext().applicationContext).firstOrNull { it.url == f.url } ?: f

	private fun sesion(f: Fuente): ClienteOpds.Sesion {
		val s = sesionesTemporales[f.url] ?: actual(f).sesion()
		return if (sinCifrarPermitido(f)) ClienteOpds.Sesion(s.origen, s.usuario, s.clave, s.token, sinCifrarPermitido = true) else s
	}

	private fun claveSinCifrar(f: Fuente) = "opds_sin_cifrar:" + f.url

	private fun sinCifrarPermitido(f: Fuente) =
		androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext()).getBoolean(claveSinCifrar(f), false)

	/** El cliente de un servidor de biblioteca guardado (con sus códigos cifrados). */
	private fun clienteServidor(f: Fuente) =
		com.xebolax.lector.servidor.ClienteServidor(f.url, com.xebolax.lector.servidor.AlmacenCodigos(requireContext().applicationContext, f.url))

	/** Guarda la cuenta de un catálogo: con «Recordar», en el catálogo guardado; si no (o no está guardado), hasta cerrar la app. */
	private fun guardarCuenta(f: Fuente, s: ClienteOpds.Sesion, recordar: Boolean) {
		val c = context?.applicationContext ?: return
		if (recordar && CatalogosGuardados.yaEsta(c, f.url)) {
			val guardada = actual(f)
			CatalogosGuardados.cambiar(c, guardada, guardada.copia(usuario = s.usuario, clave = s.clave, token = s.token))
			sesionesTemporales.remove(f.url)
		} else sesionesTemporales[f.url] = s
	}

	private fun cerrarSesion(f: Fuente) {
		val c = requireContext().applicationContext
		if (f.servidor) {
			// Servidor de biblioteca: se le dice que salimos y se borran los códigos
			val a = actividad ?: return
			a.lifecycleScope.launch {
				try {
					a.conEspera(f.nombre, getString(R.string.espera_un_momento)) { clienteServidor(f).salir() }
				} catch (e: CancellationException) {
					throw e
				} catch (_: Exception) {
				}
				a.avisar(getString(R.string.opds_sesion_cerrada, f.nombre))
				if (pila.isEmpty() && _b != null) mostrarFuentes()
			}
			return
		}
		sesionesTemporales.remove(f.url)
		androidx.preference.PreferenceManager.getDefaultSharedPreferences(c).edit().remove(claveSinCifrar(f)).apply()
		if (CatalogosGuardados.yaEsta(c, f.url)) {
			val guardada = actual(f)
			CatalogosGuardados.cambiar(c, guardada, guardada.copia(usuario = "", clave = "", token = ""))
		}
		actividad?.avisar(getString(R.string.opds_sesion_cerrada, f.nombre))
		if (pila.isEmpty()) mostrarFuentes()
	}

	private fun conCuenta(f: Fuente) =
		if (f.servidor) clienteServidor(f).conSesion else sesionesTemporales.containsKey(f.url) || actual(f).conCuenta

	/**
	 * El catálogo pide entrar: con su documento de autenticación se usan sus
	 * etiquetas (por ejemplo «Número de carné» y «PIN»), su explicación y sus
	 * enlaces para registrarse; si entra por la web (OAuth), se abre su web.
	 */
	private fun entrar(f: Fuente, n: ClienteOpds.NecesitaEntrar, reintentar: () -> Unit) {
		val a = actividad ?: return
		if (!isAdded) return
		// Va a mandar la contraseña con HTTP Basic por una conexión sin cifrar: antes se pregunta
		if (n is ClienteOpds.SinCifrar) {
			MaterialAlertDialogBuilder(a)
				.setTitle(R.string.srv_sin_cifrar_titulo)
				.setMessage(getString(R.string.srv_sin_cifrar, f.nombre))
				.setPositiveButton(R.string.srv_sin_cifrar_si) { _, _ ->
					androidx.preference.PreferenceManager.getDefaultSharedPreferences(a).edit().putBoolean(claveSinCifrar(f), true).apply()
					reintentar()
				}
				.setNegativeButton(R.string.cancelar, null)
				.show()
			return
		}
		val doc = n.documento
		val metodo = doc?.elegido()
		if (metodo?.tipo == Opds.ENTRAR_OAUTH_IMPLICITA && metodo.entrar != null) {
			val abrirWeb = {
				pendienteOauth = f to reintentar
				lanzadorOauth.launch(ClienteOpds.direccionOauth(metodo.entrar, doc.id) to doc.titulo.ifBlank { f.nombre })
			}
			if (n.fallo) a.confirmar(getString(R.string.opds_oauth_otra_vez, f.nombre), getString(R.string.opds_entrar)) { abrirWeb() } else abrirWeb()
			return
		}
		val esOauth = metodo?.tipo == Opds.ENTRAR_OAUTH_CLAVE && metodo.entrar != null
		val c = requireContext()
		val explicacion = TextView(c).apply {
			text = listOf(doc?.descripcion.orEmpty(), n.texto ?: getString(if (n.fallo) R.string.opds_datos_no_validos else R.string.opds_pide_entrar, f.nombre))
				.filter { it.isNotBlank() }.joinToString("\n\n")
			setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
		}
		val guardada = actual(f)
		val (cUsuario, usuario) = c.campoTexto(metodo?.etiquetaUsuario?.ifBlank { null } ?: getString(R.string.opds_usuario), guardada.usuario)
		val (cClave, clave) = c.campoTexto(metodo?.etiquetaClave?.ifBlank { null } ?: getString(R.string.contrasena))
		clave.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
		cClave.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
		val recordar = MaterialCheckBox(c).apply {
			text = getString(R.string.opds_recordar)
			isChecked = true
			minHeight = dp(c, 48)
			// Con OAuth la contraseña no se guarda nunca (solo el permiso que da el catálogo)
			isVisible = !esOauth
		}
		val formulario = LinearLayout(c).apply {
			orientation = LinearLayout.VERTICAL
			val m = dp(c, 20)
			setPadding(m, m / 2, m, 0)
			addView(explicacion)
			addView(cUsuario)
			addView(cClave)
			addView(recordar)
		}
		val dialogo = MaterialAlertDialogBuilder(c)
			.setTitle(doc?.titulo?.ifBlank { null } ?: getString(R.string.opds_entrar_en, f.nombre))
			.setView(android.widget.ScrollView(c).apply { addView(formulario) })
			.setPositiveButton(R.string.opds_entrar, null)
			.setNegativeButton(R.string.cancelar, null)
			.apply {
				// Crear una cuenta o pedir ayuda, si el catálogo lo dice
				val registro = doc?.registro
				val ayuda = doc?.ayuda?.firstOrNull()
				if (registro != null) setNeutralButton(R.string.opds_crear_cuenta) { _, _ -> abrirWeb(registro) }
				else if (ayuda != null) setNeutralButton(R.string.opds_ayuda) { _, _ -> abrirWeb(ayuda) }
			}
			.show()
		if (n.fallo) cClave.error = getString(R.string.opds_datos_no_validos_campo)
		dialogo.conTeclado(if (guardada.usuario.isBlank()) usuario else clave)
		dialogo.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
			val u = usuario.text.toString().trim()
			val k = clave.text.toString()
			if (u.isBlank()) {
				cUsuario.error = getString(R.string.opds_falta_usuario)
				usuario.requestFocus()
				return@setOnClickListener
			}
			dialogo.dismiss()
			if (esOauth) {
				a.lifecycleScope.launch {
					val token = try {
						a.conEspera(getString(R.string.opds_entrar_en, f.nombre), getString(R.string.opds_entrando)) {
							withContext(Dispatchers.IO) { ClienteOpds.pedirToken(metodo!!.entrar!!, f.url, u, k) }
						}
					} catch (e: CancellationException) {
						throw e
					} catch (e: ClienteOpds.NecesitaEntrar) {
						return@launch entrar(f, ClienteOpds.NecesitaEntrar(doc, true, n.url), reintentar)
					} catch (e: Exception) {
						return@launch a.avisar(getString(R.string.error_catalogo, mensajeError(e)), mostrar = true)
					}
					guardarCuenta(f, ClienteOpds.Sesion(f.url, token = token), recordar = true)
					reintentar()
				}
			} else {
				guardarCuenta(f, ClienteOpds.Sesion(f.url, u, k), recordar.isChecked)
				reintentar()
			}
		}
	}

	// --- Cabecera ------------------------------------------------------------------------

	private fun boton(texto: String, accion: () -> Unit) = MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
		text = texto
		minHeight = dp(requireContext(), 48)
		setOnClickListener { accion() }
	}

	private fun construirCabecera() {
		val c = b.cabecera
		c.removeAllViews()
		val botones = mutableListOf<MaterialButton>()
		val nivel = pila.lastOrNull()
		if (nivel == null) {
			botones += boton(getString(R.string.anadir_catalogo)) { editarFuente(null) }
			botones += boton(getString(R.string.opds_sugeridos)) { sugeridos() }
			if (CatalogosGuardados.lista(requireContext()).any { !it.web && !it.servidor }) botones += boton(getString(R.string.opds_buscar_en_todos)) { buscarEnTodos() }
		} else {
			botones += boton(getString(R.string.subir)) { subir() }
			if (nivel.fuente != null && nivel.busqueda != null) botones += boton(getString(R.string.buscar)) { buscar() }
			if (nivel.pagina?.facetas?.isNotEmpty() == true) botones += boton(getString(R.string.opds_filtros)) { filtros() }
			if (nivel.fuente != null) botones += boton(getString(R.string.opds_opciones)) { opcionesLista() }
		}
		// Dos por fila: con letra grande caben y se leen enteros
		botones.chunked(2).forEach { par ->
			val fila = LinearLayout(requireContext()).apply { orientation = LinearLayout.HORIZONTAL }
			par.forEach { fila.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
			c.addView(fila)
		}
	}

	// --- Catálogos -------------------------------------------------------------------------

	private fun fuentes() = CatalogosGuardados.lista(requireContext())

	private fun mostrarFuentes(enfocar: Boolean = true, enfocarEn: Int = 0) {
		pila.clear()
		atras.isEnabled = false
		filas = fuentes().map { Fila.DeFuente(it) }
		construirCabecera()
		ponerTitulo()
		refrescar(getString(R.string.fuentes_opds_ayuda), enfocarEn = enfocarEn.coerceIn(0, (filas.size - 1).coerceAtLeast(0)), enfocar = enfocar)
	}

	/** Qué es lo que se añade: se averigua al guardar, un catálogo OPDS, la web de una biblioteca o un servidor de biblioteca con su API. */
	private enum class Tipo { AVERIGUAR, OPDS, WEB, SERVIDOR }

	/**
	 * Añadir o editar un catálogo o una biblioteca web. Si no se dice qué es,
	 * al guardar se comprueba la dirección: si es un catálogo OPDS, se lista en
	 * la app (si es la portada de un servidor, se prueban sus rutas OPDS
	 * habituales); si es una página web, se abre en el navegador de la app
	 * (como Tiflolibros). Usuario y contraseña pueden ir también en la
	 * dirección (https://usuario:contraseña@servidor/opds).
	 */
	private fun editarFuente(original: Fuente?, url0: String? = null, nombre0: String? = null) {
		val c = requireContext()
		val ayuda = TextView(c).apply {
			text = getString(R.string.opds_ayuda_anadir)
			setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
		}
		val (cNombre, nombre) = c.campoTexto(getString(R.string.nombre), original?.nombre ?: nombre0.orEmpty())
		val (cUrl, url) = c.campoTexto(getString(R.string.direccion_web), original?.url ?: url0 ?: "https://")
		val (cUsuario, usuario) = c.campoTexto(getString(R.string.usuario_opcional), original?.usuario.orEmpty())
		val (cClave, clave) = c.campoTexto(getString(R.string.clave_opcional), original?.clave.orEmpty())
		url.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
		clave.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
		cClave.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
		var tipo = when {
			original == null -> Tipo.AVERIGUAR
			original.web -> Tipo.WEB
			original.servidor -> Tipo.SERVIDOR
			else -> Tipo.OPDS
		}
		val nombresTipo = listOf(getString(R.string.tipo_averiguar), getString(R.string.tipo_opds), getString(R.string.tipo_web), getString(R.string.tipo_servidor))
		val botonTipo = MaterialButton(c, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { minHeight = dp(c, 48) }
		fun ponerTipo() {
			botonTipo.text = getString(R.string.etiqueta_valor, getString(R.string.tipo_catalogo), nombresTipo[tipo.ordinal])
			// En una biblioteca web se entra en su propia página: aquí no hacen falta usuario ni contraseña
			cUsuario.isVisible = tipo != Tipo.WEB
			cClave.isVisible = tipo != Tipo.WEB
			// En un servidor de biblioteca se entra con el correo (y la contraseña no se guarda)
			cUsuario.hint = getString(if (tipo == Tipo.SERVIDOR) R.string.srv_correo_opcional else R.string.usuario_opcional)
		}
		ponerTipo()
		botonTipo.setOnClickListener {
			c.elegirUno(getString(R.string.tipo_catalogo), nombresTipo, tipo.ordinal) { i ->
				tipo = Tipo.entries[i]
				ponerTipo()
			}
		}
		val formulario = LinearLayout(c).apply {
			orientation = LinearLayout.VERTICAL
			val m = dp(c, 20)
			setPadding(m, m / 2, m, 0)
			addView(cNombre)
			addView(cUrl)
			addView(botonTipo)
			addView(cUsuario)
			addView(cClave)
			addView(ayuda)
		}
		val dialogo = MaterialAlertDialogBuilder(c)
			.setTitle(if (original == null) getString(R.string.anadir_catalogo) else getString(R.string.etiqueta_valor, getString(R.string.editar_catalogo), original.nombre))
			.setView(android.widget.ScrollView(c).apply { addView(formulario) })
			.setPositiveButton(R.string.guardar, null)
			.setNegativeButton(R.string.cancelar, null)
			.show()
		if (original == null) dialogo.conTeclado(if (url0 != null) nombre else url)
		// Guardar: si la dirección no vale, se dice en el campo (TalkBack lo lee) y la ventana sigue abierta con lo escrito
		dialogo.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
			val escrita = url.text.toString().trim().let { if (it.isNotEmpty() && !it.contains("://")) "https://$it" else it }
			val (u, usuarioEnUrl, claveEnUrl) = Opds.credencialesEnDireccion(escrita)
			if (u.length < 10 || Uri.parse(u).host.isNullOrBlank()) {
				cUrl.error = getString(R.string.cat_direccion_no_valida)
				url.requestFocus()
				return@setOnClickListener
			}
			cUrl.error = null
			dialogo.dismiss()
			val n = nombre.text.toString().trim()
			val cuentaUsuario = usuario.text.toString().trim().ifBlank { usuarioEnUrl }
			val cuentaClave = clave.text.toString().ifBlank { claveEnUrl }
			fun guardar(final: Tipo, titulo: String, direccion: String) {
				// Un servidor de biblioteca que cambia de dirección o de tipo: se sale del de antes (que olvide este móvil)
				if (original?.servidor == true && (final != Tipo.SERVIDOR || original.url != direccion)) {
					val viejo = clienteServidor(original)
					com.xebolax.lector.LectorApp.ambito.launch { runCatching { viejo.salir() } }
				}
				val web = final == Tipo.WEB
				val esServidor = final == Tipo.SERVIDOR
				// La contraseña de un servidor de biblioteca no se guarda (solo sus códigos, al entrar)
				val conCuenta = final == Tipo.OPDS
				// Si cambia la dirección o el usuario, el permiso (token) de antes ya no vale
				val token = if (original != null && original.url == direccion && original.usuario == cuentaUsuario) original.token else ""
				val nueva = Fuente(n.ifBlank { titulo.ifBlank { Uri.parse(direccion).host ?: direccion } }, direccion,
					if (conCuenta) cuentaUsuario else "", if (conCuenta) cuentaClave else "", web, if (conCuenta) token else "", esServidor)
				CatalogosGuardados.cambiar(requireContext(), original, nueva)
				mostrarFuentes(enfocarEn = fuentes().indexOfFirst { it.misma(nueva) })
				if (web && original?.web != true) actividad?.mensaje(nueva.nombre, getString(R.string.biblioteca_web_anadida, nueva.nombre))
				if (esServidor) {
					val a = actividad ?: return
					val abrir = { com.xebolax.lector.servidor.ServidorActivity.abrir(a, nueva.url, nueva.nombre) }
					// Con correo y contraseña escritos, se entra ya; si no, se piden al abrirlo
					if (cuentaUsuario.isNotBlank() && cuentaClave.isNotEmpty()) {
						a.entrarEnServidor(clienteServidor(nueva), nueva.nombre, cuentaUsuario, cuentaClave) { abrir() }
					} else abrir()
				}
			}
			when (tipo) {
				Tipo.OPDS, Tipo.WEB, Tipo.SERVIDOR -> guardar(tipo, "", u)
				Tipo.AVERIGUAR -> averiguarTipo(u, ClienteOpds.Sesion(u, cuentaUsuario, cuentaClave)) { final, titulo, direccion -> guardar(final, titulo, direccion) }
			}
		}
	}

	/** Rutas OPDS habituales de los servidores que la gente instala. */
	private val RUTAS_OPDS = listOf("/opds", "/opds/", "/opds/v1.2/catalog", "/opds/v2/catalog", "/feed.php", "/opds-books/", "/opds/root.xml", "/catalog.opds", "/opds.xml", "/api/v1/opds")

	/**
	 * ¿Es un catálogo OPDS o la web de una biblioteca? Se descarga la dirección:
	 * si se lee como catálogo (o pide entrar), catálogo; si es una página web,
	 * se prueban las rutas OPDS habituales del servidor (la portada de tu
	 * Calibre-Web, por ejemplo) y si ninguna lo es, biblioteca web. Si no se
	 * puede abrir, se pregunta.
	 */
	private fun averiguarTipo(url: String, s: ClienteOpds.Sesion, alSaber: (tipo: Tipo, titulo: String, direccion: String) -> Unit) {
		val a = actividad ?: return
		a.lifecycleScope.launch {
			// (tipo, título, dirección)
			val r: Triple<Tipo, String, String>? = try {
				a.conEspera(getString(R.string.anadir_catalogo), getString(R.string.comprobando_direccion)) {
					withContext(Dispatchers.IO) {
						// ¿Un servidor de biblioteca con su API? Se pregunta sin mandar ningún dato
						if (com.xebolax.lector.servidor.ClienteServidor.esServidor(url)) return@withContext Triple(Tipo.SERVIDOR, "", url)
						fun probar(direccion: String, sesion: ClienteOpds.Sesion): Pair<Boolean, String>? = try {
							val res = ClienteOpds.texto(direccion, sesion)
							runCatching { Opds.leer(res.texto, res.url) }.getOrNull()?.let { true to it.titulo }
								?: (false to runCatching { nombreDeTitulo(org.jsoup.Jsoup.parse(res.texto).title()) }.getOrDefault(""))
						} catch (e: ClienteOpds.NecesitaEntrar) {
							// Pide entrar: es un catálogo con cuenta (al abrirlo se piden los datos)
							true to (e.documento?.titulo.orEmpty())
						}
						val primero = probar(url, s) ?: return@withContext null
						if (primero.first) return@withContext Triple(Tipo.OPDS, primero.second, url)
						// Una web: ¿es la portada de un servidor con OPDS?
						val origen = Uri.parse(url).let { "${it.scheme}://${it.encodedAuthority}" }
						val ruta = Uri.parse(url).path.orEmpty().trimEnd('/')
						for (r in (RUTAS_OPDS.map { ruta + it } + RUTAS_OPDS).distinct()) {
							ensureActive()
							val prueba = origen + r
							val ok = try {
								probar(prueba, ClienteOpds.Sesion(prueba, s.usuario, s.clave))
							} catch (e: ClienteOpds.ErrorHttp) {
								// 403, 429 o 503: se para (no se prueba otra dirección con la misma contraseña)
								if (e.codigo == 403 || e.codigo == 429 || e.codigo == 503) throw e
								null
							} catch (e: CancellationException) {
								throw e
							} catch (e: Exception) {
								null
							}
							if (ok?.first == true) return@withContext Triple(Tipo.OPDS, ok.second.ifBlank { primero.second }, prueba)
						}
						Triple(Tipo.WEB, primero.second, url)
					}
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				// No se pudo abrir: que lo diga quien la conoce
				a.elegir(a.getString(R.string.no_se_pudo_comprobar, mensajeError(e)), listOf(
					a.getString(R.string.tipo_web) to { alSaber(Tipo.WEB, "", url) },
					a.getString(R.string.tipo_opds) to { alSaber(Tipo.OPDS, "", url) },
					a.getString(R.string.tipo_servidor) to { alSaber(Tipo.SERVIDOR, "", url) },
				))
				return@launch
			}
			// La pestaña se cerró mientras se comprobaba: no hay dónde guardarlo
			if (!isAdded || r == null) return@launch
			alSaber(r.first, r.second, r.third)
		}
	}

	/** «Biblioteca X | Inicio» o «Inicio - Biblioteca X» → «Biblioteca X»: la parte más larga que no sea «Inicio». */
	private fun nombreDeTitulo(titulo: String): String =
		titulo.split(" | ", " - ", " – ", " — ", " · ").map { it.trim() }
			.filter { it.isNotEmpty() && it.lowercase() !in setOf("inicio", "portada", "home", "bienvenido", "bienvenida", "welcome") }
			.maxByOrNull { it.length } ?: titulo.trim()

	/** Catálogos públicos y legales que se pueden añadir con un toque. */
	private fun sugeridos() {
		val c = requireContext()
		val lista = CatalogosSugeridos.lista
		c.elegir(getString(R.string.opds_sugeridos), lista.map { s ->
			val ya = CatalogosGuardados.yaEsta(c, s.url)
			val nombre = s.nombre(c)
			val texto = getString(if (ya) R.string.opds_sugerido_ya else R.string.opds_sugerido, nombre, getString(s.descripcion))
			texto to {
				if (!ya) {
					CatalogosGuardados.cambiar(c, null, Fuente(nombre, s.url))
					actividad?.avisar(getString(R.string.opds_catalogo_anadido, nombre))
				}
				mostrarFuentes(enfocarEn = fuentes().indexOfFirst { it.url == s.url })
			}
		})
	}

	// --- Entradas --------------------------------------------------------------------

	/** Las filas de una página: grupos con su encabezado y, en «Más resultados», sin repetir el grupo. */
	private fun filasDe(p: Opds.Pagina, f: Fuente, previas: List<Fila>): List<Fila> {
		val r = mutableListOf<Fila>()
		var grupo = (previas.lastOrNull { it is Fila.DeEntrada } as? Fila.DeEntrada)?.entrada?.grupo.orEmpty()
		for (e in p.entradas) {
			if (e.grupo.isNotBlank() && e.grupo != grupo) r += Fila.Grupo(e.grupo, if (e.grupoUrl != null) getString(R.string.opds_ver_todo) else "", e.grupoUrl, f)
			grupo = e.grupo
			r += Fila.DeEntrada(e, f)
		}
		return r
	}

	/** tituloPropio: el título dado manda sobre el de la página (resultados de una búsqueda). */
	private fun cargar(titulo: String, url: String, f: Fuente, modo: Modo = Modo.NUEVO, tituloPropio: Boolean = false) {
		carga?.cancel()
		b.estado.text = getString(R.string.cargando)
		actividad?.avisar(getString(R.string.cargando), mostrar = false)
		carga = viewLifecycleOwner.lifecycleScope.launch {
			try {
				val pagina = withContext(Dispatchers.IO) {
					val r = ClienteOpds.texto(url, sesion(f))
					Opds.leer(r.texto, r.url)
				}
				// Una ficha suelta (un libro): se abre su ficha sin cambiar de lista
				if (pagina.soloUnLibro && modo == Modo.NUEVO) {
					pila.lastOrNull()?.let { mostrar(it, enfocarEn = it.abierta, enfocar = false) } ?: mostrarFuentes(enfocar = false)
					pagina.entradas.firstOrNull()?.let { ficha(it, f) }
					return@launch
				}
				val previas = if (modo == Modo.ANADIR) pila.lastOrNull()?.filas.orEmpty().filter { it !is Fila.Mas } else emptyList()
				val nuevas = previas + filasDe(pagina, f, previas) + listOfNotNull(pagina.siguiente?.let { Fila.Mas(it, f) })
				val anterior = if (modo == Modo.NUEVO) pila.lastOrNull() else pila.getOrNull(pila.size - 2)
				val heredada = anterior?.takeIf { it.fuente?.url == f.url }?.busqueda
				val nivel = Nivel(
					titulo = if (modo == Modo.ANADIR) pila.last().titulo else if (tituloPropio) titulo else pagina.titulo.ifBlank { titulo },
					url = url, fuente = f, filas = nuevas,
					pagina = if (modo == Modo.ANADIR) pila.last().pagina?.let { vieja -> Opds.Pagina(vieja.titulo, vieja.subtitulo, vieja.entradas + pagina.entradas, pagina.siguiente, vieja.anterior, vieja.primera, pagina.ultima ?: vieja.ultima, vieja.busqueda, vieja.facetas, vieja.atajos, vieja.autenticacion, vieja.web, vieja.total) } ?: pagina else pagina,
					busqueda = pagina.busqueda ?: heredada,
				)
				if (modo != Modo.NUEVO) pila.removeLastOrNull()
				if (pila.isEmpty()) fuenteAbierta = fuentes().indexOfFirst { it.url == f.url }.coerceAtLeast(0)
				pila.addLast(nivel)
				mostrar(nivel, enfocarEn = previas.size)
			} catch (e: CancellationException) {
				throw e
			} catch (e: ClienteOpds.NecesitaEntrar) {
				if (_b == null) return@launch
				b.estado.text = getString(R.string.opds_pide_entrar, f.nombre)
				entrar(f, e) { cargar(titulo, url, f, modo, tituloPropio) }
			} catch (e: Exception) {
				if (_b == null) return@launch
				// No se pudo abrir: se sigue donde se estaba
				b.estado.text = getString(R.string.error_catalogo, mensajeError(e))
				actividad?.avisar(getString(R.string.error_catalogo, mensajeError(e)))
			}
		}
	}

	private fun mostrar(nivel: Nivel, enfocarEn: Int = 0, enfocar: Boolean = true) {
		if (_b == null) return
		filas = nivel.filas
		atras.isEnabled = !isHidden
		construirCabecera()
		ponerTitulo()
		val n = filas.count { it is Fila.DeEntrada }
		val total = nivel.pagina?.total ?: -1
		val estado = when {
			n == 0 -> getString(R.string.catalogo_vacio)
			total > n -> nivel.titulo + ", " + getString(R.string.opds_n_de_total, n, total)
			else -> nivel.titulo + ", " + resources.getQuantityString(R.plurals.elementos, n, n)
		}
		refrescar(estado, enfocarEn.coerceIn(0, (filas.size - 1).coerceAtLeast(0)), enfocar)
	}

	private fun minutosHasta(hasta: Long) = ((hasta - System.currentTimeMillis() + 59_999) / 60_000).toInt().coerceAtLeast(1)

	/** Mensaje claro de un error (sin la excepción técnica). */
	private fun mensajeError(e: Throwable): String = when (e) {
		is ClienteOpds.ErrorHttp -> e.texto?.let { t ->
			if (e.hasta > 0) t + ". " + getString(R.string.srv_volver_a_probar, resources.getQuantityString(R.plurals.minutos, minutosHasta(e.hasta), minutosHasta(e.hasta))) else t
		} ?: when (e.codigo) {
			429 -> getString(R.string.srv_espera) + ". " + getString(R.string.srv_volver_a_probar, resources.getQuantityString(R.plurals.minutos, minutosHasta(e.hasta), minutosHasta(e.hasta)))
			503 -> getString(R.string.srv_mantenimiento) + ". " + getString(R.string.srv_volver_a_probar, resources.getQuantityString(R.plurals.minutos, minutosHasta(e.hasta), minutosHasta(e.hasta)))
			401 -> getString(R.string.opds_error_otro_servidor)
			403 -> getString(R.string.opds_error_403)
			404, 410 -> getString(R.string.opds_error_404)
			310 -> getString(R.string.cat_error_redirecciones)
			in 500..599 -> getString(R.string.opds_error_servidor, e.codigo)
			else -> "HTTP ${e.codigo}"
		}
		is ClienteOpds.NecesitaEntrar -> getString(R.string.cat_error_401)
		is java.net.UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException -> getString(R.string.opds_error_sin_conexion)
		is java.net.SocketTimeoutException -> getString(R.string.opds_error_tiempo)
		is javax.net.ssl.SSLException -> getString(R.string.opds_error_certificado)
		is Opds.Error -> when (e.motivo) {
			Opds.Motivo.VACIA -> getString(R.string.cat_error_vacia)
			Opds.Motivo.NO_ES_CATALOGO -> getString(R.string.cat_error_no_opds)
			Opds.Motivo.SIN_BUSCADOR -> getString(R.string.cat_error_sin_buscador)
		}
		is org.json.JSONException -> getString(R.string.cat_error_no_opds)
		is DescargaOpds.SinArchivo -> getString(R.string.opds_sin_archivo)
		is ClienteOpds.Inseguro -> getString(R.string.opds_error_inseguro)
		is ClienteOpds.SinCifrar -> getString(R.string.srv_sin_cifrar_corto)
		is com.xebolax.lector.servidor.ClienteServidor.DemasiadoGrande -> getString(R.string.srv_demasiado_grande)
		else -> e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
	}

	// --- Búsqueda, filtros y opciones ---------------------------------------------------------

	/** El buscador del nivel (las descripciones OpenSearch se piden una vez). */
	private suspend fun buscadorDe(f: Fuente, plantilla: String): Opds.Buscador = buscadores[plantilla] ?: withContext(Dispatchers.IO) {
		Opds.buscador(plantilla) { ClienteOpds.texto(it, sesion(f)).texto }
	}.also { buscadores[plantilla] = it }

	private fun buscar() {
		val nivel = pila.lastOrNull() ?: return
		val f = nivel.fuente ?: return
		val plantilla = nivel.busqueda ?: return
		val a = actividad ?: return
		a.lifecycleScope.launch {
			val bus = try {
				a.conEspera(getString(R.string.buscar), getString(R.string.cargando)) { buscadorDe(f, plantilla) }
			} catch (e: CancellationException) {
				throw e
			} catch (e: ClienteOpds.NecesitaEntrar) {
				return@launch entrar(f, e) { buscar() }
			} catch (e: Exception) {
				return@launch a.avisar(getString(R.string.error_catalogo, mensajeError(e)), mostrar = true)
			}
			if (!isAdded) return@launch
			pedirBusqueda(bus) { texto, titulo, autor ->
				val dicho = listOf(texto, titulo, autor).filter { it.isNotBlank() }.joinToString(", ")
				cargar(getString(R.string.resultados_busqueda, dicho), Opds.direccionBusqueda(bus, texto.ifBlank { listOf(titulo, autor).filter { it.isNotBlank() }.joinToString(" ") }, titulo, autor), f, tituloPropio = true)
			}
		}
	}

	/** Pide qué buscar: un cuadro, o tres (texto, título y autor) si el catálogo admite la búsqueda avanzada. */
	private fun pedirBusqueda(bus: Opds.Buscador, alBuscar: (String, String, String) -> Unit) {
		val c = requireContext()
		if (!bus.porTitulo && !bus.porAutor) {
			c.pedirTexto(getString(R.string.buscar), getString(R.string.buscar_libros)) { t -> if (t.isNotBlank()) alBuscar(t, "", "") }
			return
		}
		val (cTexto, texto) = c.campoTexto(getString(R.string.opds_buscar_texto))
		val (cTitulo, titulo) = c.campoTexto(getString(R.string.opds_buscar_titulo))
		val (cAutor, autor) = c.campoTexto(getString(R.string.opds_buscar_autor))
		cTitulo.isVisible = bus.porTitulo
		cAutor.isVisible = bus.porAutor
		val formulario = LinearLayout(c).apply {
			orientation = LinearLayout.VERTICAL
			val m = dp(c, 20)
			setPadding(m, m / 2, m, 0)
			addView(cTexto)
			addView(cTitulo)
			addView(cAutor)
		}
		val dialogo = MaterialAlertDialogBuilder(c)
			.setTitle(R.string.buscar)
			.setView(android.widget.ScrollView(c).apply { addView(formulario) })
			.setPositiveButton(R.string.buscar, null)
			.setNegativeButton(R.string.cancelar, null)
			.show()
		dialogo.conTeclado(texto)
		dialogo.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
			val t = texto.text.toString().trim()
			val ti = titulo.text.toString().trim()
			val au = autor.text.toString().trim()
			if (t.isBlank() && ti.isBlank() && au.isBlank()) {
				cTexto.error = getString(R.string.opds_escribe_algo)
				texto.requestFocus()
				return@setOnClickListener
			}
			dialogo.dismiss()
			alBuscar(t, ti, au)
		}
	}

	/** Busca en todos tus catálogos OPDS a la vez; los resultados salen agrupados por catálogo. */
	private fun buscarEnTodos() {
		val a = actividad ?: return
		val catalogos = fuentes().filter { !it.web && !it.servidor }
		if (catalogos.isEmpty()) return
		a.pedirTexto(getString(R.string.opds_buscar_en_todos), getString(R.string.buscar_libros)) { texto ->
			if (texto.isBlank()) return@pedirTexto
			a.lifecycleScope.launch {
				val av = Avance()
				val resultado = try {
					a.conEspera(getString(R.string.opds_buscar_en_todos), getString(R.string.cargando), av) {
						withContext(Dispatchers.IO) {
							val r = mutableListOf<Fila>()
							catalogos.forEachIndexed { i, f ->
								ensureActive()
								av.decir(getString(R.string.opds_buscando_en, f.nombre, i + 1, catalogos.size))
								val pagina: Opds.Pagina? = try {
									val raiz = ClienteOpds.texto(f.url, sesion(f))
									val p = Opds.leer(raiz.texto, raiz.url)
									p.busqueda?.let { pl ->
										val bus = buscadorDe(f, pl)
										val url = Opds.direccionBusqueda(bus, texto)
										val res = ClienteOpds.texto(url, sesion(f))
										Opds.leer(res.texto, res.url)
									}
								} catch (e: CancellationException) {
									throw e
								} catch (e: Exception) {
									r += Fila.Grupo(f.nombre, getString(R.string.opds_no_se_pudo_buscar, mensajeError(e)), null, f)
									return@forEachIndexed
								}
								if (pagina == null) {
									r += Fila.Grupo(f.nombre, getString(R.string.cat_error_sin_buscador), null, f)
									return@forEachIndexed
								}
								val entradas = pagina.entradas.take(60)
								r += Fila.Grupo(f.nombre, resources.getQuantityString(R.plurals.opds_resultados, entradas.size, entradas.size), null, f)
								r += entradas.map { Fila.DeEntrada(it, f) }
							}
							r
						}
					}
				} catch (e: CancellationException) {
					throw e
				} catch (e: Exception) {
					return@launch a.avisar(getString(R.string.error_catalogo, mensajeError(e)), mostrar = true)
				}
				if (_b == null) return@launch
				pila.clear()
				fuenteAbierta = 0
				val nivel = Nivel(getString(R.string.resultados_busqueda, texto), null, null, resultado, null, null)
				pila.addLast(nivel)
				mostrar(nivel)
			}
		}
	}

	/** Filtros y órdenes del catálogo (facetas), con su grupo, el activo y cuántos libros hay. */
	private fun filtros() {
		val nivel = pila.lastOrNull() ?: return
		val f = nivel.fuente ?: return
		val facetas = nivel.pagina?.facetas.orEmpty()
		requireContext().elegir(getString(R.string.opds_filtros), facetas.map { fa ->
			val partes = listOfNotNull(
				listOf(fa.grupo, fa.titulo).filter { it.isNotBlank() }.joinToString(": "),
				fa.cuenta.takeIf { it >= 0 }?.let { resources.getQuantityString(R.plurals.elementos, it, it) },
				getString(R.string.opds_activo).takeIf { fa.activo },
			)
			partes.joinToString(", ") to { cargar(nivel.titulo, fa.url, f, Modo.REEMPLAZAR) }
		})
	}

	private fun nombreAtajo(a: Opds.Atajo): String = getString(when (a) {
		Opds.Atajo.INICIO -> R.string.opds_atajo_inicio
		Opds.Atajo.NOVEDADES -> R.string.opds_atajo_novedades
		Opds.Atajo.POPULARES -> R.string.opds_atajo_populares
		Opds.Atajo.DESTACADOS -> R.string.opds_atajo_destacados
		Opds.Atajo.RECOMENDADOS -> R.string.opds_atajo_recomendados
		Opds.Atajo.ESTANTERIA -> R.string.opds_atajo_estanteria
		Opds.Atajo.SUSCRIPCIONES -> R.string.opds_atajo_suscripciones
		Opds.Atajo.TODO -> R.string.opds_atajo_todo
	})

	/** Más opciones de la lista abierta: atajos del catálogo, páginas, recargar, descargar todo, la web, la cuenta… */
	private fun opcionesLista() {
		val nivel = pila.lastOrNull() ?: return
		val f = nivel.fuente ?: return
		val p = nivel.pagina
		val o = mutableListOf<Accion>()
		p?.atajos?.filter { it.second.url != nivel.url }?.forEach { (atajo, enlace) ->
			o += getString(R.string.opds_ir_a, nombreAtajo(atajo)) to { cargar(enlace.titulo.ifBlank { nombreAtajo(atajo) }, enlace.url, f) }
		}
		p?.primera?.takeIf { it != nivel.url }?.let { u -> o += getString(R.string.opds_primera_pagina) to { cargar(nivel.titulo, u, f, Modo.REEMPLAZAR) } }
		p?.anterior?.takeIf { it != nivel.url }?.let { u -> o += getString(R.string.opds_pagina_anterior) to { cargar(nivel.titulo, u, f, Modo.REEMPLAZAR) } }
		p?.ultima?.takeIf { it != nivel.url }?.let { u -> o += getString(R.string.opds_ultima_pagina) to { cargar(nivel.titulo, u, f, Modo.REEMPLAZAR) } }
		nivel.url?.let { u -> o += getString(R.string.recargar) to { cargar(nivel.titulo, u, f, Modo.REEMPLAZAR) } }
		val libros = nivel.filas.filterIsInstance<Fila.DeEntrada>().filter { Opds.mejorDescarga(it.entrada) != null }
		if (libros.size >= 2) o += getString(R.string.opds_descargar_todos, libros.size) to { descargarTodos(libros) }
		nivel.url?.let { u ->
			if (!CatalogosGuardados.yaEsta(requireContext(), u)) o += getString(R.string.opds_guardar_lista) to {
				CatalogosGuardados.cambiar(requireContext(), null, Fuente("${f.nombre}: ${nivel.titulo}", u))
				actividad?.avisar(getString(R.string.opds_catalogo_anadido, nivel.titulo))
			}
			o += getString(R.string.opds_copiar_direccion) to { requireContext().copiar(u) }
		}
		p?.web?.let { w -> o += getString(R.string.abrir_navegador) to { abrirWeb(w) } }
		if (conCuenta(f)) o += getString(R.string.opds_cerrar_sesion) to { cerrarSesion(f) }
		else if (p?.autenticacion != null) o += getString(R.string.opds_entrar_cuenta) to {
			val a = actividad
			a?.lifecycleScope?.launch {
				val doc = try {
					withContext(Dispatchers.IO) { Opds.leerAutenticacion(ClienteOpds.texto(p.autenticacion, null).texto, p.autenticacion) }
				} catch (e: CancellationException) {
					throw e
				} catch (e: Exception) {
					null
				}
				entrar(f, ClienteOpds.NecesitaEntrar(doc, false, p.autenticacion)) { nivel.url?.let { cargar(nivel.titulo, it, f, Modo.REEMPLAZAR) } }
			}
		}
		requireContext().elegir(nivel.titulo, o)
	}

	// --- Libros --------------------------------------------------------------------------

	private fun abrirWeb(url: String) {
		try {
			startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
		} catch (_: Exception) {
			actividad?.avisar(getString(R.string.sin_app_enlace))
		}
	}

	private fun nombrePapel(papel: String): String = when (papel) {
		"traductor" -> getString(R.string.opds_papel_traductor)
		"editor" -> getString(R.string.opds_papel_editor)
		"ilustrador" -> getString(R.string.opds_papel_ilustrador)
		"artista" -> getString(R.string.opds_papel_artista)
		"narrador" -> getString(R.string.opds_papel_narrador)
		"colorista" -> getString(R.string.opds_papel_colorista)
		"entintador" -> getString(R.string.opds_papel_entintador)
		"dibujante" -> getString(R.string.opds_papel_dibujante)
		"rotulista" -> getString(R.string.opds_papel_rotulista)
		else -> getString(R.string.opds_papel_colaborador)
	}

	private fun nombreAdquisicion(a: Opds.Adquisicion?): String = getString(when (a) {
		Opds.Adquisicion.LIBRE -> R.string.opds_adq_libre
		Opds.Adquisicion.PRESTAMO -> R.string.opds_adq_prestamo
		Opds.Adquisicion.COMPRA -> R.string.opds_adq_compra
		Opds.Adquisicion.MUESTRA -> R.string.opds_adq_muestra
		Opds.Adquisicion.SUSCRIPCION -> R.string.opds_adq_suscripcion
		else -> R.string.opds_adq_descarga
	})

	/** «EPUB», «PDF», «Audio MP3»… del tipo final de un enlace. */
	private fun nombreFormato(l: Opds.Enlace): String {
		// Una edición (otra ficha): su título, idioma y año
		if (Opds.esTipoOpds(l.tipoFinal) || l.tipoFinal.contains("opds-publication")) return l.titulo.ifBlank { getString(R.string.opds_edicion) }
		val ext = Opds.extension(l.tipoFinal, l.url)
		val formato = com.xebolax.lector.formatos.Formato.deExtension(ext)
		return l.titulo.takeIf { it.isNotBlank() && it.length <= 40 }
			?: if (formato != com.xebolax.lector.formatos.Formato.DESCONOCIDO) formato.nombre(requireContext()) + " (" + ext.uppercase() + ")"
			else ext.uppercase().ifBlank { l.tipoFinal.substringAfter('/').substringBefore(';') }
	}

	/** Cómo se consigue: «EPUB, descarga libre», «Préstamo, con DRM», «Compra, 9,99 EUR». */
	private fun describirEnlace(l: Opds.Enlace): String = listOfNotNull(
		nombreFormato(l),
		nombreAdquisicion(l.adquisicion),
		l.precio.takeIf { it.isNotBlank() },
		getString(R.string.opds_con_drm_corto).takeIf { l.conDrm },
		disponibilidad(l.disponibilidad),
	).joinToString(", ")

	private fun disponibilidad(d: String): String? = when (d.lowercase()) {
		"available" -> getString(R.string.opds_disp_disponible)
		"unavailable" -> getString(R.string.opds_disp_no_disponible)
		"reserved" -> getString(R.string.opds_disp_reservado)
		"ready" -> getString(R.string.opds_disp_listo)
		else -> null
	}

	private fun idioma(codigo: String): String = codigo.split(',').map { it.trim() }.filter { it.isNotBlank() }.joinToString(", ") { c ->
		java.util.Locale.forLanguageTag(c).getDisplayLanguage(resources.configuration.locales[0]).ifBlank { c }
			.replaceFirstChar { it.titlecase(resources.configuration.locales[0]) }
	}

	/** Lo que dice la fila de un libro o de una lista, en una línea (estado primero). */
	private fun detalleEntrada(e: Opds.Entrada): String {
		val tipo = when {
			e.catalogo != null -> getString(R.string.opds_tipo_catalogo)
			e.esLibro -> {
				val conseguir = e.adquisiciones.map { it.adquisicion }.distinct()
				when {
					e.adquisiciones.isNotEmpty() && e.adquisiciones.all { it.conDrm } -> getString(R.string.opds_libro_drm)
					Opds.mejorDescarga(e) != null -> getString(R.string.tipo_libro)
					Opds.Adquisicion.PRESTAMO in conseguir -> getString(R.string.opds_libro_prestamo)
					Opds.Adquisicion.COMPRA in conseguir -> getString(R.string.opds_libro_compra)
					e.pse != null -> getString(R.string.opds_libro_paginas)
					else -> getString(R.string.tipo_libro)
				}
			}
			e.navegacion != null -> if (e.cuenta >= 0) getString(R.string.opds_lista_con, e.cuenta) else getString(R.string.tipo_lista)
			else -> ""
		}
		val serie = e.serie.takeIf { it.isNotBlank() }?.let { if (e.numeroSerie.isNotBlank()) getString(R.string.opds_serie_numero, it, e.numeroSerie) else it }
		val precio = e.adquisiciones.firstOrNull { it.precio.isNotBlank() }?.precio
		return listOfNotNull(tipo.ifBlank { null }, e.autor.ifBlank { null }, serie, e.fecha.take(4).ifBlank { null }, precio, e.resumen.take(140).ifBlank { null })
			.joinToString(" · ")
	}

	/** Ficha del libro: si el catálogo la da resumida, se pide la completa. */
	private fun ficha(e: Opds.Entrada, f: Fuente) {
		val a = actividad ?: return
		a.lifecycleScope.launch {
			var entrada = e
			if (e.fichaCompleta != null && (e.resumen.isBlank() || e.adquisiciones.isEmpty())) {
				entrada = try {
					a.conEspera(e.titulo, getString(R.string.cargando)) {
						withContext(Dispatchers.IO) {
							val r = ClienteOpds.texto(e.fichaCompleta, sesion(f))
							Opds.leer(r.texto, r.url).entradas.firstOrNull { it.esLibro } ?: e
						}
					}
				} catch (ex: CancellationException) {
					throw ex
				} catch (ex: ClienteOpds.NecesitaEntrar) {
					return@launch entrar(f, ex) { ficha(e, f) }
				} catch (ex: Exception) {
					e
				}
			}
			val ya = withContext(Dispatchers.IO) { DescargaOpds.yaDescargado(a, entrada) }
			if (_b != null) mostrarFicha(entrada, f, ya)
		}
	}

	private fun textoFicha(e: Opds.Entrada, ya: Long?): String {
		val l = mutableListOf<String>()
		if (ya != null) l += getString(R.string.catalogo_ya_lo_tienes)
		if (e.subtitulo.isNotBlank()) l += e.subtitulo
		if (e.autores.isNotEmpty()) l += getString(R.string.opds_ficha_autoria, e.autor)
		e.colaboradores.groupBy { it.first }.forEach { (papel, gente) -> l += getString(R.string.etiqueta_valor, nombrePapel(papel), gente.joinToString(", ") { it.second }) }
		if (e.serie.isNotBlank()) l += getString(R.string.opds_ficha_serie, if (e.numeroSerie.isNotBlank()) getString(R.string.opds_serie_numero, e.serie, e.numeroSerie) else e.serie)
		if (e.editorial.isNotBlank()) l += getString(R.string.opds_ficha_editorial, e.editorial)
		if (e.fecha.isNotBlank()) l += getString(R.string.opds_ficha_fecha, e.fecha)
		if (e.idioma.isNotBlank()) l += getString(R.string.opds_ficha_idioma, idioma(e.idioma))
		if (e.paginas > 0) l += resources.getQuantityString(R.plurals.opds_paginas, e.paginas, e.paginas)
		if (e.duracion > 0) l += getString(R.string.opds_ficha_duracion, requireContext().tiempoHablado(e.duracion * 1000L, conSegundos = false))
		if (e.temas.isNotEmpty()) l += getString(R.string.opds_ficha_temas, e.temas.take(12).joinToString(", "))
		if (e.derechos.isNotBlank()) l += getString(R.string.opds_ficha_derechos, e.derechos)
		val formas = e.adquisiciones.map { describirEnlace(it) }.distinct()
		if (formas.isNotEmpty()) l += getString(R.string.opds_ficha_formas, formas.joinToString("; "))
		if (e.pse != null && e.pse.cuenta > 0) l += resources.getQuantityString(R.plurals.opds_paginas_streaming, e.pse.cuenta, e.pse.cuenta)
		if (e.adquisiciones.isNotEmpty() && e.adquisiciones.all { it.conDrm }) l += getString(R.string.opds_aviso_drm)
		if (e.resumen.isNotBlank()) l += e.resumen.take(4000)
		return l.joinToString("\n\n")
	}

	private fun mostrarFicha(e: Opds.Entrada, f: Fuente, ya: Long?) {
		val a = actividad ?: return
		val descargables = Opds.ordenarDescargas(e.adquisiciones.filter { !it.conDrm && it.adquisicion in setOf(Opds.Adquisicion.LIBRE, Opds.Adquisicion.DESCARGA) })
		val prestamo = e.adquisiciones.firstOrNull { it.adquisicion == Opds.Adquisicion.PRESTAMO && !it.conDrm }
		val muestras = e.adquisiciones.filter { it.adquisicion == Opds.Adquisicion.MUESTRA && !it.conDrm }
		val compra = e.adquisiciones.firstOrNull { it.adquisicion == Opds.Adquisicion.COMPRA }
		val suscripcion = e.adquisiciones.firstOrNull { it.adquisicion == Opds.Adquisicion.SUSCRIPCION }
		val principal: Accion? = when {
			ya != null -> getString(R.string.abrir) to { Abiertos.abrirPantalla(a, ya) }
			descargables.isNotEmpty() -> getString(R.string.descargar_y_leer) to { descargar(e, descargables.first(), f) }
			prestamo != null -> getString(R.string.opds_pedir_prestado) to { descargar(e, prestamo, f) }
			e.pse != null -> getString(R.string.opds_descargar_paginas) to { descargarPaginas(e, f) }
			compra != null -> getString(R.string.opds_comprar_web) to { abrirWeb(compra.url) }
			suscripcion != null -> getString(R.string.opds_suscribirse_web) to { abrirWeb(suscripcion.url) }
			else -> null
		}
		val otras = mutableListOf<Accion>()
		if (ya != null && descargables.isNotEmpty()) otras += getString(R.string.descargar_otra_vez) to { descargar(e, descargables.first(), f) }
		if (descargables.size > 1) otras += getString(R.string.otro_formato) to {
			requireContext().elegir(getString(R.string.otro_formato), descargables.map { d -> describirEnlace(d) to { descargar(e, d, f) } })
		}
		muestras.forEach { m -> otras += getString(R.string.opds_leer_muestra_de, nombreFormato(m)) to { descargarMuestra(e, m, f) } }
		if (e.pse != null && principal?.first != getString(R.string.opds_descargar_paginas)) otras += getString(R.string.opds_descargar_paginas) to { descargarPaginas(e, f) }
		if (compra != null && principal?.first != getString(R.string.opds_comprar_web)) otras += getString(R.string.opds_comprar_web) to { abrirWeb(compra.url) }
		e.autores.filter { it.url != null }.forEach { p -> otras += getString(R.string.opds_mas_de, p.nombre) to { cargar(p.nombre, p.url!!, f) } }
		e.relacionados.forEach { r -> otras += getString(R.string.opds_ir_a, r.titulo.ifBlank { getString(R.string.opds_relacionados) }) to { cargar(r.titulo.ifBlank { e.titulo }, r.url, f) } }
		e.web?.let { w -> otras += getString(R.string.abrir_navegador) to { abrirWeb(w) } }
		val compartir = e.web ?: e.fichaCompleta
		compartir?.let { u ->
			otras += getString(R.string.opds_copiar_enlace) to { requireContext().copiar(u) }
			otras += getString(R.string.compartir) to {
				startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, listOf(e.titulo, e.autor, u).filter { it.isNotBlank() }.joinToString("\n")), getString(R.string.compartir)))
			}
		}
		val dialogo = MaterialAlertDialogBuilder(requireContext())
			.setTitle(e.titulo)
			.setMessage(textoFicha(e, ya).ifBlank { e.titulo })
			.setNegativeButton(R.string.cerrar, null)
		principal?.let { (texto, accion) -> dialogo.setPositiveButton(texto) { _, _ -> accion() } }
		if (otras.isNotEmpty()) dialogo.setNeutralButton(R.string.opds_mas_opciones) { _, _ -> requireContext().elegir(e.titulo, otras) }
		dialogo.show()
	}

	/** Descarga un libro (o lo pide prestado) y lo abre. */
	private fun descargar(e: Opds.Entrada, d: Opds.Enlace, f: Fuente, abrirAlTerminar: Boolean = true) {
		val a = actividad ?: return
		a.lifecycleScope.launch {
			val av = Avance()
			try {
				val id = a.conEspera(getString(R.string.descargar_y_leer), getString(R.string.descargando_libro, e.titulo), av) {
					withContext(Dispatchers.IO) { DescargaOpds.descargar(a, e, d, sesion(f)) { av.decir(it) } }
				}
				a.avisar(a.getString(R.string.libro_descargado, e.titulo))
				if (abrirAlTerminar) Abiertos.abrirPantalla(a, id)
			} catch (ex: CancellationException) {
				throw ex
			} catch (ex: ClienteOpds.NecesitaEntrar) {
				entrar(f, ex) { descargar(e, d, f, abrirAlTerminar) }
			} catch (ex: DescargaOpds.ConDrm) {
				a.mensaje(e.titulo, getString(R.string.opds_aviso_drm))
			} catch (ex: DescargaOpds.ConLaWeb) {
				abrirWeb(ex.url)
			} catch (ex: Exception) {
				a.avisar(a.getString(R.string.error_descarga, mensajeError(ex)), mostrar = true)
			}
		}
	}

	/** La muestra se descarga como un libro más (con «muestra» en el título para no confundirla). */
	private fun descargarMuestra(e: Opds.Entrada, m: Opds.Enlace, f: Fuente) {
		val muestra = Opds.Entrada(titulo = getString(R.string.opds_titulo_muestra, e.titulo), autores = e.autores, resumen = e.resumen, adquisiciones = listOf(m))
		descargar(muestra, m, f)
	}

	/** Cómic por streaming (OPDS-PSE): se bajan sus páginas en un CBZ y se abre. */
	private fun descargarPaginas(e: Opds.Entrada, f: Fuente) {
		val a = actividad ?: return
		val pse = e.pse ?: return
		a.lifecycleScope.launch {
			val av = Avance()
			try {
				val id = a.conEspera(getString(R.string.opds_descargar_paginas), getString(R.string.descargando_libro, e.titulo), av) {
					withContext(Dispatchers.IO) { DescargaOpds.descargarPaginas(a, e, pse, sesion(f)) { av.decir(it) } }
				}
				a.avisar(a.getString(R.string.libro_descargado, e.titulo))
				Abiertos.abrirPantalla(a, id)
			} catch (ex: CancellationException) {
				throw ex
			} catch (ex: ClienteOpds.NecesitaEntrar) {
				entrar(f, ex) { descargarPaginas(e, f) }
			} catch (ex: Exception) {
				a.avisar(a.getString(R.string.error_descarga, mensajeError(ex)), mostrar = true)
			}
		}
	}

	/** Descarga a la biblioteca todos los libros de la lista (los que ya tienes se saltan). */
	private fun descargarTodos(libros: List<Fila.DeEntrada>) {
		val a = actividad ?: return
		a.confirmar(getString(R.string.opds_descargar_todos_confirmar, libros.size), getString(R.string.opds_descargar)) {
			a.lifecycleScope.launch {
				val av = Avance()
				var hechos = 0
				var ya = 0
				var fallos = 0
				val titulo = a.getString(R.string.opds_descargar)
				try {
					a.conEspera(a.getString(R.string.opds_descargar_todos, libros.size), a.getString(R.string.cargando), av) {
						withContext(Dispatchers.IO) {
							libros.forEachIndexed { i, fila ->
								ensureActive()
								av.decir(a.getString(R.string.opds_libro_de, i + 1, libros.size, fila.entrada.titulo))
								if (DescargaOpds.yaDescargado(a, fila.entrada) != null) {
									ya++
									return@forEachIndexed
								}
								val d = Opds.mejorDescarga(fila.entrada) ?: return@forEachIndexed
								try {
									DescargaOpds.descargar(a, fila.entrada, d, sesion(fila.fuente))
									hechos++
								} catch (e: CancellationException) {
									throw e
								} catch (e: Exception) {
									fallos++
								}
							}
						}
					}
				} catch (e: CancellationException) {
					// Se cerró la pantalla: nada más. Con Cancelar, se dice lo que dio tiempo a descargar
					if (!kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.isActive || hechos == 0) throw e
				} catch (e: Exception) {
					a.avisar(a.getString(R.string.error_descarga, mensajeError(e)), mostrar = true)
					return@launch
				}
				if (a.isFinishing || a.isDestroyed) return@launch
				a.mensaje(titulo, a.getString(R.string.opds_descargados_resumen, hechos, ya, fallos))
			}
		}
	}

	// --- Lista ---------------------------------------------------------------------------

	private fun alElegir(fila: Fila, posicion: Int) {
		pila.lastOrNull()?.abierta = posicion
		when (fila) {
			is Fila.DeFuente -> if (fila.fuente.servidor) {
				actividad?.let { com.xebolax.lector.servidor.ServidorActivity.abrir(it, fila.fuente.url, fila.fuente.nombre) }
			} else if (fila.fuente.web) {
				actividad?.let { NavegadorBibliotecaActivity.abrir(it, fila.fuente.nombre, fila.fuente.url) }
			} else {
				fuenteAbierta = posicion
				cargar(fila.fuente.nombre, fila.fuente.url, fila.fuente)
			}
			is Fila.Mas -> cargar(pila.lastOrNull()?.titulo.orEmpty(), fila.url, fila.fuente, Modo.ANADIR)
			is Fila.Grupo -> fila.url?.let { u -> fila.fuente?.let { cargar(fila.titulo, u, it) } }
			is Fila.DeEntrada -> {
				val e = fila.entrada
				when {
					// Un catálogo de un registro: se abre como uno más (para guardarlo, «Añadir a mis catálogos»)
					e.catalogo != null -> cargar(e.titulo, e.catalogo, Fuente(e.titulo, e.catalogo))
					e.esLibro -> ficha(e, fila.fuente)
					e.navegacion != null -> cargar(e.titulo, e.navegacion, fila.fuente)
					e.fichaCompleta != null -> ficha(e, fila.fuente)
					e.web != null -> abrirWeb(e.web)
					else -> ficha(e, fila.fuente)
				}
			}
		}
	}

	private fun refrescar(estado: String, enfocarEn: Int = 0, enfocar: Boolean = true) {
		b.estado.text = estado
		@Suppress("NotifyDataSetChanged")
		b.recycler.adapter?.notifyDataSetChanged()
		(b.recycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(enfocarEn, 0)
		if (!enfocar) return
		b.recycler.postDelayed({
			val v = _b?.recycler?.findViewHolderForAdapterPosition(enfocarEn)?.itemView ?: return@postDelayed
			if (requireContext().lectorActivo()) v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
		}, 150)
	}

	private fun accionesDe(fila: Fila, posicion: Int): List<Accion> = when (fila) {
		is Fila.DeFuente -> {
			val f = fila.fuente
			listOfNotNull(
				getString(R.string.abrir) to { alElegir(fila, posicion) },
				getString(R.string.editar_catalogo) to { editarFuente(f) },
				(getString(R.string.opds_cerrar_sesion) to { cerrarSesion(f) }).takeIf { !f.web && conCuenta(f) },
				getString(R.string.opds_copiar_direccion) to { requireContext().copiar(f.url) },
			) + (fuentes().let { todas -> todas.firstOrNull { it.misma(f) }?.let { yo -> requireContext().accionesOrden(todas, yo) { nueva ->
				CatalogosGuardados.guardar(requireContext(), nueva)
				mostrarFuentes(enfocarEn = nueva.indexOfFirst { it.misma(f) })
			} } }.orEmpty()) + listOf(
				getString(R.string.borrar) to {
					actividad?.confirmar(getString(R.string.confirmar_borrar_fuente, f.nombre), getString(R.string.borrar)) {
						// Un servidor de biblioteca: se sale (el servidor olvida este dispositivo) y se borran sus códigos
						if (f.servidor) {
							val cli = clienteServidor(f)
							com.xebolax.lector.LectorApp.ambito.launch { runCatching { cli.salir() } }
						}
						CatalogosGuardados.guardar(requireContext(), fuentes().filterNot { it.misma(f) })
						sesionesTemporales.remove(f.url)
						androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext()).edit().remove(claveSinCifrar(f)).apply()
						mostrarFuentes(enfocarEn = posicion)
					}
				},
			)
		}
		is Fila.DeEntrada -> {
			val e = fila.entrada
			val r = mutableListOf<Accion>()
			if (e.catalogo != null) {
				val ya = CatalogosGuardados.yaEsta(requireContext(), e.catalogo)
				r += getString(R.string.abrir) to { alElegir(fila, posicion) }
				r += (if (ya) getString(R.string.opds_ya_en_mis) else getString(R.string.opds_anadir_a_mis)) to {
					if (!ya) {
						CatalogosGuardados.cambiar(requireContext(), null, Fuente(e.titulo, e.catalogo))
						actividad?.avisar(getString(R.string.opds_catalogo_anadido, e.titulo))
						@Suppress("NotifyDataSetChanged")
						b.recycler.adapter?.notifyDataSetChanged()
					} else actividad?.avisar(getString(R.string.opds_ya_en_mis))
				}
			} else if (e.esLibro || e.fichaCompleta != null) {
				r += getString(R.string.opds_ver_ficha) to { pila.lastOrNull()?.abierta = posicion; ficha(e, fila.fuente) }
				val mejor = Opds.mejorDescarga(e)
				if (mejor != null) r += getString(R.string.descargar_y_leer) to { pila.lastOrNull()?.abierta = posicion; descargar(e, mejor, fila.fuente) }
				val otras = Opds.ordenarDescargas(e.adquisiciones.filter { !it.conDrm && it.adquisicion in setOf(Opds.Adquisicion.LIBRE, Opds.Adquisicion.DESCARGA) })
				if (otras.size > 1) r += getString(R.string.otro_formato) to {
					requireContext().elegir(getString(R.string.otro_formato), otras.map { d -> describirEnlace(d) to { descargar(e, d, fila.fuente) } })
				}
				e.adquisiciones.firstOrNull { it.adquisicion == Opds.Adquisicion.MUESTRA && !it.conDrm }?.let { m ->
					r += getString(R.string.opds_leer_muestra) to { descargarMuestra(e, m, fila.fuente) }
				}
				e.autores.firstOrNull { it.url != null }?.let { p -> r += getString(R.string.opds_mas_de, p.nombre) to { cargar(p.nombre, p.url!!, fila.fuente) } }
				e.web?.let { w -> r += getString(R.string.abrir_navegador) to { abrirWeb(w) } }
			} else {
				r += getString(R.string.abrir) to { alElegir(fila, posicion) }
				e.web?.let { w -> r += getString(R.string.abrir_navegador) to { abrirWeb(w) } }
			}
			r
		}
		is Fila.Grupo -> if (fila.url != null) listOf(getString(R.string.opds_ver_todo) to { alElegir(fila, posicion) }) else emptyList()
		is Fila.Mas -> emptyList()
	}

	private inner class Vista(val f: ItemListaBinding) : RecyclerView.ViewHolder(f.root)

	private inner class Adaptador : RecyclerView.Adapter<Vista>() {
		// Ids estables: al cambiar la lista, TalkBack no pierde el foco
		init { setHasStableIds(true) }
		override fun getItemId(posicion: Int): Long = when (val f = filas[posicion]) {
			is Fila.DeFuente -> ("f" + f.fuente.url + f.fuente.nombre).hashCode().toLong()
			is Fila.DeEntrada -> ("e" + f.entrada.titulo + f.entrada.autor + f.entrada.adquisiciones.firstOrNull()?.url.orEmpty() + f.entrada.navegacion.orEmpty()).hashCode().toLong() * 31 + posicion
			is Fila.Grupo -> ("g" + f.titulo + f.detalle).hashCode().toLong() * 31 + posicion
			is Fila.Mas -> ("m" + f.url).hashCode().toLong()
		}
		override fun getItemCount() = filas.size

		override fun onCreateViewHolder(padre: ViewGroup, tipo: Int) = Vista(ItemListaBinding.inflate(LayoutInflater.from(padre.context), padre, false))

		override fun onBindViewHolder(v: Vista, posicion: Int) {
			val fila = filas[posicion]
			val (texto, detalle) = when (fila) {
				is Fila.DeFuente -> fila.fuente.nombre to when {
					fila.fuente.web -> getString(R.string.biblioteca_web_detalle)
					fila.fuente.servidor -> getString(if (conCuenta(fila.fuente)) R.string.srv_detalle_con_cuenta else R.string.srv_detalle, Uri.parse(fila.fuente.url).host.orEmpty())
					conCuenta(fila.fuente) -> getString(R.string.opds_con_cuenta, Uri.parse(fila.fuente.url).host.orEmpty())
					else -> Uri.parse(fila.fuente.url).host.orEmpty()
				}
				is Fila.Mas -> getString(R.string.mas_resultados) to ""
				is Fila.Grupo -> fila.titulo to fila.detalle
				is Fila.DeEntrada -> fila.entrada.titulo to detalleEntrada(fila.entrada)
			}
			v.f.texto.text = texto
			v.f.detalle.text = detalle
			v.f.detalle.isVisible = detalle.isNotBlank()
			v.f.root.contentDescription = listOf(texto, detalle).filter { it.isNotBlank() }.joinToString(", ")
			// Los grupos son encabezados (se salta de uno a otro con TalkBack)
			ViewCompat.setAccessibilityHeading(v.f.root, fila is Fila.Grupo)
			val pulsable = fila !is Fila.Grupo || fila.url != null
			v.f.root.isClickable = pulsable
			v.f.root.isFocusable = true
			v.f.root.setOnClickListener(if (pulsable) View.OnClickListener { alElegir(fila, v.bindingAdapterPosition.coerceAtLeast(0)) } else null)
			val acciones = accionesDe(fila, posicion)
			v.f.root.accionesAccesibles(acciones, ZonaAcciones.CATALOGO)
			v.f.root.setOnLongClickListener {
				if (acciones.isEmpty()) false else {
					requireContext().elegir(texto.take(60), acciones)
					true
				}
			}
			if (acciones.isEmpty()) v.f.root.isLongClickable = false
		}
	}
}
