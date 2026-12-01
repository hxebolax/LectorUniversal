package com.xebolax.lector.datos

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Cifra textos con una clave del llavero de Android (Android Keystore), que no
 * sale nunca del móvil: lo cifrado no sirve en otro equipo (en una copia de
 * seguridad llevada a otro móvil, por ejemplo). Se usa para los códigos de
 * sesión de los servidores de biblioteca.
 */
object Llavero {

	private const val ALMACEN = "AndroidKeyStore"
	private const val ALIAS = "lector_universal_llavero"

	@Synchronized
	private fun clave(): SecretKey {
		val ks = KeyStore.getInstance(ALMACEN).apply { load(null) }
		(ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
		val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ALMACEN)
		g.init(
			KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
				.setBlockModes(KeyProperties.BLOCK_MODE_GCM)
				.setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
				.setKeySize(256)
				.build()
		)
		return g.generateKey()
	}

	/** El texto cifrado (vector inicial y datos, en Base64). */
	fun cifrar(texto: String): String {
		val c = Cipher.getInstance("AES/GCM/NoPadding")
		c.init(Cipher.ENCRYPT_MODE, clave())
		val datos = c.doFinal(texto.toByteArray(Charsets.UTF_8))
		return Base64.encodeToString(c.iv + datos, Base64.NO_WRAP)
	}

	/** El texto descifrado, o null si no se puede (otro móvil, clave borrada, datos dañados). */
	fun descifrar(cifrado: String): String? = runCatching {
		val todo = Base64.decode(cifrado, Base64.NO_WRAP)
		val c = Cipher.getInstance("AES/GCM/NoPadding")
		c.init(Cipher.DECRYPT_MODE, clave(), GCMParameterSpec(128, todo, 0, 12))
		String(c.doFinal(todo, 12, todo.size - 12), Charsets.UTF_8)
	}.getOrNull()
}
