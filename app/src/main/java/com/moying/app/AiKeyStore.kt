package com.moying.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun validAiKey(text: String): Boolean =
    text.length in 12..256 && text.startsWith("sk-") && text.all { it.code in 33..126 }

internal const val AI_KEY_STORE = "moying-deepseek-private"

// No preferences in the portable backup allowlist. The AES key stays inside Android Keystore.
internal class AiKeyStore(context: Context, private val name: String = AI_KEY_STORE) {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    val configured get() = prefs.contains("encrypted")

    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun generateKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(spec)
        }.generateKey()
    }

    fun save(text: String) {
        require(validAiKey(text))
        val secret = keystore().getKey(name, null) as? SecretKey ?: generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        val data = cipher.doFinal(text.toByteArray())
        val encoded = listOf(cipher.iv, data).joinToString(".") { Base64.encodeToString(it, Base64.NO_WRAP) }
        check(prefs.edit().putString("encrypted", encoded).commit())
    }

    fun read(): String {
        val (iv, data) = checkNotNull(prefs.getString("encrypted", null)).split('.')
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val secret = checkNotNull(keystore().getKey(name, null))
        cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        return cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)).decodeToString()
    }

    fun remove() {
        check(prefs.edit().clear().commit())
        keystore().deleteEntry(name)
    }
}
