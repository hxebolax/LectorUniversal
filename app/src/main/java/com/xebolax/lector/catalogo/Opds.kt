package com.xebolax.lector.catalogo

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URL
import java.net.URLEncoder

/**
 * Catálogos de libros OPDS: lee OPDS 1.2 (Atom), OPDS 2.0 (JSON), el
 * documento de autenticación de OPDS (Authentication for OPDS 1.0) y las
 * descripciones de búsqueda OpenSearch. Solo lee; descargar y entrar con
 * usuario y contraseña lo hace ClienteOpds.
 *
 * Lo que se entiende de un catálogo:
 * - Listas de navegación y de libros, con sus páginas (siguiente, anterior,
 *   primera y última) y sus grupos (las colecciones de OPDS 1.2 y los
 *   «groups» de OPDS 2).
 * - Filtros y órdenes (facetas), con el grupo, el activo y cuántos libros hay.
 * - Atajos del catálogo: inicio, novedades, populares, destacados,
 *   recomendados, tu estantería, tus suscripciones y el recorrido completo.
 * - Cada libro con sus formas de conseguirlo (descarga libre, descarga,
 *   préstamo, compra, muestra, suscripción), su adquisición indirecta (por
 *   ejemplo un ACSM de Adobe o una licencia LCP: libros con DRM, que se avisan
 *   y no se intentan abrir), su precio y si está disponible; además autores
 *   (con el enlace a sus libros), serie, editorial, idioma, temas, derechos,
 *   páginas, duración, enlaces relacionados y la ficha completa.
 * - Búsqueda sencilla y avanzada (título y autor) con plantillas OpenSearch
 *   o plantillas URI de OPDS 2.
 * - Registros de catálogos de OPDS 2 («catalogs»): cada uno se puede abrir o
 *   añadir a tus catálogos.
 * - Páginas para cómics por streaming (OPDS-PSE de Komga, Kavita…).
 *
 * No depende de Android (salvo org.json): se prueba también en el PC.
 */
object Opds {

	// --- Relaciones de OPDS ------------------------------------------------------------------

	const val ADQUISICION = "http://opds-spec.org/acquisition"
	const val DOC_AUTENTICACION = "http://opds-spec.org/auth/document"
	const val TIPO_AUTENTICACION = "application/opds-authentication+json"
	/** Token de Palace/Library Simplified: primero el token, luego el archivo (no es DRM). */
	const val TIPO_TOKEN = "application/vnd.librarysimplified.bearer-token+json"

	/** Solo se puede leer o escuchar en línea, en su web. */
	fun esEnLinea(tipo: String) = tipo.contains("streaming-media")

	/** El documento de autenticación (también con el tipo que usa Palace). */
	fun esTipoAutenticacion(tipo: String) = tipo.contains("opds-authentication") || tipo.contains("opds.authentication")
	const val FACETA = "http://opds-spec.org/facet"
	const val PSE = "http://vaemendis.net/opds-pse/stream"
	const val ENTRAR_BASICA = "http://opds-spec.org/auth/basic"
	const val ENTRAR_OAUTH_IMPLICITA = "http://opds-spec.org/auth/oauth/implicit"
	const val ENTRAR_OAUTH_CLAVE = "http://opds-spec.org/auth/oauth/password"
	/** Identificador común de los clientes OPDS para OAuth (Authentication for OPDS, 3.4.2). */
	const val CLIENTE_OAUTH = "http://opds-spec.org/auth/client"
	const val VUELTA_OAUTH = "opds://authorize/"

	/** Qué es cada atajo del catálogo (rel → clave). El texto lo pone la pantalla, en el idioma de la app. */
	val ATAJOS = linkedMapOf(
		"start" to Atajo.INICIO,
		"http://opds-spec.org/sort/new" to Atajo.NOVEDADES,
		"http://opds-spec.org/sort/popular" to Atajo.POPULARES,
		"http://opds-spec.org/featured" to Atajo.DESTACADOS,
		"http://opds-spec.org/recommended" to Atajo.RECOMENDADOS,
		"http://opds-spec.org/shelf" to Atajo.ESTANTERIA,
		"http://opds-spec.org/subscriptions" to Atajo.SUSCRIPCIONES,
		"http://opds-spec.org/crawlable" to Atajo.TODO,
	)

	enum class Atajo { INICIO, NOVEDADES, POPULARES, DESTACADOS, RECOMENDADOS, ESTANTERIA, SUSCRIPCIONES, TODO }

	/** Formas de conseguir un libro. */
	enum class Adquisicion { LIBRE, DESCARGA, PRESTAMO, COMPRA, MUESTRA, SUSCRIPCION }

	/** Tipos de archivo que llevan DRM: no se pueden abrir en la app (necesitan Adobe Digital Editions, Thorium…). */
	private val DRM = listOf(
		"application/vnd.adobe.adept+xml", "application/vnd.readium.lcp.license.v1.0+json", "application/vnd.readium.license.status.v1.0+json",
		"application/vnd.librarysimplified.axisnow+json", "application/x-mobipocket-ebook-drm", "vnd.adobe/adept+xml",
		"application/vnd.overdrive.circulation.api+json", "application/audiobook+lcp", "application/pdf+lcp", "application/epub+lcp",
		"vnd.librarysimplified.findaway.license+json", "application/kepub+zip;drm",
	)

	fun esDrm(tipo: String): Boolean {
		val t = tipo.lowercase().substringBefore(';').trim()
		return DRM.any { t == it.substringBefore(';') } || t.contains("lcp") || t.contains("adept") || t.endsWith("+drm") ||
			// Audiolibros protegidos de Feedbooks
			tipo.contains("access-restriction")
	}

	// --- Modelo ----------------------------------------------------------------------------------

	class Enlace(
		val url: String,
		val tipo: String,
		/** Relaciones separadas por espacios (en OPDS 2 puede haber varias). */
		val rel: String,
		val titulo: String = "",
		/** Adquisición indirecta: los tipos de fuera a dentro (el último es el del archivo que acabarás teniendo). */
		val indirectos: List<String> = emptyList(),
		/** Todos los tipos de la adquisición indirecta, también los de otras ramas (para saber si hay DRM). */
		val todosLosTipos: List<String> = emptyList(),
		val precio: String = "",
		/** Cuántos hay (thr:count, numberOfItems) o páginas de un cómic (pse:count); -1 si no se sabe. */
		val cuenta: Int = -1,
		/** Grupo de la faceta («Idioma», «Ordenar»…). */
		val grupo: String = "",
		/** Faceta activa ahora. */
		val activo: Boolean = false,
		/** Disponibilidad de un préstamo: available, unavailable, reserved, ready. */
		val disponibilidad: String = "",
	) {
		fun tiene(r: String) = rel.split(' ').any { it == r }

		val adquisicion: Adquisicion?
			get() {
				val rs = rel.split(' ')
				return when {
					rs.any { it.endsWith("/acquisition/open-access") } -> Adquisicion.LIBRE
					rs.any { it.endsWith("/acquisition/borrow") } -> Adquisicion.PRESTAMO
					rs.any { it.endsWith("/acquisition/buy") } -> Adquisicion.COMPRA
					rs.any { it.endsWith("/acquisition/sample") || it.endsWith("/acquisition/preview") || it == "preview" } -> Adquisicion.MUESTRA
					rs.any { it.endsWith("/acquisition/subscribe") } -> Adquisicion.SUSCRIPCION
					rs.any { it == ADQUISICION } -> Adquisicion.DESCARGA
					else -> null
				}
			}

		/** El tipo del archivo que se consigue al final. */
		val tipoFinal: String get() = indirectos.lastOrNull() ?: tipo

		/** Lleva DRM (no se podrá abrir en la app). */
		val conDrm: Boolean get() = esDrm(tipo) || todosLosTipos.any { esDrm(it) }

		/** Lleva a otra lista OPDS (por ejemplo, un préstamo que devuelve la ficha con el enlace de descarga). */
		val esOpds: Boolean get() = esTipoOpds(tipo)
	}

	class Persona(val nombre: String, val url: String? = null)

	class Entrada(
		val id: String = "",
		val titulo: String,
		val subtitulo: String = "",
		val autores: List<Persona> = emptyList(),
		/** «Traducción: X», «Narración: Y»… (ya con su papel). */
		val colaboradores: List<Pair<String, String>> = emptyList(),
		val resumen: String = "",
		val fecha: String = "",
		val editorial: String = "",
		val idioma: String = "",
		val temas: List<String> = emptyList(),
		val serie: String = "",
		val numeroSerie: String = "",
		val derechos: String = "",
		val paginas: Int = 0,
		/** Duración en segundos (audiolibros). */
		val duracion: Int = 0,
		val identificador: String = "",
		/** Otra lista (subsección). */
		val navegacion: String? = null,
		/** Cuántos libros hay en la lista a la que lleva (-1 si no se sabe). */
		val cuenta: Int = -1,
		val adquisiciones: List<Enlace> = emptyList(),
		/** Más de este autor, de la serie, relacionados… (listas a las que se puede ir). */
		val relacionados: List<Enlace> = emptyList(),
		/** Ficha completa (cuando el catálogo da una entrada resumida). */
		val fichaCompleta: String? = null,
		/** Página web del libro. */
		val web: String? = null,
		/** Grupo al que pertenece en la página (título y dónde ver todo). */
		val grupo: String = "",
		val grupoUrl: String? = null,
		/** Páginas de un cómic por streaming (OPDS-PSE): plantilla con {pageNumber}. */
		val pse: Enlace? = null,
		/** Registro de catálogos: dirección del catálogo que se puede añadir. */
		val catalogo: String? = null,
	) {
		val esLibro: Boolean get() = adquisiciones.isNotEmpty() || pse != null
		val autor: String get() = autores.joinToString(", ") { it.nombre }
	}

	class Pagina(
		val titulo: String,
		val subtitulo: String = "",
		val entradas: List<Entrada>,
		val siguiente: String? = null,
		val anterior: String? = null,
		val primera: String? = null,
		val ultima: String? = null,
		/** Plantilla de búsqueda ({searchTerms}, plantilla URI de OPDS 2) o «opensearch:<descripción>». */
		val busqueda: String? = null,
		val facetas: List<Enlace> = emptyList(),
		/** Atajos del catálogo (inicio, novedades…), con la clave en el título del enlace si no trae uno. */
		val atajos: List<Pair<Atajo, Enlace>> = emptyList(),
		/** Documento de autenticación que anuncia el catálogo. */
		val autenticacion: String? = null,
		/** Página web del catálogo. */
		val web: String? = null,
		/** Total de resultados, si lo dice (-1 si no). */
		val total: Int = -1,
		/** Es un documento de un solo libro (OPDS 2 publication o entrada Atom suelta). */
		val soloUnLibro: Boolean = false,
	)

	/** Lo que se puede buscar en un catálogo. */
	class Buscador(
		/** Plantilla ya resuelta. */
		val plantilla: String,
		/** Admite buscar por título. */
		val porTitulo: Boolean,
		/** Admite buscar por autor. */
		val porAutor: Boolean,
		/** Es una plantilla URI de OPDS 2 (RFC 6570). */
		val uri: Boolean,
	)

	class Autenticacion(
		val id: String,
		val titulo: String,
		val descripcion: String,
		val metodos: List<Metodo>,
		val registro: String? = null,
		val ayuda: List<String> = emptyList(),
		val logo: String? = null,
	) {
		class Metodo(val tipo: String, val etiquetaUsuario: String, val etiquetaClave: String, val entrar: String?, val renovar: String?)

		/** El método que usa la app: usuario y contraseña (básica o OAuth con contraseña) antes que la web. */
		fun elegido(): Metodo? = metodos.firstOrNull { it.tipo == ENTRAR_BASICA }
			?: metodos.firstOrNull { it.tipo == ENTRAR_OAUTH_CLAVE && it.entrar != null }
			?: metodos.firstOrNull { it.tipo == ENTRAR_OAUTH_IMPLICITA && it.entrar != null }
	}

	/** Error al leer: la pantalla lo dice en el idioma de la app. */
	class Error(val motivo: Motivo, val detalle: String = "") : Exception(motivo.name + if (detalle.isNotBlank()) ": $detalle" else "")
	enum class Motivo { VACIA, NO_ES_CATALOGO, SIN_BUSCADOR }

	// --- Utilidades ----------------------------------------------------------------------------

	fun esTipoOpds(tipo: String): Boolean {
		val t = tipo.lowercase()
		return t.contains("profile=opds-catalog") || t.startsWith("application/opds+json") || t.startsWith("application/opds-publication+json") ||
			(t.startsWith("application/atom+xml") && !t.contains("type=entry"))
	}

	private fun esTipoFicha(tipo: String): Boolean {
		val t = tipo.lowercase()
		return (t.startsWith("application/atom+xml") && t.contains("type=entry")) || t.startsWith("application/opds-publication+json")
	}

	private fun nombre(e: Element) = e.tagName().substringAfter(':').lowercase()
	private fun hijo(e: Element, n: String) = e.children().firstOrNull { nombre(it) == n }
	private fun hijos(e: Element, n: String) = e.children().filter { nombre(it) == n }

	/** Un atributo sin mirar su prefijo («opds:facetGroup», «thr:count», «pse:count»). */
	private fun atributo(e: Element, local: String): String =
		e.attributes().firstOrNull { it.key.substringAfter(':').equals(local, true) }?.value.orEmpty()

	fun absoluta(base: String, href: String): String {
		if (href.isBlank()) return ""
		return runCatching { URL(URL(base), href.trim()).toString() }.getOrDefault(href.trim())
			// Las llaves de las plantillas se quedan como llaves
			.replace("%7B", "{").replace("%7D", "}").replace("%7b", "{").replace("%7d", "}")
	}

	private fun limpiarHtml(s: String): String = if (s.contains('<') || s.contains('&')) Jsoup.parse(s).text().trim() else s.trim()

	private fun texto(e: Element?): String {
		e ?: return ""
		// type="xhtml" trae elementos; type="html", HTML escapado
		val bruto = if (e.children().isNotEmpty()) e.html() else e.wholeText()
		return limpiarHtml(bruto)
	}

	private fun entero(s: String): Int = s.trim().toIntOrNull() ?: s.trim().toDoubleOrNull()?.toInt() ?: -1

	// --- Lectura -------------------------------------------------------------------------------

	/** Lee un documento OPDS (Atom o JSON). base: su dirección (para los enlaces relativos). */
	fun leer(texto: String, base: String): Pagina {
		val t = texto.trimStart('﻿', ' ', '\n', '\r', '\t')
		if (t.isEmpty()) throw Error(Motivo.VACIA)
		if (t.startsWith("{")) return leerOpds2(JSONObject(t), base)
		val doc = Jsoup.parse(t, base, Parser.xmlParser())
		val raiz = doc.children().firstOrNull { it.tagName() != "#declaration" } ?: throw Error(Motivo.VACIA)
		return when (nombre(raiz)) {
			"feed" -> leerAtom(raiz, base)
			"entry" -> entradaAtom(raiz, base, "", null).let { Pagina(it.titulo, entradas = listOf(it), soloUnLibro = true) }
			"rss", "rdf" -> leerRss(raiz, base)
			else -> throw Error(Motivo.NO_ES_CATALOGO, nombre(raiz))
		}
	}

	/** ¿Se lee como catálogo? */
	fun esCatalogo(texto: String, base: String): Boolean = runCatching { leer(texto, base) }.isSuccess

	private fun enlaceAtom(l: Element, base: String): Enlace {
		// Adquisición indirecta: la primera rama de fuera a dentro y todos los tipos (para el DRM)
		val cadena = mutableListOf<String>()
		var actual: Element = l
		while (true) {
			val ind = actual.children().firstOrNull { nombre(it) == "indirectacquisition" } ?: break
			cadena += ind.attr("type")
			actual = ind
		}
		val todos = l.getAllElements().filter { nombre(it) == "indirectacquisition" }.map { it.attr("type") }
		val precio = l.children().firstOrNull { nombre(it) == "price" }?.let { p ->
			listOf(p.text().trim(), atributo(p, "currencycode")).filter { it.isNotBlank() }.joinToString(" ")
		}.orEmpty()
		return Enlace(
			url = absoluta(base, l.attr("href")),
			tipo = l.attr("type"),
			rel = l.attr("rel").trim().ifBlank { "alternate" },
			titulo = l.attr("title").trim(),
			indirectos = cadena,
			todosLosTipos = todos,
			precio = precio,
			cuenta = entero(atributo(l, "count")),
			grupo = atributo(l, "facetGroup"),
			activo = atributo(l, "activeFacet").equals("true", true),
			disponibilidad = l.children().firstOrNull { nombre(it) == "availability" }?.attr("status").orEmpty(),
		)
	}

	private fun leerAtom(raiz: Element, base: String): Pagina {
		val enlaces = hijos(raiz, "link").map { enlaceAtom(it, base) }
		fun rel(r: String) = enlaces.firstOrNull { it.tiene(r) && it.url.isNotBlank() }?.url
		val busqueda = enlaces.filter { it.tiene("search") }.let { lista ->
			// Mejor la plantilla directa de Atom; si no, la descripción OpenSearch (se lee al buscar)
			lista.firstOrNull { it.url.contains("{searchTerms") }?.url
				?: lista.firstOrNull { it.tipo.contains("opensearchdescription") }?.let { "opensearch:" + it.url }
				?: lista.firstOrNull()?.let { if (it.url.contains("{")) it.url else "opensearch:" + it.url }
		}
		val atajos = ATAJOS.mapNotNull { (r, clave) -> enlaces.firstOrNull { it.tiene(r) && it.url.isNotBlank() }?.let { clave to it } }
		val entradas = mutableListOf<Entrada>()
		for (e in hijos(raiz, "entry")) {
			val coleccion = hijos(e, "link").firstOrNull { it.attr("rel") == "collection" || it.attr("rel") == "http://opds-spec.org/group" }
			entradas += entradaAtom(e, base, coleccion?.attr("title").orEmpty(), coleccion?.attr("href")?.let { absoluta(base, it) })
		}
		return Pagina(
			titulo = texto(hijo(raiz, "title")),
			subtitulo = texto(hijo(raiz, "subtitle")),
			entradas = entradas,
			siguiente = rel("next"),
			anterior = rel("previous") ?: rel("prev"),
			primera = rel("first"),
			ultima = rel("last"),
			busqueda = busqueda,
			facetas = enlaces.filter { it.tiene(FACETA) },
			atajos = atajos,
			autenticacion = rel(DOC_AUTENTICACION),
			web = enlaces.firstOrNull { it.tiene("alternate") && it.tipo.contains("html") }?.url,
			total = hijo(raiz, "totalresults")?.text()?.let { entero(it) } ?: -1,
		)
	}

	private fun entradaAtom(e: Element, base: String, grupo: String, grupoUrl: String?): Entrada {
		val links = hijos(e, "link").map { enlaceAtom(it, base) }
		val adquisiciones = links.filter { it.adquisicion != null }
		val pse = links.firstOrNull { it.tiene(PSE) }
		val ficha = links.firstOrNull { (it.tiene("alternate") || it.tiene("self")) && esTipoFicha(it.tipo) }?.url
		// La lista a la que lleva (subsección o cualquier enlace a otra lista OPDS que no sea una adquisición)
		val navegacion = links.firstOrNull { it.tiene("subsection") && it.url.isNotBlank() }?.url
			?: links.firstOrNull { it.adquisicion == null && !it.tiene("related") && !it.tiene(PSE) && esTipoOpds(it.tipo) && !esTipoFicha(it.tipo) }?.url
		val relacionados = links.filter { l ->
			l.adquisicion == null && l.url != navegacion && esTipoOpds(l.tipo) && !esTipoFicha(l.tipo) && !l.tiene("collection") && !l.tiene("http://opds-spec.org/group")
		}
		val web = links.firstOrNull { (it.tiene("alternate") || it.rel.isBlank()) && it.tipo.contains("html") }?.url
		val autores = hijos(e, "author").mapNotNull { a ->
			val n = hijo(a, "name")?.text()?.trim().orEmpty()
			if (n.isBlank()) null else Persona(n, hijo(a, "uri")?.text()?.trim()?.takeIf { it.isNotBlank() }?.let { absoluta(base, it) })
		}
		val colaboradores = hijos(e, "contributor").mapNotNull { a -> hijo(a, "name")?.text()?.trim()?.takeIf { it.isNotBlank() }?.let { "" to it } }
		val temas = hijos(e, "category").map { c -> c.attr("label").ifBlank { c.attr("term") }.trim() }.filter { it.isNotBlank() }.distinct()
		val serieEl = e.children().firstOrNull { nombre(it) == "series" }
		val contenido = (hijo(e, "summary")?.takeIf { it.text().isNotBlank() } ?: hijo(e, "content"))
		return Entrada(
			id = hijo(e, "id")?.text()?.trim().orEmpty(),
			titulo = texto(hijo(e, "title")),
			subtitulo = e.children().firstOrNull { nombre(it) == "alternative" }?.text()?.trim().orEmpty(),
			autores = autores,
			colaboradores = colaboradores,
			resumen = texto(contenido),
			fecha = (e.children().firstOrNull { nombre(it) == "issued" } ?: hijo(e, "published"))?.text()?.trim()?.take(10).orEmpty(),
			editorial = e.children().firstOrNull { nombre(it) == "publisher" }?.text()?.trim().orEmpty(),
			idioma = e.children().filter { nombre(it) == "language" }.joinToString(", ") { it.text().trim() },
			temas = temas,
			serie = serieEl?.let { it.attr("name").ifBlank { it.text() } }?.trim().orEmpty(),
			numeroSerie = serieEl?.let { atributo(it, "position").ifBlank { atributo(it, "index") } }?.takeIf { it.isNotBlank() }
				?: e.children().firstOrNull { nombre(it) == "series_index" }?.text()?.trim().orEmpty(),
			derechos = hijo(e, "rights")?.text()?.trim().orEmpty(),
			paginas = e.children().firstOrNull { nombre(it) == "extent" }?.text()?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() } ?: 0,
			identificador = e.children().filter { nombre(it) == "identifier" }.joinToString(", ") { it.text().trim() },
			navegacion = if (adquisiciones.isEmpty() && pse == null) navegacion else null,
			cuenta = links.firstOrNull { it.url == navegacion }?.cuenta ?: -1,
			adquisiciones = adquisiciones,
			relacionados = relacionados,
			fichaCompleta = ficha,
			web = web,
			grupo = grupo,
			grupoUrl = grupoUrl,
			pse = pse,
		)
	}

	/** Un RSS con libros adjuntos (algunas bibliotecas lo ofrecen en lugar de OPDS). */
	private fun leerRss(raiz: Element, base: String): Pagina {
		val canal = hijo(raiz, "channel") ?: raiz
		val elementos = hijos(canal, "item").ifEmpty { hijos(raiz, "item") }
		val entradas = elementos.map { e ->
			val enlace = hijo(e, "link")?.text()?.trim()?.takeIf { it.isNotEmpty() } ?: hijo(e, "guid")?.text()?.trim()?.takeIf { it.startsWith("http") }
			val adjunto = hijo(e, "enclosure")?.let { Enlace(absoluta(base, it.attr("url")), it.attr("type"), ADQUISICION) }
			Entrada(
				titulo = texto(hijo(e, "title")),
				autores = listOfNotNull((e.children().firstOrNull { nombre(it) == "creator" } ?: hijo(e, "author"))?.text()?.trim()?.takeIf { it.isNotBlank() }?.let { Persona(it) }),
				resumen = texto(hijo(e, "description")),
				adquisiciones = listOfNotNull(adjunto?.takeIf { it.tipo.startsWith("audio") || it.tipo.contains("epub") || it.tipo.contains("pdf") }),
				web = enlace?.let { absoluta(base, it) },
			)
		}
		return Pagina(texto(hijo(canal, "title")), entradas = entradas)
	}

	// --- OPDS 2 ----------------------------------------------------------------------------------

	private fun lista(a: JSONArray?): List<JSONObject> = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }

	/** Un valor que puede ser texto, objeto (con «name») o lista de ellos. */
	private fun nombres(v: Any?): List<String> = when (v) {
		is JSONArray -> (0 until v.length()).flatMap { nombres(v.opt(it)) }
		is JSONObject -> listOfNotNull(v.optString("name").ifBlank { null } ?: v.optJSONObject("name")?.let { n -> n.optString("es").ifBlank { n.optString("en") }.ifBlank { n.keys().asSequence().firstOrNull()?.let { n.optString(it) } } })
		is String -> listOf(v)
		else -> emptyList()
	}.map { it.trim() }.filter { it.isNotBlank() }

	/** Títulos que pueden venir traducidos ({"es": "…", "en": "…"}). */
	private fun textoLocal(v: Any?): String = when (v) {
		is String -> v
		is JSONObject -> v.optString(java.util.Locale.getDefault().language).ifBlank { v.optString("en") }.ifBlank { v.keys().asSequence().firstOrNull()?.let { v.optString(it) }.orEmpty() }
		else -> ""
	}.trim()

	private fun personas(v: Any?, base: String): List<Persona> = when (v) {
		is JSONArray -> (0 until v.length()).flatMap { personas(v.opt(it), base) }
		is JSONObject -> {
			val n = textoLocal(v.opt("name"))
			val enlace = lista(v.optJSONArray("links")).firstOrNull { esTipoOpds(it.optString("type")) || it.optString("type").isBlank() }?.optString("href")
			if (n.isBlank()) emptyList() else listOf(Persona(n, enlace?.takeIf { it.isNotBlank() }?.let { absoluta(base, it) }))
		}
		is String -> if (v.isBlank()) emptyList() else listOf(Persona(v.trim()))
		else -> emptyList()
	}

	private fun rels(l: JSONObject): String = when (val r = l.opt("rel")) {
		is JSONArray -> (0 until r.length()).joinToString(" ") { r.optString(it) }
		is String -> r
		else -> ""
	}.trim()

	private fun enlace2(l: JSONObject, base: String): Enlace {
		val props = l.optJSONObject("properties")
		val cadena = mutableListOf<String>()
		val todos = mutableListOf<String>()
		fun recorrer(a: JSONArray?, primera: Boolean) {
			lista(a).forEachIndexed { i, ind ->
				todos += ind.optString("type")
				if (primera && i == 0) cadena += ind.optString("type")
				recorrer(ind.optJSONArray("child"), primera && i == 0)
			}
		}
		recorrer(props?.optJSONArray("indirectAcquisition"), true)
		val precio = props?.optJSONObject("price")?.let { p -> listOf(p.opt("value")?.toString().orEmpty(), p.optString("currency")).filter { it.isNotBlank() }.joinToString(" ") }.orEmpty()
		// Open Library: cada edición es una ficha aparte con su oferta (libre o préstamo) en las propiedades
		val edicion = props?.optJSONObject("edition")
		val oferta = edicion?.optJSONObject("offer") ?: props?.optJSONObject("offer")
		val relOferta = oferta?.optString("rel").orEmpty()
		val titulo = textoLocal(l.opt("title")).let { t ->
			if (edicion == null) t else {
				val idiomas = edicion.opt("language").let { v -> if (v is JSONArray) (0 until v.length()).joinToString(", ") { v.optString(it) } else v?.toString().orEmpty() }
				listOf(t, idiomas, edicion.optString("published").take(4)).filter { it.isNotBlank() }.joinToString(", ")
			}
		}
		return Enlace(
			url = absoluta(base, l.optString("href")),
			tipo = l.optString("type"),
			rel = (rels(l) + " " + relOferta).trim(),
			titulo = titulo,
			indirectos = cadena,
			todosLosTipos = todos,
			precio = precio,
			cuenta = props?.optInt("numberOfItems", -1) ?: -1,
			disponibilidad = (props?.optJSONObject("availability") ?: oferta?.optJSONObject("availability"))?.optString("state").orEmpty(),
		)
	}

	/** El documento es un solo libro (application/opds-publication+json). */
	private fun esPublicacion(o: JSONObject): Boolean =
		o.has("metadata") && !o.has("navigation") && !o.has("publications") && !o.has("groups") && !o.has("catalogs") &&
			lista(o.optJSONArray("links")).any { enlace2(it, "https://x/").adquisicion != null }

	private fun leerOpds2(o: JSONObject, base: String): Pagina {
		if (esPublicacion(o)) {
			val p = publicacion2(o, base, "", null)
			return Pagina(p.titulo, entradas = listOf(p), soloUnLibro = true)
		}
		val enlaces = lista(o.optJSONArray("links")).map { enlace2(it, base) }
		fun rel(r: String) = enlaces.firstOrNull { it.tiene(r) && it.url.isNotBlank() }?.url
		val entradas = mutableListOf<Entrada>()
		fun navegacion(l: Enlace, grupo: String = "", grupoUrl: String? = null) {
			if (l.url.isNotBlank()) entradas += Entrada(titulo = l.titulo.ifBlank { l.url }, navegacion = l.url, cuenta = l.cuenta, grupo = grupo, grupoUrl = grupoUrl)
		}
		lista(o.optJSONArray("navigation")).forEach { navegacion(enlace2(it, base)) }
		// Grupos: sus listas y sus libros, con el título del grupo (y dónde ver todo)
		lista(o.optJSONArray("groups")).forEach { g ->
			val gm = g.optJSONObject("metadata")
			val titulo = textoLocal(gm?.opt("title"))
			val todo = lista(g.optJSONArray("links")).map { enlace2(it, base) }.firstOrNull { it.tiene("self") }?.url
			val navs = lista(g.optJSONArray("navigation"))
			val pubs = lista(g.optJSONArray("publications"))
			if (navs.isEmpty() && pubs.isEmpty() && todo != null) {
				// Un grupo sin contenido a la vista: una lista a la que entrar
				entradas += Entrada(titulo = titulo, navegacion = todo, cuenta = gm?.optInt("numberOfItems", -1) ?: -1)
			} else {
				navs.forEach { navegacion(enlace2(it, base), titulo, todo) }
				pubs.forEach { entradas += publicacion2(it, base, titulo, todo) }
			}
		}
		lista(o.optJSONArray("publications")).forEach { entradas += publicacion2(it, base, "", null) }
		// Registro de catálogos
		lista(o.optJSONArray("catalogs")).forEach { c ->
			val m = c.optJSONObject("metadata")
			val ls = lista(c.optJSONArray("links")).map { enlace2(it, base) }
			val destino = (ls.firstOrNull { it.tiene("http://opds-spec.org/catalog") } ?: ls.firstOrNull { esTipoOpds(it.tipo) } ?: ls.firstOrNull { it.tiene("start") })?.url
			if (!destino.isNullOrBlank()) entradas += Entrada(
				titulo = textoLocal(m?.opt("title")).ifBlank { destino },
				resumen = limpiarHtml(textoLocal(m?.opt("description"))),
				navegacion = destino,
				catalogo = destino,
				web = ls.firstOrNull { it.tipo.contains("html") }?.url,
			)
		}
		val facetas = lista(o.optJSONArray("facets")).flatMap { f ->
			val grupo = textoLocal(f.optJSONObject("metadata")?.opt("title"))
			lista(f.optJSONArray("links")).map { l ->
				val e = enlace2(l, base)
				Enlace(e.url, e.tipo, e.rel + " " + FACETA, e.titulo, cuenta = e.cuenta, grupo = grupo, activo = e.tiene("self"))
			}
		}
		val m = o.optJSONObject("metadata")
		val atajos = ATAJOS.mapNotNull { (r, clave) -> enlaces.firstOrNull { it.tiene(r) && it.url.isNotBlank() }?.let { clave to it } }
		return Pagina(
			titulo = textoLocal(m?.opt("title")),
			subtitulo = textoLocal(m?.opt("subtitle")),
			entradas = entradas,
			siguiente = rel("next"),
			anterior = rel("previous") ?: rel("prev"),
			primera = rel("first"),
			ultima = rel("last"),
			busqueda = enlaces.firstOrNull { it.tiene("search") }?.let { s ->
				if (s.tipo.contains("opensearchdescription")) "opensearch:" + s.url else s.url
			},
			facetas = facetas,
			atajos = atajos,
			autenticacion = rel(DOC_AUTENTICACION),
			web = enlaces.firstOrNull { it.tiene("alternate") && it.tipo.contains("html") }?.url,
			total = m?.optInt("numberOfItems", -1) ?: -1,
		)
	}

	private fun publicacion2(p: JSONObject, base: String, grupo: String, grupoUrl: String?): Entrada {
		val m = p.optJSONObject("metadata") ?: JSONObject()
		val links = lista(p.optJSONArray("links")).map { enlace2(it, base) }
		val adquisiciones = links.filter { it.adquisicion != null }
		val colaboradores = listOf(
			"translator" to "traductor", "editor" to "editor", "illustrator" to "ilustrador", "artist" to "artista", "narrator" to "narrador",
			"contributor" to "", "colorist" to "colorista", "inker" to "entintador", "penciler" to "dibujante", "letterer" to "rotulista",
		).flatMap { (clave, papel) -> personas(m.opt(clave), base).map { papel to it.nombre } }
		val serie = m.optJSONObject("belongsTo")?.let { b ->
			(b.opt("series") ?: b.opt("collection")).let { s ->
				when (s) {
					is JSONArray -> s.optJSONObject(0) ?: s.optString(0).takeIf { it.isNotBlank() }
					else -> s
				}
			}
		}
		val (nombreSerie, posicion) = when (serie) {
			is JSONObject -> textoLocal(serie.opt("name")) to (serie.opt("position")?.toString().orEmpty().removeSuffix(".0"))
			is String -> serie to ""
			else -> "" to ""
		}
		val idioma = when (val l = m.opt("language")) {
			is JSONArray -> (0 until l.length()).joinToString(", ") { l.optString(it) }
			is String -> l
			else -> ""
		}
		return Entrada(
			id = m.optString("identifier"),
			titulo = textoLocal(m.opt("title")),
			subtitulo = textoLocal(m.opt("subtitle")),
			autores = personas(m.opt("author"), base),
			colaboradores = colaboradores,
			resumen = limpiarHtml(textoLocal(m.opt("description"))),
			fecha = m.optString("published").take(10),
			editorial = nombres(m.opt("publisher")).joinToString(", "),
			idioma = idioma,
			temas = nombres(m.opt("subject")).distinct(),
			serie = nombreSerie,
			numeroSerie = posicion,
			derechos = m.optString("rights"),
			paginas = m.optInt("numberOfPages", 0),
			duracion = m.optDouble("duration", 0.0).toInt(),
			identificador = m.optString("identifier"),
			adquisiciones = adquisiciones,
			relacionados = links.filter { it.adquisicion == null && esTipoOpds(it.tipo) && !esTipoFicha(it.tipo) && !it.tiene("self") },
			fichaCompleta = links.firstOrNull { it.tiene("self") && esTipoFicha(it.tipo) }?.url,
			web = links.firstOrNull { it.tipo.contains("html") }?.url ?: m.optString("identifier").takeIf { it.startsWith("http") },
			grupo = grupo,
			grupoUrl = grupoUrl,
			pse = links.firstOrNull { it.tiene(PSE) },
		)
	}

	// --- Autenticación ---------------------------------------------------------------------------

	/** Lee el documento de autenticación (application/opds-authentication+json). */
	fun leerAutenticacion(texto: String, base: String): Autenticacion {
		val o = JSONObject(texto.trimStart('﻿', ' ', '\n', '\r', '\t'))
		val enlaces = lista(o.optJSONArray("links")).map { enlace2(it, base) }
		val metodos = lista(o.optJSONArray("authentication")).map { a ->
			val etiquetas = a.optJSONObject("labels")
			val ls = lista(a.optJSONArray("links")).map { enlace2(it, base) }
			Autenticacion.Metodo(
				tipo = a.optString("type"),
				etiquetaUsuario = etiquetas?.optString("login").orEmpty(),
				etiquetaClave = etiquetas?.optString("password").orEmpty(),
				entrar = ls.firstOrNull { it.tiene("authenticate") }?.url,
				renovar = ls.firstOrNull { it.tiene("refresh") }?.url,
			)
		}
		return Autenticacion(
			id = o.optString("id").ifBlank { base },
			titulo = textoLocal(o.opt("title")),
			descripcion = limpiarHtml(textoLocal(o.opt("description"))),
			metodos = metodos,
			registro = enlaces.firstOrNull { it.tiene("register") }?.url,
			ayuda = enlaces.filter { it.tiene("help") }.map { it.url }.filter { it.isNotBlank() },
			logo = enlaces.firstOrNull { it.tiene("logo") }?.url,
		)
	}

	/** Busca en la cabecera Link de una respuesta el documento de autenticación. */
	fun autenticacionEnCabecera(link: String?, base: String): String? {
		link ?: return null
		return link.split(Regex(",(?=\\s*<)")).firstOrNull { it.contains(DOC_AUTENTICACION) }
			?.let { Regex("<([^>]+)>").find(it)?.groupValues?.get(1) }?.let { absoluta(base, it) }
	}

	// --- Búsqueda ----------------------------------------------------------------------------------

	/**
	 * El buscador de una plantilla: si es «opensearch:<descripción>», se descarga
	 * la descripción (con descargar) y se elige la plantilla de Atom (o la que
	 * haya). Dice si admite título y autor.
	 */
	fun buscador(plantilla: String, descargar: (String) -> String): Buscador {
		var p = plantilla
		if (p.startsWith("opensearch:")) {
			val desc = p.removePrefix("opensearch:")
			val d = Jsoup.parse(descargar(desc), desc, Parser.xmlParser())
			val urls = d.getAllElements().filter { nombre(it) == "url" && it.attr("template").isNotBlank() }
			val elegida = urls.sortedByDescending {
				val t = it.attr("type").lowercase()
				when {
					t.contains("profile=opds-catalog") -> 3
					t.contains("atom") -> 2
					t.contains("opds") -> 1
					else -> 0
				}
			}.firstOrNull() ?: throw Error(Motivo.SIN_BUSCADOR)
			p = absoluta(desc, elegida.attr("template"))
		}
		val uri = Regex("""\{[?&/]?[A-Za-z_]+(,[A-Za-z_]+)*\}""").containsMatchIn(p) && !p.contains("{searchTerms")
		val variables = Regex("""\{([^}]*)\}""").findAll(p).flatMap { m -> m.groupValues[1].trimStart('?', '&', '/', '+', '#').split(',') }
			.map { it.removeSuffix("?").substringAfter(':').lowercase() }.toSet()
		return Buscador(p, porTitulo = "title" in variables, porAutor = "author" in variables, uri = uri)
	}

	/** La dirección para buscar texto (y, si el buscador lo admite, título y autor). */
	fun direccionBusqueda(b: Buscador, texto: String, titulo: String = "", autor: String = ""): String {
		fun cod(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
		if (b.uri) {
			// Plantilla URI (RFC 6570): {var}, {?a,b}, {&a,b}, {/a}
			val valores = mapOf("query" to texto, "q" to texto, "searchterms" to texto, "title" to titulo, "author" to autor, "count" to "", "page" to "")
			return Regex("""\{([?&/+#]?)([^}]*)\}""").replace(b.plantilla) { m ->
				val op = m.groupValues[1]
				val pares = m.groupValues[2].split(',').map { it.trim() }.mapNotNull { v -> valores[v.lowercase()]?.takeIf { it.isNotBlank() }?.let { v to it } }
				if (pares.isEmpty()) return@replace ""
				when (op) {
					"?" -> "?" + pares.joinToString("&") { "${it.first}=${cod(it.second)}" }
					"&" -> "&" + pares.joinToString("&") { "${it.first}=${cod(it.second)}" }
					"/" -> "/" + pares.joinToString("/") { cod(it.second) }
					else -> pares.joinToString(",") { cod(it.second) }
				}
			}
		}
		// OpenSearch: {searchTerms}, {atom:title?}, {atom:author?}, {startPage?}, {count?}, {language?}…
		return Regex("""\{([^}]+)\}""").replace(b.plantilla) { m ->
			val nombre = m.groupValues[1].removeSuffix("?").substringAfter(':').lowercase()
			when (nombre) {
				"searchterms" -> cod(texto)
				"title" -> cod(titulo)
				"author" -> cod(autor)
				"startpage" -> "1"
				"startindex" -> if (m.groupValues[1].endsWith("?")) "" else "1"
				"count" -> ""
				"language" -> "*"
				"inputencoding", "outputencoding" -> "UTF-8"
				else -> ""
			}
		}
	}

	// --- Libros ------------------------------------------------------------------------------------

	/** El mejor archivo para leer (sin DRM): EPUB, luego PDF, luego otros; primero lo libre, luego la descarga. */
	fun mejorDescarga(entrada: Entrada): Enlace? = ordenarDescargas(entrada.adquisiciones.filter {
		!it.conDrm && it.adquisicion in setOf(Adquisicion.LIBRE, Adquisicion.DESCARGA)
	}).firstOrNull()

	fun ordenarDescargas(lista: List<Enlace>): List<Enlace> = lista.sortedBy {
		val t = it.tipoFinal.lowercase()
		when {
			t.contains("epub") && !it.url.contains("noimages") -> 0
			t.contains("epub") -> 1
			t.contains("fb2") -> 2
			t.contains("pdf") -> 3
			t.contains("daisy") || t.contains("x-dtbook") -> 4
			t.contains("mobi") || t.contains("kindle") || t.contains("azw") -> 5
			t.contains("comicbook") || t.contains("cbz") -> 6
			t.startsWith("audio") || t.contains("audiobook") -> 7
			t.contains("rtf") || t.contains("msword") || t.contains("officedocument") || t.contains("opendocument") -> 8
			t.contains("text/plain") -> 9
			t.contains("html") -> 10
			else -> 11
		}
	}

	/** Extensión del archivo por su tipo (o por la dirección). */
	fun extension(tipo: String, url: String): String {
		val t = tipo.lowercase()
		return when {
			t.contains("epub") -> "epub"
			t.contains("pdf") -> "pdf"
			t.contains("fb2") && t.contains("zip") -> "fbz"
			t.contains("fb2") -> "fb2"
			t.contains("x-mobi8") || t.contains("azw3") -> "azw3"
			t.contains("mobi") || t.contains("kindle") -> "mobi"
			t.contains("comicbook+zip") || t.contains("x-cbz") || t.contains("cbz") -> "cbz"
			t.contains("rtf") -> "rtf"
			t.contains("wordprocessingml") -> "docx"
			t.contains("msword") -> "doc"
			t.contains("opendocument.text") -> "odt"
			t.contains("mpeg") || t.contains("mp3") -> "mp3"
			t.contains("x-m4b") || t.contains("mp4") || t.contains("m4a") -> "m4b"
			t.contains("ogg") -> "ogg"
			t.contains("text/plain") -> "txt"
			t.contains("markdown") -> "md"
			t.contains("html") -> "html"
			t.contains("x-dtbook") || t.contains("daisy") -> "zip"
			t.contains("zip") -> "zip"
			else -> url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()
				.takeIf { Regex("[a-z0-9]{1,5}").matches(it) } ?: ""
		}
	}

	/**
	 * Credenciales escritas en la dirección (https://usuario:clave@servidor/opds):
	 * devuelve la dirección sin ellas, el usuario y la clave.
	 */
	fun credencialesEnDireccion(url: String): Triple<String, String, String> {
		val m = Regex("""^(https?://)([^/@:]+)(?::([^/@]*))?@(.+)$""").matchEntire(url.trim()) ?: return Triple(url.trim(), "", "")
		fun dec(s: String) = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
		return Triple(m.groupValues[1] + m.groupValues[4], dec(m.groupValues[2]), dec(m.groupValues[3]))
	}
}
