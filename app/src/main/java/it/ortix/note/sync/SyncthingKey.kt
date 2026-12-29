package it.ortix.note.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Il collegamento a Syncthing, in preferenze private di questo telefono. La chiave API è cifrata con una chiave AES
 * del Keystore di Android, che non esce dal telefono. Il backup dell'app è spento nel manifest.
 */
class SyncthingKey(context: Context, private val secret: () -> SecretKey = ::keystoreKey) {
    private val prefs = context.getSharedPreferences("syncthing", Context.MODE_PRIVATE)

    val saved get() = prefs.contains(KEY)

    /** Null se non c'è, o se il Keystore non sa più decifrarla (per esempio dopo un ripristino). */
    fun load(): StLink? = runCatching {
        val data = Base64.decode(prefs.getString(KEY, null) ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, data, 0, 12)) }
        StLink(prefs.getBoolean("https", true), prefs.getInt("porta", StClient.PORT), prefs.getString("certificato", null), String(c.doFinal(data, 12, data.size - 12)))
    }.getOrNull()

    fun save(l: StLink) {
        val c = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val data = c.iv + c.doFinal(l.key.toByteArray())
        prefs.edit { putBoolean("https", l.https); putInt("porta", l.port); putString("certificato", l.certificate); putString(KEY, Base64.encodeToString(data, Base64.NO_WRAP)) }
    }

    fun forget() = prefs.edit { clear() }

    private companion object {
        const val KEY = "chiave_cifrata"
        const val MODE = "AES/GCM/NoPadding"
    }
}

private fun keystoreKey(): SecretKey {
    val alias = "ortix_note_syncthing"
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
    }.generateKey()
}
