package com.xebolax.lector.catalogo

import androidx.annotation.StringRes
import com.xebolax.lector.R

/**
 * Catálogos OPDS públicos y legales que se ofrecen en «Catálogos sugeridos»
 * (comprobados en diciembre de 2026). No se incluyen los que reparten libros
 * sin permiso de sus autores.
 */
object CatalogosSugeridos {

	/** nombre: el propio del catálogo; si cambia con el idioma, nombreTraducido. */
	class Sugerido(private val nombrePropio: String, val url: String, @StringRes val descripcion: Int, @StringRes val nombreTraducido: Int = 0) {
		fun nombre(c: android.content.Context) = if (nombreTraducido != 0) c.getString(nombreTraducido) else nombrePropio
	}

	val lista = listOf(
		Sugerido("Project Gutenberg", "https://www.gutenberg.org/ebooks.opds/", R.string.opds_sug_gutenberg),
		Sugerido("", "https://www.gutenberg.org/ebooks/search.opds/?sort_order=downloads&query=l.es", R.string.opds_sug_gutenberg_es, R.string.opds_nombre_gutenberg_es),
		Sugerido("textos.info", "https://www.textos.info/catalogo.atom", R.string.opds_sug_textos),
		Sugerido("Open Library", "https://openlibrary.org/opds/", R.string.opds_sug_openlibrary),
		Sugerido("", CatalogosGuardados.IA_LIBRES, R.string.opds_sug_ia, R.string.opds_nombre_ia),
		Sugerido("", CatalogosGuardados.IA_LIBRES + "&facet_section=languages&facet_item=spanish", R.string.opds_sug_ia_es, R.string.opds_nombre_ia_es),
		Sugerido("Biblioteca Anarquista", "https://es.anarchistlibraries.net/opds", R.string.opds_sug_anarquista),
		Sugerido("Fireside Folio", "https://firesidefolio.com/opds/catalog/v2", R.string.opds_sug_fireside),
		Sugerido("unglue.it", "https://unglue.it/api/opds/", R.string.opds_sug_unglue),
		Sugerido("Wikisource (English)", "https://ws-export.wmcloud.org/opds/en/Ready_for_export.xml", R.string.opds_sug_wikisource_en),
		Sugerido("Wikisource (français)", "https://ws-export.wmcloud.org/opds/fr/Bon_pour_export.xml", R.string.opds_sug_wikisource_fr),
		Sugerido("Ebooks libres et gratuits", "https://www.ebooksgratuits.com/opds/", R.string.opds_sug_ebooksgratuits),
		Sugerido("OpenEdition", "https://opds.openedition.org/", R.string.opds_sug_openedition),
		Sugerido("Wolne Lektury", "https://wolnelektury.pl/opds/", R.string.opds_sug_wolnelektury),
		Sugerido("The Anarchist Library", "https://theanarchistlibrary.org/opds", R.string.opds_sug_anarchist_en),
		Sugerido("Standard Ebooks", "https://standardebooks.org/feeds/opds", R.string.opds_sug_standard),
		Sugerido("", "https://registry.palaceproject.io/libraries", R.string.opds_sug_palace, R.string.opds_nombre_palace),
	)
}
