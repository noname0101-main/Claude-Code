package net.nover.android.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import net.nover.android.core.secure.SecretCodec
import net.nover.android.core.secure.SecretFormatException
import net.nover.android.core.secure.SecretStore
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * [SecretStore] sealed with an AES-256-GCM key that lives in the Android
 * Keystore (non-exportable). Ciphertexts are kept in a private
 * SharedPreferences file that is excluded from backup and device transfer.
 * If the key is gone (app data restored elsewhere, keystore reset) the
 * entries cannot be opened and are treated as absent: the user signs in again.
 */
class KeystoreSecretStore(context: Context) : SecretStore {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val lock = Any()

    override fun get(name: String): String? {
        synchronized(lock) {
            val encoded = prefs.getString(name, null) ?: return null
            return try {
                val sealed = Base64.decode(encoded, Base64.NO_WRAP)
                String(SecretCodec.open(key(), sealed, name.toByteArray(Charsets.UTF_8)), Charsets.UTF_8)
            } catch (e: GeneralSecurityException) {
                // Undecryptable for good (altered, or the Keystore key is
                // gone): drop it. Other Keystore errors may be transient.
                if (e is AEADBadTagException || e is KeyPermanentlyInvalidatedException || e is SecretFormatException) {
                    prefs.edit { remove(name) }
                }
                null
            } catch (_: IllegalArgumentException) {
                prefs.edit { remove(name) }
                null
            } catch (_: ProviderException) {
                null
            }
        }
    }

    override fun put(name: String, value: String?) {
        synchronized(lock) {
            if (value == null) {
                prefs.edit { remove(name) }
                return
            }
            val sealed = SecretCodec.seal(key(), value.toByteArray(Charsets.UTF_8), name.toByteArray(Charsets.UTF_8))
            prefs.edit { putString(name, Base64.encodeToString(sealed, Base64.NO_WRAP)) }
        }
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "nover_secrets_v1"
        const val FILE = "nover_secrets"
    }
}
