package com.xebolax.lector.catalogo

import android.content.Context
import androidx.preference.PreferenceManager
import com.xebolax.lector.datos.Secretos
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tus catálogos de libros (Biblioteca, pestaña Catálogos): los OPDS y las
 * bibliotecas web. La lista va en los ajustes; la contraseña y el token de
 * cada catálogo, con las demás claves (Secretos), para que no salgan en las
 * copias sin querer.
 */
object CatalogosGuardados {

	/** web: no es un catálogo OPDS sino la web de una biblioteca (se abre en el navegador de la app). */
	/** servidor: un servidor de biblioteca con su propia API (se abre en ServidorActivity; sus códigos van cifrados aparte). */
	class Fuente(val nombre: String, val url: String, val usuario: String = "", val clave: String = "", val web: Boolean = false, val token: String = "", val servidor: Boolean = false) {
		fun sesion(): ClienteOpds.Sesion = ClienteOpds.Sesion(url, usuario, clave, token)
		val conCuenta: Boolean get() = usuario.isNotBlank() || token.isNotBlank()
		fun json(): JSONObject = JSONObject().put("nombre", nombre).put("url", url).put("usuario", usuario).put("web", web).put("servidor", servidor)
		fun copia(nombre: String = this.nombre, url: String = this.url, usuario: String = this.usuario, clave: String = this.clave, web: Boolean = this.web, token: String = this.token) =
			Fuente(nombre, url, usuario, clave, web, token, servidor)
		fun misma(otra: Fuente) = otra.url == url && otra.nombre == nombre
	}

	private const val CLAVE = "fuentes_opds"
	const val IA_LIBRES = "https://archive.org/services/opds/catalog?type=browse&section=ebooks&item=open-access"

	/** Los que vienen puestos la primera vez. */
	private fun defecto(c: Context) = listOf(
		Fuente("Project Gutenberg", "https://www.gutenberg.org/ebooks.opds/"),
		Fuente(c.getString(com.xebolax.lector.R.string.opds_nombre_gutenberg_es), "https://www.gutenberg.org/ebooks/search.opds/?sort_order=downloads&query=l.es"),
		// Bibliotecas para personas ciegas: su web, entrando con tu usuario (lo descargado va a la biblioteca)
		Fuente("Tiflolibros", "https://www.tiflolibros.tiflonexos.org/", web = true),
		// La ONCE: se entra por el ClubONCE (DNI y contraseña) y desde ahí, Libros y películas, Biblioteca Digital
		Fuente("Biblioteca Digital ONCE (ClubONCE)", "https://club.once.es/", web = true),
		// Internet Archive: solo los libros libres (los de préstamo llevan DRM y piden cuenta)
		Fuente(c.getString(com.xebolax.lector.R.string.opds_nombre_ia), IA_LIBRES),
		Fuente(c.getString(com.xebolax.lector.R.string.opds_nombre_ia_es), "$IA_LIBRES&facet_section=languages&facet_item=spanish"),
	)

	/** Catálogos que dejaron de funcionar: el antiguo de Internet Archive. */
	private val RETIRADOS = listOf("bookserver.archive.org")

	private fun prefs(c: Context) = PreferenceManager.getDefaultSharedPreferences(c)

	private fun claveToken(url: String) = Secretos.deCatalogo(url) + "#token"

	fun lista(c: Context): List<Fuente> {
		val texto = prefs(c).getString(CLAVE, null) ?: return defecto(c)
		val guardadas = runCatching {
			val a = JSONArray(texto)
			List(a.length()) { i ->
				val o = a.getJSONObject(i)
				val url = o.optString("url")
				// La contraseña está con las demás claves (Secretos), no en la lista
				val clave = o.optString("clave").ifEmpty { Secretos.leer(c, Secretos.deCatalogo(url)) }
				Fuente(o.optString("nombre"), url, o.optString("usuario"), clave, o.optBoolean("web"), Secretos.leer(c, claveToken(url)), o.optBoolean("servidor"))
			}
		}.getOrDefault(emptyList())
		// Las bibliotecas web (Tiflolibros, ONCE) se añaden una vez a las listas ya guardadas
		if (!prefs(c).getBoolean("bibliotecas_web_puestas", false)) {
			prefs(c).edit().putBoolean("bibliotecas_web_puestas", true).apply()
			val nuevas = defecto(c).filter { d -> d.web && guardadas.none { it.url == d.url } }
			if (nuevas.isNotEmpty()) {
				guardar(c, nuevas + guardadas)
				return lista(c)
			}
		}
		// Los catálogos retirados se cambian por los que funcionan (una sola vez)
		if (guardadas.any { f -> RETIRADOS.any { it in f.url } }) {
			val arregladas = guardadas.filterNot { f -> RETIRADOS.any { it in f.url } } + defecto(c).filter { d -> d.url.startsWith(IA_LIBRES) && guardadas.none { it.url == d.url } }
			guardar(c, arregladas)
			return arregladas
		}
		return guardadas
	}

	fun guardar(c: Context, lista: List<Fuente>) {
		// La contraseña y el token de un catálogo borrado (o al que se le cambió la dirección) no se quedan guardados
		val antes = prefs(c).getString(CLAVE, null)?.let { texto -> runCatching { JSONArray(texto) }.getOrNull() }
			?.let { a -> List(a.length()) { a.optJSONObject(it)?.optString("url").orEmpty() } }.orEmpty()
		val ahora = lista.map { it.url }.toSet()
		antes.filter { it.isNotBlank() && it !in ahora }.forEach {
			Secretos.guardar(c, Secretos.deCatalogo(it), "")
			Secretos.guardar(c, claveToken(it), "")
		}
		lista.forEach {
			Secretos.guardar(c, Secretos.deCatalogo(it.url), it.clave)
			Secretos.guardar(c, claveToken(it.url), it.token)
		}
		prefs(c).edit().putString(CLAVE, JSONArray(lista.map { it.json() }).toString()).apply()
	}

	/** Cambia un catálogo de la lista (el que tenga el mismo nombre y dirección que original); si no está, lo añade. */
	fun cambiar(c: Context, original: Fuente?, nueva: Fuente) {
		val l = lista(c).toMutableList()
		val i = original?.let { o -> l.indexOfFirst { it.misma(o) } } ?: -1
		if (i >= 0) l[i] = nueva else l += nueva
		guardar(c, l)
	}

	fun yaEsta(c: Context, url: String): Boolean {
		val n = normal(url)
		return lista(c).any { normal(it.url) == n }
	}

	private fun normal(url: String) = url.trim().removePrefix("http://").removePrefix("https://").removePrefix("www.").trimEnd('/').lowercase()
}
