package com.xebolax.lector

import com.xebolax.lector.catalogo.Opds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lector de OPDS 1.2 (Atom), búsquedas y utilidades (OPDS 2 usa org.json: se prueba en el dispositivo, CatalogosTest). */
class OpdsTest {

	private val base = "https://servidor.ejemplo/opds/"

	private val navegacion = """<?xml version="1.0" encoding="UTF-8"?>
		<feed xmlns="http://www.w3.org/2005/Atom" xmlns:opds="http://opds-spec.org/2010/catalog" xmlns:thr="http://purl.org/syndication/thread/1.0"
		      xmlns:opensearch="http://a9.com/-/spec/opensearch/1.1/">
		  <title>Mi Calibre</title>
		  <opensearch:totalResults>120</opensearch:totalResults>
		  <link rel="start" href="/opds" type="application/atom+xml;profile=opds-catalog;kind=navigation"/>
		  <link rel="search" href="/opds/osd" type="application/opensearchdescription+xml"/>
		  <link rel="next" href="/opds/new?page=2" type="application/atom+xml;profile=opds-catalog;kind=acquisition"/>
		  <link rel="http://opds-spec.org/sort/new" href="/opds/new" type="application/atom+xml;profile=opds-catalog;kind=acquisition"/>
		  <link rel="http://opds-spec.org/shelf" href="/opds/shelf" type="application/atom+xml;profile=opds-catalog"/>
		  <link rel="http://opds-spec.org/facet" href="/opds/lang/es" title="Español" opds:facetGroup="Idioma" opds:activeFacet="true" thr:count="42"/>
		  <link rel="http://opds-spec.org/facet" href="/opds/lang/en" title="Inglés" opds:facetGroup="Idioma" thr:count="78"/>
		  <link rel="http://opds-spec.org/auth/document" href="/auth.json" type="application/opds-authentication+json"/>
		  <entry>
		    <title>Autores</title><id>autores</id>
		    <link type="application/atom+xml;profile=opds-catalog" href="/opds/author" thr:count="15"/>
		  </entry>
		  <entry>
		    <title>Novedades</title><id>nuevos</id>
		    <link rel="subsection" type="application/atom+xml;profile=opds-catalog;kind=acquisition" href="/opds/new"/>
		  </entry>
		</feed>"""

	private val libros = """<feed xmlns="http://www.w3.org/2005/Atom" xmlns:opds="http://opds-spec.org/2010/catalog" xmlns:dcterms="http://purl.org/dc/terms/"
		      xmlns:pse="http://vaemendis.net/opds-pse/ns" xmlns:calibre="http://calibre.kovidgoyal.net/2009/metadata">
		  <title>Novedades</title>
		  <entry>
		    <title>El Quijote</title>
		    <author><name>Miguel de Cervantes</name><uri>/opds/author/3</uri></author>
		    <dcterms:language>es</dcterms:language>
		    <dcterms:publisher>Editorial X</dcterms:publisher>
		    <dcterms:issued>1605-01-01</dcterms:issued>
		    <category term="Novela" label="Novela"/>
		    <summary>Un hidalgo &lt;b&gt;manchego&lt;/b&gt;.</summary>
		    <link rel="collection" href="/opds/series/1" title="Clásicos"/>
		    <link rel="http://opds-spec.org/acquisition/open-access" href="/get/1.epub" type="application/epub+zip"/>
		    <link rel="http://opds-spec.org/acquisition" href="/get/1.pdf" type="application/pdf"/>
		    <link rel="alternate" href="/libro/1" type="text/html"/>
		    <link rel="alternate" href="/opds/entry/1" type="application/atom+xml;type=entry;profile=opds-catalog"/>
		  </entry>
		  <entry>
		    <title>Libro con DRM</title>
		    <link rel="http://opds-spec.org/acquisition/borrow" href="/borrow/2" type="application/atom+xml;type=entry;profile=opds-catalog">
		      <opds:indirectAcquisition type="application/vnd.adobe.adept+xml">
		        <opds:indirectAcquisition type="application/epub+zip"/>
		      </opds:indirectAcquisition>
		    </link>
		  </entry>
		  <entry>
		    <title>De compra</title>
		    <link rel="http://opds-spec.org/acquisition/buy" href="/buy/3" type="text/html"><opds:price currencycode="EUR">9.99</opds:price></link>
		    <link rel="http://opds-spec.org/acquisition/sample" href="/sample/3.epub" type="application/epub+zip"/>
		  </entry>
		  <entry>
		    <title>Cómic</title>
		    <link rel="http://vaemendis.net/opds-pse/stream" href="/page/4/{pageNumber}?w={maxWidth}" type="image/jpeg" pse:count="24"/>
		  </entry>
		</feed>"""

	@Test
	fun navegacionAtajosFacetasYBusqueda() {
		val p = Opds.leer(navegacion, base)
		assertEquals("Mi Calibre", p.titulo)
		assertEquals(120, p.total)
		assertEquals(2, p.entradas.size)
		assertEquals("https://servidor.ejemplo/opds/author", p.entradas[0].navegacion)
		assertEquals(15, p.entradas[0].cuenta)
		assertEquals("https://servidor.ejemplo/opds/new", p.entradas[1].navegacion)
		assertEquals("https://servidor.ejemplo/opds/new?page=2", p.siguiente)
		assertEquals("opensearch:https://servidor.ejemplo/opds/osd", p.busqueda)
		assertEquals(2, p.facetas.size)
		assertTrue(p.facetas[0].activo)
		assertEquals("Idioma", p.facetas[0].grupo)
		assertEquals(42, p.facetas[0].cuenta)
		assertFalse(p.facetas[1].activo)
		val atajos = p.atajos.map { it.first }
		assertTrue(Opds.Atajo.INICIO in atajos && Opds.Atajo.NOVEDADES in atajos && Opds.Atajo.ESTANTERIA in atajos)
		assertEquals("https://servidor.ejemplo/auth.json", p.autenticacion)
	}

	@Test
	fun librosAdquisicionesDrmPrecioYPse() {
		val p = Opds.leer(libros, base)
		val q = p.entradas[0]
		assertEquals("Miguel de Cervantes", q.autor)
		assertEquals("https://servidor.ejemplo/opds/author/3", q.autores[0].url)
		assertEquals("es", q.idioma)
		assertEquals("Editorial X", q.editorial)
		assertEquals("1605-01-01", q.fecha)
		assertEquals(listOf("Novela"), q.temas)
		assertEquals("Un hidalgo manchego.", q.resumen)
		assertEquals("Clásicos", q.grupo)
		assertEquals("https://servidor.ejemplo/libro/1", q.web)
		assertEquals("https://servidor.ejemplo/opds/entry/1", q.fichaCompleta)
		assertTrue(q.esLibro)
		assertNull(q.navegacion)
		val mejor = Opds.mejorDescarga(q)!!
		assertEquals("https://servidor.ejemplo/get/1.epub", mejor.url)
		assertEquals(Opds.Adquisicion.LIBRE, mejor.adquisicion)

		val drm = p.entradas[1]
		val prestamo = drm.adquisiciones.single()
		assertEquals(Opds.Adquisicion.PRESTAMO, prestamo.adquisicion)
		assertTrue(prestamo.conDrm)
		assertEquals("application/epub+zip", prestamo.tipoFinal)
		assertNull(Opds.mejorDescarga(drm))

		val compra = p.entradas[2]
		assertEquals("9.99 EUR", compra.adquisiciones.first { it.adquisicion == Opds.Adquisicion.COMPRA }.precio)
		assertNotNull(compra.adquisiciones.firstOrNull { it.adquisicion == Opds.Adquisicion.MUESTRA })

		val comic = p.entradas[3]
		assertTrue(comic.esLibro)
		assertEquals(24, comic.pse!!.cuenta)
		assertTrue(comic.pse!!.url.contains("{pageNumber}"))
	}

	@Test
	fun busquedaOpenSearchConTituloYAutor() {
		val osd = """<OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/" xmlns:atom="http://www.w3.org/2005/Atom">
			<Url type="text/html" template="/web?q={searchTerms}"/>
			<Url type="application/atom+xml;profile=opds-catalog" template="/opds/search?q={searchTerms}&amp;t={atom:title?}&amp;a={atom:author?}&amp;p={startPage?}"/>
			</OpenSearchDescription>"""
		val b = Opds.buscador("opensearch:https://servidor.ejemplo/opds/osd") { osd }
		assertTrue(b.porTitulo)
		assertTrue(b.porAutor)
		assertFalse(b.uri)
		assertEquals("https://servidor.ejemplo/opds/search?q=don%20quijote&t=&a=Cervantes&p=1", Opds.direccionBusqueda(b, "don quijote", autor = "Cervantes"))
	}

	@Test
	fun busquedaPlantillaUri() {
		val b = Opds.buscador("https://openlibrary.org/opds/search{?query,language,mode,title,author}") { "" }
		assertTrue(b.uri)
		assertTrue(b.porTitulo && b.porAutor)
		assertEquals("https://openlibrary.org/opds/search?query=quijote&author=Cervantes", Opds.direccionBusqueda(b, "quijote", autor = "Cervantes"))
		val solo = Opds.buscador("https://x.org/list{?query}") { "" }
		assertEquals("https://x.org/list?query=a%20b", Opds.direccionBusqueda(solo, "a b"))
	}

	@Test
	fun credencialesEnLaDireccion() {
		val (url, usuario, clave) = Opds.credencialesEnDireccion("http://ana:se%40creta@192.168.1.10:8083/opds")
		assertEquals("http://192.168.1.10:8083/opds", url)
		assertEquals("ana", usuario)
		assertEquals("se@creta", clave)
		assertEquals(Triple("https://x.org/opds", "", ""), Opds.credencialesEnDireccion("https://x.org/opds"))
	}

	@Test
	fun extensionesYDrm() {
		assertEquals("epub", Opds.extension("application/epub+zip", ""))
		assertEquals("cbz", Opds.extension("application/vnd.comicbook+zip", ""))
		assertEquals("azw3", Opds.extension("application/x-mobi8-ebook", ""))
		assertEquals("fb2", Opds.extension("", "https://x/libro.fb2?x=1"))
		assertTrue(Opds.esDrm("application/vnd.readium.lcp.license.v1.0+json"))
		assertTrue(Opds.esDrm("application/vnd.adobe.adept+xml"))
		assertFalse(Opds.esDrm("application/vnd.librarysimplified.bearer-token+json"))
		assertFalse(Opds.esDrm("application/epub+zip"))
		assertEquals("https://x.org/a", Opds.autenticacionEnCabecera("<https://x.org/a>; rel=\"http://opds-spec.org/auth/document\"; type=\"application/opds-authentication+json\"", "https://x.org/"))
	}

	@Test
	fun entradaSuelta() {
		val p = Opds.leer("""<entry xmlns="http://www.w3.org/2005/Atom"><title>Uno</title>
			<link rel="http://opds-spec.org/acquisition" href="/1.epub" type="application/epub+zip"/></entry>""", base)
		assertTrue(p.soloUnLibro)
		assertEquals("Uno", p.entradas.single().titulo)
	}
}
