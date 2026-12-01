package com.xebolax.lector.servidor

import java.net.URLEncoder

/**
 * Las únicas rutas que la app escribe del servidor de biblioteca: todas aquí,
 * como plantillas. Ninguna otra parte del código escribe «/api/1/». Las demás
 * (portada, descargas, recomendar, eliminar un comentario, listas del
 * seguimiento, universo, otras ediciones…) se toman de las respuestas.
 *
 * Las rutas son absolutas desde la raíz del servidor y se resuelven contra la
 * dirección que escribió la persona, como un enlace de una página web.
 */
object RutasApi {

	private const val API = "/api/1"

	private fun cod(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

	const val ENTRAR = "$API/entrar"
	const val RENOVAR = "$API/renovar"
	const val SALIR = "$API/salir"
	const val PRESENTACION = "$API/presentacion"

	const val NOVEDADES = "$API/novedades"
	const val MAS_DESCARGADOS = "$API/mas-descargados"
	fun masDescargados(clave: String) = "$API/mas-descargados/${cod(clave)}"
	const val RECOMENDADOS = "$API/recomendados"
	const val GENEROS = "$API/generos"
	fun genero(clave: String) = "$API/generos/${cod(clave)}"
	const val AUTORES = "$API/autores"
	const val SERIES = "$API/series"
	fun letra(lista: String, letra: String) = "$lista?letra=${cod(letra)}"
	fun autor(id: Long) = "$API/autores/$id"
	fun serie(id: Long) = "$API/series/$id"
	fun subserie(serie: Long, subserie: Long) = "$API/series/$serie/subseries/$subserie"
	fun coleccion(id: Long) = "$API/colecciones/$id"
	const val QUIERO_LEER = "$API/quiero-leer"
	const val LEIDOS = "$API/leidos"
	const val SEGUIMIENTO = "$API/seguimiento"
	fun recomiendame(cuantos: Int) = "$API/recomiendame?cuantos=$cuantos"
	fun buscar(texto: String, en: String) = "$API/buscar?q=${cod(texto)}&en=${cod(en)}"
	fun libro(id: Long) = "$API/libros/$id"
	fun lectura(id: Long) = "$API/libros/$id/lectura"
	fun nota(id: Long) = "$API/libros/$id/nota"
	fun comentario(id: Long) = "$API/libros/$id/comentario"
	fun kindle(id: Long) = "$API/libros/$id/kindle"
	fun reporte(id: Long) = "$API/libros/$id/reporte"
	const val CONTACTO = "$API/contacto"
	const val PETICIONES = "$API/peticiones"
	const val PETICIONES_RESUELTAS = "$API/peticiones/resueltas"
	fun seguirPeticion(id: Long) = "$API/peticiones/$id/seguir"
	fun peticion(id: Long) = "$API/peticiones/$id"

	/** En las listas de un género o un autor: recientes, descargados o recomendados (vacío: por título). */
	fun conOrden(ruta: String, orden: String) = if (orden.isBlank()) ruta else conParametro(ruta, "orden", orden)

	/** Las listas que admiten «orden»: las de un género y las de un autor. */
	fun esOrdenable(ruta: String) = ruta.startsWith("$API/generos/") || ruta.startsWith("$API/autores/")

	/** La página N de una lista (las listas son de 50 en 50). */
	fun pagina(ruta: String, n: Int) = conParametro(ruta, "pagina", n.toString())

	/** Quita un parámetro de una ruta. */
	fun sinParametro(ruta: String, nombre: String): String {
		val (camino, consulta) = ruta.substringBefore('?') to ruta.substringAfter('?', "")
		val otros = consulta.split('&').filter { it.isNotBlank() && it.substringBefore('=') != nombre }
		return if (otros.isEmpty()) camino else camino + "?" + otros.joinToString("&")
	}

	/** Pone (o cambia) un parámetro en una ruta, sin tocar los demás. */
	fun conParametro(ruta: String, nombre: String, valor: String): String {
		val (camino, consulta) = ruta.substringBefore('?') to ruta.substringAfter('?', "")
		val otros = consulta.split('&').filter { it.isNotBlank() && it.substringBefore('=') != nombre }
		return camino + "?" + (otros + "$nombre=${cod(valor)}").joinToString("&")
	}
}
