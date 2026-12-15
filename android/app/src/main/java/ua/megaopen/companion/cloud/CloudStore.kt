package ua.megaopen.companion.cloud

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * «Хмара»'s settings, kept in the app (SharedPreferences `cloud`): the repository, the
 * categories' switches, the board's folder last met, and the token, encrypted with an AES key
 * of the Android Keystore that never leaves it (the prefs hold only IV + ciphertext). A token
 * that no longer decrypts (the key was lost with a restore to another device) reads as none.
 */
class CloudStore(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("cloud", Context.MODE_PRIVATE)

    fun load(): Cloud.Config = Cloud.Config(
        repo = prefs.getString("repo", null) ?: Cloud.DEFAULT_REPO,
        // A decrypt, not the pref alone: a token whose key was lost is none, and the page asks for one.
        hasToken = token().isNotEmpty(),
        on = Cloud.Cat.entries.filter { prefs.getBoolean("on_" + it.id, it.byDefault) }.toSet(),
        device = prefs.getString("device", "") ?: "",
    )

    /** The token; "" when none, or when it no longer decrypts (then the pref is dropped too). */
    fun token(): String {
        val sealed = prefs.getString("token", null) ?: return ""
        return open(sealed) ?: "".also { prefs.edit { remove("token") } }
    }

    fun setToken(t: String) = prefs.edit { if (t.isEmpty()) remove("token") else putString("token", seal(t)) }
    fun setRepo(r: String) = prefs.edit { putString("repo", r) }
    fun setOn(c: Cloud.Cat, on: Boolean) = prefs.edit { putBoolean("on_" + c.id, on) }
    fun setDevice(d: String) = prefs.edit { putString("device", d) }

    /** A small value kept with the settings (the pullers' cursors, the last words sent). */
    fun note(key: String): String = prefs.getString("n_$key", "") ?: ""
    fun setNote(key: String, v: String) = prefs.edit { putString("n_$key", v) }

    // ---- the token's encryption ---------------------------------------------------------------

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return g.generateKey()
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun seal(plain: String): String {
        val c = Cipher.getInstance(AES)
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encode(c.iv) + ":" + Base64.encode(c.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun open(sealed: String): String? = try {
        val (iv, ct) = sealed.split(':', limit = 2)
        val c = Cipher.getInstance(AES)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv)))
        String(c.doFinal(Base64.decode(ct)), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val ALIAS = "megaopen-cloud-token"
        const val AES = "AES/GCM/NoPadding"
    }
}
