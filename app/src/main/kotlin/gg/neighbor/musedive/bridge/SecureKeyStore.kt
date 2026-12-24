package gg.neighbor.musedive.bridge

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** PHONE_KEY encrypted with AES-GCM under an Android Keystore key; migrates the old plaintext value in place. */
object SecureKeyStore {
    private const val ALIAS = "musedive-phone-key"
    private const val ENC = "key_enc"
    private const val PLAIN = "key"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    fun read(context: Context): String {
        val p = prefs(context)
        p.getString(ENC, null)?.let { stored ->
            runCatching {
                val raw = Base64.decode(stored, Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
                return String(cipher.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
            }
            return ""
        }
        val plain = p.getString(PLAIN, "").orEmpty()
        if (plain.isNotEmpty()) write(context, plain) // migrate, then plaintext is removed
        return plain
    }

    fun write(context: Context, value: String) {
        val p = prefs(context)
        if (value.isEmpty()) {
            p.edit().remove(ENC).remove(PLAIN).commit()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val stored = Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        p.edit().putString(ENC, stored).remove(PLAIN).commit()
    }
}
